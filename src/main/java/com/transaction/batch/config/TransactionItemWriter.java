package com.transaction.batch.config;

import com.transaction.batch.model.TransactionProcess;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.item.Chunk;
import org.springframework.batch.item.ItemWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

/**
 * Custom ItemWriter using JdbcTemplate batch operations for high-performance writes
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class TransactionItemWriter implements ItemWriter<TransactionProcess> {
    
    private final JdbcTemplate jdbcTemplate;

    private String currentFileName;

    @Value("${batch.enable-dml-error-logging:true}")
    private boolean enableDmlErrorLogging;

    @Value("${batch.fallback-initial-delay-ms:500}")
    private long fallbackInitialDelayMs;

    @Value("${batch.lock-retry-max-attempts:3}")
    private int lockRetryMaxAttempts;

    @Value("${batch.lock-retry-base-delay-ms:200}")
    private long lockRetryBaseDelayMs;

    @Value("${batch.lock-retry-max-delay-ms:2000}")
    private long lockRetryMaxDelayMs;
    
    private static final String INSERT_SQL = 
            "INSERT INTO transaction_process (customer_id, trans_num, transaction_id, " +
            "transaction_date, withdrawal_amount, deposit_amount, transaction_type, " +
            "balance, file_name, processed_date) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    
    private static final String INSERT_SQL_WITH_ERROR_LOGGING =
            "INSERT INTO transaction_process (customer_id, trans_num, transaction_id, " +
            "transaction_date, withdrawal_amount, deposit_amount, transaction_type, " +
            "balance, file_name, processed_date) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
            "LOG ERRORS INTO ERR$_TRANSACTION_PROCESS ('%s') REJECT LIMIT UNLIMITED";

    public void setCurrentFileName(String fileName) {
        this.currentFileName = fileName;
    }
    
    @Override
    public void write(Chunk<? extends TransactionProcess> chunk) throws Exception {
        List<Object[]> batchArgs = new ArrayList<>();
        int skipCount = 0;
        
        for (TransactionProcess transaction : chunk) {
            try {
                Object[] params = new Object[] {
                    transaction.customerId(),
                    transaction.transNum(),
                    transaction.transactionId(),
                    java.sql.Date.valueOf(transaction.transactionDate()),
                    transaction.withdrawalAmount(),
                    transaction.depositAmount(),
                    transaction.transactionType(),
                    transaction.balance(),
                    transaction.fileName(),
                    Timestamp.valueOf(transaction.processedDate())
                };
                batchArgs.add(params);
            } catch (Exception e) {
                skipCount++;
                log.error("Error preparing transaction {}: {}", 
                        transaction.transactionId(), e.getMessage());
            }
        }
        
        if (!batchArgs.isEmpty()) {
            try {
                String sql = enableDmlErrorLogging
                        ? String.format(INSERT_SQL_WITH_ERROR_LOGGING, currentFileName != null ? currentFileName : "BATCH_WRITE")
                        : INSERT_SQL;
                int[] updateCounts = jdbcTemplate.batchUpdate(sql, batchArgs);
                int successCount = 0;
                for (int count : updateCounts) {
                    if (count > 0) {
                        successCount++;
                    } else if (count == -2) {
                        // Statement.SUCCESS_NO_INFO
                        successCount++;
                    }
                }
                log.info("Batch write completed: {} successful, {} skipped", 
                        successCount, skipCount);
                
                if (enableDmlErrorLogging) {
                    logDmlErrors();
                }
            } catch (DataIntegrityViolationException e) {
                log.warn("Batch insert failed with integrity violation, " +
                         "waiting {}ms before individual inserts", fallbackInitialDelayMs);
                sleepUninterruptibly(fallbackInitialDelayMs);
                writeIndividually(batchArgs);
            }
        } else {
            log.warn("No valid records to write in this chunk");
        }
    }
    
    /**
     * Fallback method to insert records individually when batch fails.
     * Retries transient lock errors with exponential backoff.
     */
    private void writeIndividually(List<Object[]> batchArgs) {
        int successCount = 0;
        int skipCount = 0;

        for (Object[] params : batchArgs) {
            boolean inserted = false;
            int attempt = 0;

            while (!inserted && attempt <= lockRetryMaxAttempts) {
                try {
                    jdbcTemplate.update(INSERT_SQL, params);
                    successCount++;
                    log.debug("Saved transaction: {}", params[2]); // params[2] = transaction_id
                    inserted = true;

                } catch (DataIntegrityViolationException e) {
                    // Duplicate key — permanent, no retry.
                    skipCount++;
                    log.warn("Duplicate transaction ID, skipping: {}", params[2]);
                    break;

                } catch (PessimisticLockingFailureException e) {
                    // Transient lock error (ORA-00060 deadlock or ORA-00054 lock timeout).
                    attempt++;
                    if (attempt > lockRetryMaxAttempts) {
                        skipCount++;
                        log.error("Lock error persists after {} attempt(s) for transaction {}, " +
                                  "skipping. Final error: {}",
                                  lockRetryMaxAttempts, params[2], e.getMessage());
                    } else {
                        long delay = Math.min(
                                lockRetryBaseDelayMs * (1L << (attempt - 1)), // exponential: base * 2^(attempt-1)
                                lockRetryMaxDelayMs);
                        log.warn("Lock error on transaction {} (attempt {}/{}), " +
                                 "retrying in {}ms. Error: {}",
                                 params[2], attempt, lockRetryMaxAttempts, delay, e.getMessage());
                        sleepUninterruptibly(delay);
                    }

                } catch (Exception e) {
                    skipCount++;
                    log.error("Unexpected error saving transaction {}: {}",
                              params[2], e.getMessage());
                    break;
                }
            }
        }

        log.info("Individual write completed: {} successful, {} skipped",
                 successCount, skipCount);
    }

    private void sleepUninterruptibly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("Sleep interrupted during fallback write delay");
        }
    }
    
    /**
     * Query and log DML errors from Oracle error logging table
     */
    private void logDmlErrors() {
        try {
            String tag = currentFileName != null ? currentFileName : "BATCH_WRITE";
            String errorQuery = "SELECT ORA_ERR_NUMBER$, ORA_ERR_MESG$, ORA_ERR_TAG$, " +
                    "TRANSACTION_ID, CUSTOMER_ID, ORA_ERR_ROWID$ " +
                    "FROM ERR$_TRANSACTION_PROCESS " +
                    "WHERE ORA_ERR_TAG$ = ? " +
                    "ORDER BY ORA_ERR_NUMBER$ DESC";

            List<String> errors = jdbcTemplate.query(errorQuery, (rs, rowNum) -> {
                String errorNumber = rs.getString("ORA_ERR_NUMBER$");
                String errorMessage = rs.getString("ORA_ERR_MESG$");
                String transactionId = rs.getString("TRANSACTION_ID");
                String customerId = rs.getString("CUSTOMER_ID");
                return String.format("Error %s: %s | Transaction: %s, Customer: %s",
                        errorNumber, errorMessage, transactionId, customerId);
            }, tag);
            
            if (!errors.isEmpty()) {
                log.warn("DML Errors detected: {} errors", errors.size());
                errors.forEach(error -> log.error("DML Error: {}", error));
            }
        } catch (Exception e) {
            log.warn("Could not query DML error log: {}", e.getMessage());
        }
    }
}
