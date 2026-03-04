package com.transaction.batch.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.StepExecutionListener;
import org.springframework.stereotype.Component;

/**
 * Listener for batch step lifecycle events
 */
@Component
@Slf4j
public class TransactionStepListener implements StepExecutionListener {
    
    @Override
    public void beforeStep(StepExecution stepExecution) {
        log.info("--- Starting Step: {} ---", stepExecution.getStepName());
    }
    
    @Override
    public ExitStatus afterStep(StepExecution stepExecution) {
        log.info("--- Step Completed: {} ---", stepExecution.getStepName());
        log.info("Step Status: {}", stepExecution.getStatus());
        log.info("Records Read: {}", stepExecution.getReadCount());
        log.info("Records Written: {}", stepExecution.getWriteCount());
        log.info("Records Skipped: {}", stepExecution.getSkipCount());
        log.info("Commit Count: {}", stepExecution.getCommitCount());
        
        return stepExecution.getExitStatus();
    }
}
