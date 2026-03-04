package com.transaction.batch.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Optional;

/**
 * Service for interacting with AWS S3
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class S3Service {
    
    private final S3Client s3Client;
    
    @Value("${aws.s3.bucket-name}")
    private String bucketName;

    @Value("${aws.s3.api-call-attempt-timeout-seconds:30}")
    private int s3ApiCallAttemptTimeoutSeconds;
    
    /**
     * Download file from S3 as an InputStream for streaming
     * 
     * @param objectKey The S3 object key
     * @return InputStream of the S3 object
     */
    public InputStream downloadFileAsStream(String objectKey) {
        log.info("Downloading file from S3: bucket={}, key={}", bucketName, objectKey);

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                .bucket(bucketName)
                .key(objectKey)
                .overrideConfiguration(AwsRequestOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(Duration.ofSeconds(s3ApiCallAttemptTimeoutSeconds))
                        .build())
                .build();

        ResponseInputStream<GetObjectResponse> s3Object = null;
        try {
            s3Object = s3Client.getObject(getObjectRequest);
            log.info("Successfully retrieved S3 object. Size: {} bytes",
                    s3Object.response().contentLength());
            return s3Object;
        } catch (S3Exception e) {
            closeQuietly(s3Object);
            log.error("Error downloading file from S3: bucket={}, key={}, error={}",
                    bucketName, objectKey, e.awsErrorDetails().errorMessage());
            throw new RuntimeException("Failed to download file from S3", e);
        } catch (Exception e) {
            closeQuietly(s3Object);
            log.error("Unexpected error downloading file from S3: bucket={}, key={}, error={}",
                    bucketName, objectKey, e.getMessage());
            throw new RuntimeException("Failed to download file from S3", e);
        }
    }

    private void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException e) {
                log.warn("Error closing S3 stream: {}", e.getMessage());
            }
        }
    }
    
    /**
     * Check if object exists in S3
     * 
     * @param objectKey The S3 object key
     * @return true if object exists, false otherwise
     */
    public boolean objectExists(String objectKey) {
        try {
            s3Client.headObject(builder -> builder.bucket(bucketName).key(objectKey));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }
    }
    
    /**
     * Get file size from S3
     *
     * @param objectKey The S3 object key
     * @return File size in bytes, or empty if the object could not be queried
     */
    public Optional<Long> getFileSize(String objectKey) {
        try {
            var headObjectResponse = s3Client.headObject(builder ->
                    builder.bucket(bucketName).key(objectKey));
            return Optional.ofNullable(headObjectResponse.contentLength());
        } catch (S3Exception e) {
            log.error("Error getting file size from S3: {}", e.awsErrorDetails().errorMessage());
            return Optional.empty();
        }
    }
}
