package com.transaction.batch.config;

import com.transaction.batch.model.TransactionProcess;
import com.transaction.batch.model.TransactionRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.item.ItemProcessor;
import org.springframework.stereotype.Component;

/**
 * Processor to transform TransactionRecord DTO to TransactionProcess record
 */
@Component
@Slf4j
public class TransactionProcessor implements ItemProcessor<TransactionRecord, TransactionProcess> {
    
    @Override
    public TransactionProcess process(TransactionRecord record) throws Exception {
        log.debug("Processing transaction: {}", record.transactionId());
        
        // Validate the record (compact constructor already validates)
        if (record.transactionId() == null || record.transactionId().trim().isEmpty()) {
            log.warn("Skipping record with empty transaction ID");
            return null; // Skip this record
        }
        
        // Transform to record using factory method
        TransactionProcess entity = TransactionProcess.of(
                record.customerId(),
                record.transNum(),
                record.transactionId(),
                record.transactionDate(),
                record.withdrawalAmount(),
                record.depositAmount(),
                record.transactionType(),
                record.balance(),
                record.fileName()
        );
        
        return entity;
    }
}
