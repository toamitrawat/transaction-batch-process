package com.transaction.batch.model;

/**
 * Outcome returned by {@link com.transaction.batch.service.BatchJobService#processTransactionFile}
 * so the SQS listener can decide whether to acknowledge the message.
 */
public enum ProcessingOutcome {
    /** Job ran and succeeded — acknowledge. */
    COMPLETED,
    /** File was already COMPLETED on a previous run — acknowledge. */
    ALREADY_COMPLETED,
    /** Another thread is actively processing this file — do NOT acknowledge. */
    SKIPPED_IN_PROGRESS,
    /** Job ran and failed — do NOT acknowledge; SQS will redeliver for retry. */
    FAILED
}
