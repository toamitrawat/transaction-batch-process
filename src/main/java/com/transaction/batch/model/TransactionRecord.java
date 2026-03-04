package com.transaction.batch.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * DTO representing a transaction record from the flat file
 * Using Java 21 record for immutable data transfer
 */
public record TransactionRecord(
    String customerId,
    String transNum,
    String transactionId,
    LocalDate transactionDate,
    BigDecimal withdrawalAmount,
    BigDecimal depositAmount,
    String transactionType,
    BigDecimal balance,
    String fileName
) {
    /**
     * Compact constructor for validation
     */
    public TransactionRecord {
        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("Transaction ID cannot be null or blank");
        }
        if (transactionDate == null) {
            throw new IllegalArgumentException("Transaction date cannot be null");
        }
        if (balance == null) {
            throw new IllegalArgumentException("Balance cannot be null");
        }
    }
    
    /**
     * Create a new record with updated fileName
     */
    public TransactionRecord withFileName(String newFileName) {
        return new TransactionRecord(
            customerId,
            transNum,
            transactionId,
            transactionDate,
            withdrawalAmount,
            depositAmount,
            transactionType,
            balance,
            newFileName
        );
    }
}
