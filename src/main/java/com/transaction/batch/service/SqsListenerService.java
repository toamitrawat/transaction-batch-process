package com.transaction.batch.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.transaction.batch.model.ProcessingOutcome;
import com.transaction.batch.model.S3EventNotification;
import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import io.awspring.cloud.sqs.listener.acknowledgement.Acknowledgement;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Service to listen to SQS messages for S3 event notifications.
 *
 * <p>Acknowledgement strategy — ack-on-success-only:
 * <ul>
 *   <li>COMPLETED / ALREADY_COMPLETED → acknowledge (message removed from queue)</li>
 *   <li>SKIPPED_IN_PROGRESS / FAILED / unexpected error → do NOT acknowledge
 *       (SQS redelivers after visibility timeout expires)</li>
 *   <li>Unparseable (poison) message → acknowledge to prevent infinite loop</li>
 * </ul>
 *
 * <p>Visibility heartbeat: while the batch job is running a single-thread scheduler
 * periodically calls {@code ChangeMessageVisibility} so the in-flight message does not
 * reappear in the queue before the job finishes.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SqsListenerService {

    private final BatchJobService batchJobService;
    private final ObjectMapper objectMapper;
    private final SqsAsyncClient sqsAsyncClient;

    @Value("${aws.sqs.queue-url}")
    private String queueUrl;

    @Value("${aws.sqs.visibility-timeout-seconds:600}")
    private int visibilityTimeoutSeconds;

    @Value("${aws.sqs.visibility-heartbeat-interval-seconds:300}")
    private int heartbeatIntervalSeconds;

    private final ScheduledExecutorService heartbeatExecutor =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofVirtual().name("sqs-heartbeat").factory());

    /**
     * Listen to SQS queue for S3 event notifications.
     * Uses manual acknowledgement — message is only deleted on success.
     *
     * @param message         SQS message (Spring Messaging wrapper carrying payload + headers)
     * @param acknowledgement Manual acknowledgement handler
     */
    @SqsListener(value = "${aws.sqs.queue-url}", acknowledgementMode = "MANUAL")
    public void receiveMessage(Message<String> message, Acknowledgement acknowledgement) {
        log.info("========================================");
        log.info("Received SQS message at {}", java.time.LocalDateTime.now());

        try {
            // ZONE 1 — Parse; ack poison messages immediately
            String payload = message.getPayload();
            String receiptHandle = (String) message.getHeaders().get(SqsHeaders.SQS_RECEIPT_HANDLE_HEADER);
            if (receiptHandle == null) {
                log.error("SQS message missing receipt handle — acknowledging to prevent infinite loop");
                acknowledgement.acknowledge();
                return;
            }
            log.debug("Message content: {}", payload);

            S3EventNotification notification = parseS3Event(payload);
            if (notification == null) {
                log.warn("Unparseable SQS message — acknowledging to prevent infinite loop");
                acknowledgement.acknowledge();
                return;
            }

            log.info("Processing S3 event: bucket={}, key={}",
                    notification.bucketName(), notification.objectKey());

            // ZONE 2 — Start heartbeat, process, stop heartbeat
            ScheduledFuture<?> heartbeat = heartbeatExecutor.scheduleAtFixedRate(
                    () -> extendVisibility(receiptHandle),
                    heartbeatIntervalSeconds, heartbeatIntervalSeconds, TimeUnit.SECONDS);

            ProcessingOutcome outcome;
            try {
                outcome = batchJobService.processTransactionFile(
                        notification.bucketName(), notification.objectKey());
            } finally {
                heartbeat.cancel(false);
            }

            // ZONE 3 — Acknowledge based on outcome
            if (outcome == ProcessingOutcome.COMPLETED || outcome == ProcessingOutcome.ALREADY_COMPLETED) {
                acknowledgement.acknowledge();
                log.info("Message acknowledged — outcome: {}", outcome);
            } else {
                log.warn("Message NOT acknowledged (outcome: {}) — SQS will redeliver", outcome);
            }

        } catch (Exception e) {
            log.error("Unexpected error in SQS listener: {}", e.getMessage(), e);
            // Do NOT acknowledge — SQS redelivers; file is not silently lost
        }

        log.info("========================================");
    }

    /**
     * Extend the SQS message visibility timeout to prevent premature redelivery.
     * Called periodically by the heartbeat scheduler while the batch job is running.
     *
     * @param receiptHandle SQS receipt handle for the in-flight message
     */
    private void extendVisibility(String receiptHandle) {
        sqsAsyncClient.changeMessageVisibility(req -> req
                .queueUrl(queueUrl)
                .receiptHandle(receiptHandle)
                .visibilityTimeout(visibilityTimeoutSeconds)
        ).exceptionally(ex -> {
            log.warn("Failed to extend SQS message visibility: {}", ex.getMessage());
            return null;
        });
    }

    /**
     * Parse S3 event notification from SQS message payload.
     *
     * @param payload SQS message JSON string
     * @return parsed {@link S3EventNotification}, or {@code null} if the message cannot be parsed
     */
    private S3EventNotification parseS3Event(String payload) {
        try {
            JsonNode rootNode = objectMapper.readTree(payload);

            // Handle SNS message wrapping (S3 → SNS → SQS)
            if (rootNode.has("Message")) {
                String innerMessage = rootNode.get("Message").asText();
                rootNode = objectMapper.readTree(innerMessage);
            }

            if (rootNode.has("Records")) {
                JsonNode records = rootNode.get("Records");
                if (records.isArray() && records.size() > 0) {
                    JsonNode firstRecord = records.get(0);

                    String bucketName = firstRecord.path("s3").path("bucket").path("name").asText();
                    String objectKey  = firstRecord.path("s3").path("object").path("key").asText();
                    Long   fileSize   = firstRecord.path("s3").path("object").path("size").asLong();
                    String eventTime  = firstRecord.path("eventTime").asText();

                    return S3EventNotification.of(bucketName, objectKey, fileSize, eventTime);
                }
            }

            log.warn("Could not parse S3 event from message");
            return null;

        } catch (Exception e) {
            log.error("Error parsing S3 event notification: {}", e.getMessage(), e);
            return null;
        }
    }
}
