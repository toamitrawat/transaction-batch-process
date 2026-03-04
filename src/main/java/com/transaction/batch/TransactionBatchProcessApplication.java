package com.transaction.batch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Main Spring Boot Application with Java 21 Virtual Threads support
 */
@SpringBootApplication
@EnableAsync
public class TransactionBatchProcessApplication {
    
    public static void main(String[] args) {
        // Enable Virtual Threads for better concurrency (Java 21)
        System.setProperty("spring.threads.virtual.enabled", "true");
        SpringApplication.run(TransactionBatchProcessApplication.class, args);
    }
}
