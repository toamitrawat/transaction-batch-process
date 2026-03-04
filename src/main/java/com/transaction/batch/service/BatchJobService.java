package com.transaction.batch.service;

import com.transaction.batch.config.BatchConfiguration;
import com.transaction.batch.config.TransactionItemWriter;
import com.transaction.batch.config.TransactionJobListener;
import com.transaction.batch.model.ProcessingOutcome;
import com.transaction.batch.model.TransactionRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.*;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.item.file.FlatFileItemReader;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Service to manage batch job execution with idempotency guarantees.
 *
 * <p>Processing flow:
 * <ol>
 *   <li>Fast-exit if the file is already COMPLETED.</li>
 *   <li>Claim the file by inserting an IN_PROGRESS row (UNIQUE constraint prevents races).</li>
 *   <li>If a conflict is detected, inspect the existing status and decide whether to skip or
 *       reset a FAILED row and retry.</li>
 *   <li>Stream the S3 file inside a try-with-resources block to guarantee the stream is closed.</li>
 *   <li>On success call {@code markCompleted}; on any failure call {@code markFailed}.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BatchJobService {

    private final JobLauncher jobLauncher;
    private final BatchConfiguration batchConfiguration;
    private final S3Service s3Service;
    private final TransactionItemWriter transactionItemWriter;
    private final FileProcessingLogService fileProcessingLogService;
    private final TransactionJobListener transactionJobListener;

    /**
     * Process transaction file from S3.
     *
     * @param bucketName S3 bucket name
     * @param objectKey  S3 object key
     * @return {@link ProcessingOutcome} so the caller can decide whether to acknowledge the SQS message
     */
    public ProcessingOutcome processTransactionFile(String bucketName, String objectKey) {
        log.info("Starting batch job for file: {}", objectKey);

        // STEP 1 — Fast exit for already-completed files
        if (fileProcessingLogService.isCompleted(objectKey)) {
            log.info("File already successfully processed, skipping: {}", objectKey);
            return ProcessingOutcome.ALREADY_COMPLETED;
        }

        // STEP 2 — Claim the file (UNIQUE constraint prevents concurrent processing)
        try {
            fileProcessingLogService.markInProgress(objectKey, bucketName);
        } catch (DataIntegrityViolationException conflict) {
            String currentStatus = fileProcessingLogService.getCurrentStatus(objectKey);
            log.debug("Conflict inserting IN_PROGRESS for {}; current status: {}", objectKey, currentStatus);

            if ("COMPLETED".equals(currentStatus)) {
                log.info("File already successfully processed (detected via conflict), skipping: {}", objectKey);
                return ProcessingOutcome.ALREADY_COMPLETED;
            }
            if ("IN_PROGRESS".equals(currentStatus)) {
                log.warn("File is already being processed by another thread, skipping: {}", objectKey);
                return ProcessingOutcome.SKIPPED_IN_PROGRESS;
            }
            if ("FAILED".equals(currentStatus)) {
                boolean claimed = fileProcessingLogService.resetFailedToInProgress(objectKey);
                if (!claimed) {
                    log.warn("Another thread claimed the FAILED file before us, skipping: {}", objectKey);
                    return ProcessingOutcome.SKIPPED_IN_PROGRESS;
                }
                log.info("Reset FAILED file to IN_PROGRESS, will reprocess: {}", objectKey);
                // Fall through to STEP 3
            } else {
                log.warn("Unexpected status '{}' for file {}, skipping", currentStatus, objectKey);
                return ProcessingOutcome.SKIPPED_IN_PROGRESS;
            }
        }

        // STEP 3 — Process with stream in try-with-resources (fixes resource leak)
        try (InputStream s3Stream = s3Service.downloadFileAsStream(objectKey)) {

            // Wrap in a non-closing view so Spring Batch's reader.close() is a no-op.
            // The real ResponseInputStream is closed exactly once by the try-with-resources above.
            InputStream readerStream = new NonClosingInputStream(s3Stream);

            FlatFileItemReader<TransactionRecord> reader =
                    batchConfiguration.createReader(readerStream, objectKey);
            reader.afterPropertiesSet();

            String stepName = "processTransactionFile_" +
                    LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
            Step step = batchConfiguration.createProcessingStep(reader, stepName, transactionItemWriter);

            JobParameters jobParameters = new JobParametersBuilder()
                    .addString("fileName", objectKey)
                    .addString("bucketName", bucketName)
                    .addLong("timestamp", System.currentTimeMillis())
                    .toJobParameters();

            transactionItemWriter.setCurrentFileName(objectKey);

            Job job = new JobBuilder(
                    "transactionProcessingJob_" + System.currentTimeMillis(),
                    batchConfiguration.jobRepository)
                    .listener(transactionJobListener)
                    .start(step)
                    .build();

            JobExecution jobExecution = jobLauncher.run(job, jobParameters);

            if (jobExecution.getStatus() != BatchStatus.COMPLETED) {
                String errorMsg = "Job finished with status: " + jobExecution.getStatus();
                fileProcessingLogService.markFailed(objectKey, errorMsg);
                log.error("Batch job did not complete successfully for {}: status={}",
                        objectKey, jobExecution.getStatus());
                return ProcessingOutcome.FAILED;
            }

            StepExecution stepExecution = jobExecution.getStepExecutions().iterator().next();
            fileProcessingLogService.markCompleted(
                    objectKey,
                    stepExecution.getReadCount(),
                    stepExecution.getWriteCount(),
                    stepExecution.getSkipCount());

            log.info("Batch job completed with status: {} — read={}, written={}, skipped={}",
                    jobExecution.getStatus(),
                    stepExecution.getReadCount(),
                    stepExecution.getWriteCount(),
                    stepExecution.getSkipCount());

            return ProcessingOutcome.COMPLETED;

        } catch (Exception e) {
            // Return FAILED so caller withholds SQS acknowledgement — SQS will redeliver for retry.
            fileProcessingLogService.markFailed(objectKey, e.getMessage());
            log.error("File processing failed for {}: {}", objectKey, e.getMessage(), e);
            return ProcessingOutcome.FAILED;
        }
    }

    /**
     * A {@link FilterInputStream} whose {@code close()} is a deliberate no-op.
     *
     * <p>Spring Batch calls {@code reader.close()} at step completion, which would close the
     * underlying {@code ResponseInputStream} prematurely. Wrapping the S3 stream in this class
     * transfers sole ownership of the close lifecycle to the {@code try-with-resources} block in
     * {@link #processTransactionFile}, ensuring the stream is closed exactly once.
     */
    private static final class NonClosingInputStream extends FilterInputStream {
        NonClosingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public void close() throws IOException {
            // Ownership belongs to the outer try-with-resources — do not close here.
        }
    }
}
