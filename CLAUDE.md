# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Run Commands

```bash
# Build
mvn clean package

# Build (skip tests)
mvn clean package -DskipTests

# Run tests
mvn test

# Run a single test class
mvn test -Dtest=ClassName

# Run via Spring Boot plugin
mvn spring-boot:run

# Run JAR
java -jar target/transaction-batch-process-1.0.0.jar
```

## Architecture Overview

This is a **Spring Boot 3.4.0 event-driven batch processor** that automatically ingests transaction files from AWS S3 into an Oracle database. It is a non-web application that runs continuously, listening for SQS events.

### Processing Flow

```
File Upload → S3 Bucket → S3 ObjectCreated Event → SQS Queue
  → SqsListenerService (parse event, start visibility heartbeat)
  → BatchJobService (idempotency check via FileProcessingLogService, launch Spring Batch job)
  → S3Service (stream InputStream, no temp files)
  → FlatFileItemReader (parse #-delimited lines → TransactionRecord)
  → TransactionProcessor (validate + map → TransactionProcess)
  → TransactionItemWriter (JdbcTemplate batch insert to Oracle)
  → SqsListenerService (acknowledge on success only)
```

### Key Design Decisions

- **Streaming S3 reads**: Files are streamed directly as `InputStream`; no temp files are written to disk.
- **Late SQS acknowledgment**: Messages are acknowledged only after the batch job completes successfully (COMPLETED or ALREADY_COMPLETED). Failed or in-progress outcomes leave the message unacknowledged for SQS redelivery. A visibility heartbeat keeps the message invisible while the job runs.
- **Duplicate handling**: `transaction_id` has a unique constraint. Duplicates are captured in the Oracle DML error logging table `ERR$_TRANSACTION_PROCESS` when `enable-dml-error-logging=true`; otherwise they are individually retried and skipped.
- **Skip policy**: `skip-limit` defaults to `Integer.MAX_VALUE`; individual record failures never abort the job.
- **Java 21 Virtual Threads**: Enabled globally via `spring.threads.virtual.enabled=true`.
- **Batch jobs are not auto-started**: `spring.batch.job.enabled=false`; jobs are launched programmatically by `BatchJobService` per S3 event.

### Package Structure

```
com.transaction.batch/
├── TransactionBatchProcessApplication   # @SpringBootApplication, @EnableAsync
├── config/
│   ├── AppConfiguration                 # ObjectMapper, Virtual Thread TaskExecutor beans
│   ├── AwsConfiguration                 # S3Client, SqsAsyncClient beans
│   ├── BatchConfiguration               # FlatFileItemReader, Step, Job, JdbcTemplate
│   ├── TransactionItemWriter            # ItemWriter: JdbcTemplate batch insert with DML error logging (tagged by file)
│   ├── TransactionProcessor             # ItemProcessor: TransactionRecord → TransactionProcess
│   ├── TransactionJobListener           # Logs job start/end/statistics (registered on each job)
│   └── TransactionStepListener          # Logs step lifecycle
├── model/
│   ├── TransactionRecord                # Input record (Java record, fields from file)
│   ├── TransactionProcess               # DB entity (Java record, adds processedDate)
│   ├── S3EventNotification              # SQS event payload (Java record)
│   └── ProcessingOutcome                # Enum: COMPLETED, ALREADY_COMPLETED, SKIPPED_IN_PROGRESS, FAILED
└── service/
    ├── SqsListenerService               # @SqsListener; late-ack, visibility heartbeat
    ├── S3Service                        # downloadFileAsStream(), objectExists(), getFileSize()
    ├── BatchJobService                  # Idempotency + job launch; checks job status before marking complete
    └── FileProcessingLogService         # DB-backed idempotency log (transaction_file_log table)
```

### Input File Format

Hash-delimited (`#`), no header row:

```
customerId#transNum#transactionId#transactionDate#withdrawalAmount#depositAmount#transactionType#balance
673440#245894#MGEIQ3RW9Q#2021-12-23#4459.12#3011.44#CREDIT#70945.54
```

`transactionDate` format: `yyyy-MM-dd`. `transactionType` values: `CREDIT`, `DEBIT`, `WITHDRAWAL`, `DEPOSIT`.

### Database

Oracle XE at `localhost:1521/XEPDB1`. The schema is in `src/main/resources/schema.sql` but `initialize-schema: never` — DDL must be applied manually. Key table: `transaction_process` with a unique constraint on `transaction_id`. The `ERR$_TRANSACTION_PROCESS` error logging table is auto-created by Oracle when DML error logging is first enabled.

### AWS Configuration

- **Region**: `ap-south-1`
- **S3 bucket**: `amit-transaction-process`
- **SQS queue**: `transaction-process-queue`
- Credentials use `DefaultCredentialsProvider` — configure via `~/.aws/credentials` or environment variables.

### Configuration

All tunable parameters are in `src/main/resources/application.yml`:

| Key | Default | Purpose |
|-----|---------|---------|
| `batch.chunk-size` | 1000 | Records per commit |
| `batch.skip-limit` | `Integer.MAX_VALUE` | Max skippable records |
| `batch.file-delimiter` | `#` | Field separator |
| `batch.enable-dml-error-logging` | `true` | Oracle error logging table |
| `batch.fallback-initial-delay-ms` | 500 | Delay before individual fallback inserts |
| `batch.lock-retry-max-attempts` | 3 | Max retries for transient lock errors |
| `batch.lock-retry-base-delay-ms` | 200 | Exponential backoff base (ms) |
| `batch.lock-retry-max-delay-ms` | 2000 | Exponential backoff ceiling (ms) |
| `spring.cloud.aws.sqs.listener.max-concurrent-messages` | 1 | Sequential file processing |

Sensitive values (DB credentials, AWS keys) should be externalized via environment variables or `application-local.yml` (gitignored).

### Testing

H2 in-memory database is on the test classpath for Spring Batch metadata tables. The `spring-batch-test` dependency provides `JobLauncherTestUtils` and `JobRepositoryTestUtils`. Sample data is in `sample-data/transactions.txt`.

### Logging

Logs to console and `logs/transaction-batch.log` (rolling: 50MB max file size, 30-day history, 1GB total cap). Application package `com.transaction.batch.*` logs at DEBUG; root at INFO; `software.amazon.awssdk` at WARN. Config: `src/main/resources/logback-spring.xml`.
