package com.transaction.batch.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Tracks per-file processing status to provide idempotency guarantees.
 *
 * <p>The {@code transaction_file_log} table has a UNIQUE constraint on
 * {@code object_key}. A concurrent or duplicate SQS delivery will hit
 * a {@code DataIntegrityViolationException} on {@link #markInProgress},
 * which the caller uses to detect the conflict and decide whether to skip.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FileProcessingLogService {

    private final JdbcTemplate jdbcTemplate;

    /**
     * Returns {@code true} if the file has already been successfully processed.
     * Used as a fast-exit check before attempting to claim the file.
     */
    public boolean isCompleted(String objectKey) {
        String sql = "SELECT status FROM transaction_file_log WHERE object_key = ?";
        return jdbcTemplate.query(sql, rs -> {
            if (rs.next()) {
                return "COMPLETED".equals(rs.getString("status"));
            }
            return false;
        }, objectKey);
    }

    /**
     * Claims the file by inserting an IN_PROGRESS row.
     *
     * @throws org.springframework.dao.DataIntegrityViolationException if a row
     *         for this {@code objectKey} already exists (concurrent or duplicate delivery).
     */
    public void markInProgress(String objectKey, String bucketName) {
        String sql = "INSERT INTO transaction_file_log (object_key, bucket_name, status) VALUES (?, ?, 'IN_PROGRESS')";
        jdbcTemplate.update(sql, objectKey, bucketName);
        log.debug("Marked IN_PROGRESS: {}", objectKey);
    }

    /**
     * Returns the current status string for the given key, or {@code null} if no row exists.
     * Called only after {@link #markInProgress} throws a conflict exception.
     */
    public String getCurrentStatus(String objectKey) {
        String sql = "SELECT status FROM transaction_file_log WHERE object_key = ?";
        return jdbcTemplate.query(sql, rs -> rs.next() ? rs.getString("status") : null, objectKey);
    }

    /**
     * Updates a FAILED row back to IN_PROGRESS so the file can be reprocessed.
     *
     * @return {@code true} if the row was updated (i.e. it was in FAILED state);
     *         {@code false} if no row matched (another thread already claimed it).
     */
    public boolean resetFailedToInProgress(String objectKey) {
        String sql = """
                UPDATE transaction_file_log
                SET status = 'IN_PROGRESS',
                    started_at = CURRENT_TIMESTAMP,
                    completed_at = NULL,
                    records_read = NULL,
                    records_written = NULL,
                    records_skipped = NULL,
                    error_message = NULL
                WHERE object_key = ? AND status = 'FAILED'
                """;
        int updated = jdbcTemplate.update(sql, objectKey);
        log.debug("resetFailedToInProgress for {}: updated {} row(s)", objectKey, updated);
        return updated == 1;
    }

    /**
     * Marks the file as successfully completed and records job statistics.
     */
    public void markCompleted(String objectKey, long readCount, long writeCount, long skipCount) {
        String sql = """
                UPDATE transaction_file_log
                SET status = 'COMPLETED',
                    completed_at = CURRENT_TIMESTAMP,
                    records_read = ?,
                    records_written = ?,
                    records_skipped = ?
                WHERE object_key = ?
                """;
        int updated = jdbcTemplate.update(sql, readCount, writeCount, skipCount, objectKey);
        if (updated == 0) {
            log.warn("markCompleted: no row found for objectKey={} — status not updated", objectKey);
        }
        log.debug("Marked COMPLETED: {} (read={}, written={}, skipped={})", objectKey, readCount, writeCount, skipCount);
    }

    /**
     * Marks the file as failed and stores a truncated error message.
     */
    public void markFailed(String objectKey, String errorMessage) {
        String truncated = errorMessage != null && errorMessage.length() > 1000
                ? errorMessage.substring(0, 1000)
                : errorMessage;
        String sql = """
                UPDATE transaction_file_log
                SET status = 'FAILED',
                    completed_at = CURRENT_TIMESTAMP,
                    error_message = ?
                WHERE object_key = ?
                """;
        int updated = jdbcTemplate.update(sql, truncated, objectKey);
        if (updated == 0) {
            log.warn("markFailed: no row found for objectKey={} — status not updated", objectKey);
        }
        log.debug("Marked FAILED: {}", objectKey);
    }
}
