package com.transaction.batch.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Record representing a transaction to be persisted to Oracle DB
 * Uses Java 21 record for immutability and conciseness
 */
public record TransactionProcess(
        String customerId,
        String transNum,
        String transactionId,
        LocalDate transactionDate,
        BigDecimal withdrawalAmount,
        BigDecimal depositAmount,
        String transactionType,
        BigDecimal balance,
        String fileName,
        LocalDateTime processedDate
) {
    /**
     * Compact constructor with validation
     */
    public TransactionProcess {
        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException("Customer ID cannot be null or empty");
        }
        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("Transaction ID cannot be null or empty");
        }
        if (transactionDate == null) {
            throw new IllegalArgumentException("Transaction date cannot be null");
        }
        if (balance == null) {
            throw new IllegalArgumentException("Balance cannot be null");
        }
        if (transactionType == null || transactionType.isBlank()) {
            throw new IllegalArgumentException("Transaction type cannot be null or empty");
        }
    }
    
    /**
     * Factory method to create TransactionProcess with current timestamp
     */
    public static TransactionProcess of(
            String customerId,
            String transNum,
            String transactionId,
            LocalDate transactionDate,
            BigDecimal withdrawalAmount,
            BigDecimal depositAmount,
            String transactionType,
            BigDecimal balance,
            String fileName) {
        return new TransactionProcess(
                customerId,
                transNum,
                transactionId,
                transactionDate,
                withdrawalAmount,
                depositAmount,
                transactionType,
                balance,
                fileName,
                LocalDateTime.now()
        );
    }
}
