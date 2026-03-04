package com.transaction.batch.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Listener for batch job lifecycle events
 */
@Component
@Slf4j
public class TransactionJobListener implements JobExecutionListener {
    
    private LocalDateTime startTime;
    
    @Override
    public void beforeJob(JobExecution jobExecution) {
        startTime = LocalDateTime.now();
        log.info("=== Starting Transaction Processing Job ===");
        log.info("Job Name: {}", jobExecution.getJobInstance().getJobName());
        log.info("Job ID: {}", jobExecution.getJobId());
        log.info("Job Parameters: {}", jobExecution.getJobParameters());
    }
    
    @Override
    public void afterJob(JobExecution jobExecution) {
        LocalDateTime endTime = LocalDateTime.now();
        Duration duration = Duration.between(startTime, endTime);
        
        log.info("=== Transaction Processing Job Completed ===");
        log.info("Job Status: {}", jobExecution.getStatus());
        log.info("Exit Status: {}", jobExecution.getExitStatus());
        log.info("Duration: {} seconds", duration.getSeconds());
        log.info("Read Count: {}", jobExecution.getStepExecutions().stream()
                .mapToLong(step -> step.getReadCount())
                .sum());
        log.info("Write Count: {}", jobExecution.getStepExecutions().stream()
                .mapToLong(step -> step.getWriteCount())
                .sum());
        log.info("Skip Count: {}", jobExecution.getStepExecutions().stream()
                .mapToLong(step -> step.getSkipCount())
                .sum());
        
        if (!jobExecution.getAllFailureExceptions().isEmpty()) {
            log.error("Job failed with exceptions:");
            jobExecution.getAllFailureExceptions().forEach(e -> 
                log.error("Exception: {}", e.getMessage(), e));
        }
    }
}
