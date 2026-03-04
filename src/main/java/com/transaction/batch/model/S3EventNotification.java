package com.transaction.batch.model;

/**
 * Model representing S3 event notification message from SQS
 * Using Java 21 record for immutable event data
 */
public record S3EventNotification(
    String bucketName,
    String objectKey,
    Long fileSize,
    String eventTime
) {
    /**
     * Compact constructor with validation
     */
    public S3EventNotification {
        if (bucketName == null || bucketName.isBlank()) {
            throw new IllegalArgumentException("Bucket name cannot be null or blank");
        }
        if (objectKey == null || objectKey.isBlank()) {
            throw new IllegalArgumentException("Object key cannot be null or blank");
        }
    }
    
    /**
     * Factory method to create from S3 event data
     */
    public static S3EventNotification of(String bucketName, String objectKey, Long fileSize, String eventTime) {
        return new S3EventNotification(bucketName, objectKey, fileSize, eventTime);
    }
    
    /**
     * Factory method with minimal data
     */
    public static S3EventNotification of(String bucketName, String objectKey) {
        return new S3EventNotification(bucketName, objectKey, null, null);
    }
}
