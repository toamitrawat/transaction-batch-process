# Transaction Batch Process - Architecture Overview

## System Architecture

```
┌─────────────────┐
│   AWS S3 Bucket │
│  (File Upload)  │
└────────┬────────┘
         │ Trigger Event
         ▼
┌─────────────────┐
│   AWS SQS Queue │
│ (Event Messages)│
└────────┬────────┘
         │ Poll Messages
         ▼
┌─────────────────────────────────────────┐
│     Spring Boot Application             │
│  ┌───────────────────────────────────┐  │
│  │   SQS Listener Service            │  │
│  │   - Receives S3 event messages    │  │
│  │   - Parses bucket & object key    │  │
│  └──────────────┬────────────────────┘  │
│                 │                        │
│                 ▼                        │
│  ┌───────────────────────────────────┐  │
│  │   Batch Job Service               │  │
│  │   - Triggers Spring Batch job     │  │
│  │   - Manages job execution         │  │
│  └──────────────┬────────────────────┘  │
│                 │                        │
│                 ▼                        │
│  ┌───────────────────────────────────┐  │
│  │   S3 Service                      │  │
│  │   - Downloads file as stream      │  │
│  │   - Returns InputStream           │  │
│  └──────────────┬────────────────────┘  │
│                 │                        │
│                 ▼                        │
│  ┌───────────────────────────────────┐  │
│  │   Spring Batch Processing         │  │
│  │   ┌─────────────────────────────┐ │  │
│  │   │ FlatFileItemReader          │ │  │
│  │   │ - Parses # delimited file   │ │  │
│  │   │ - Creates TransactionRecord │ │  │
│  │   └─────────────┬───────────────┘ │  │
│  │                 │                  │  │
│  │                 ▼                  │  │
│  │   ┌─────────────────────────────┐ │  │
│  │   │ TransactionProcessor        │ │  │
│  │   │ - Validates records         │ │  │
│  │   │ - Transforms to entity      │ │  │
│  │   └─────────────┬───────────────┘ │  │
│  │                 │                  │  │
│  │                 ▼                  │  │
│  │   ┌─────────────────────────────┐ │  │
│  │   │ TransactionItemWriter       │ │  │
│  │   │ - Writes to Oracle DB       │ │  │
│  │   │ - Handles duplicates        │ │  │
│  │   └─────────────┬───────────────┘ │  │
│  └─────────────────┼─────────────────┘  │
└────────────────────┼─────────────────────┘
                     │
                     ▼
         ┌───────────────────┐
         │  Oracle Database  │
         │ transaction_process│
         └───────────────────┘
```

## Component Details

### 1. SQS Listener Service
- **Purpose**: Listens to SQS queue for S3 event notifications
- **Key Features**:
  - `@SqsListener` push-based message consumption (no manual polling)
  - JSON parsing of S3 events; handles both direct S3→SQS and SNS-wrapped S3→SNS→SQS patterns
  - **Late acknowledgment** — message is acknowledged only after the batch job completes successfully (COMPLETED or ALREADY_COMPLETED). Failed or in-progress outcomes leave the message unacknowledged for SQS redelivery.
  - **Visibility heartbeat** — a virtual-thread scheduler extends the SQS message visibility timeout at regular intervals while the job runs, preventing premature redelivery.
  - Null receipt handle guard — messages without a receipt handle are acknowledged immediately to prevent infinite loops.
  - Unparseable (poison) messages — acknowledged immediately to prevent infinite retries.
- **Configuration**: `@SqsListener` annotation with queue URL; visibility timeout should be >= 600s

### 2. S3 Service
- **Purpose**: Handles file download from S3
- **Key Features**:
  - Streaming download (memory efficient)
  - No temporary file storage
  - Direct InputStream to batch reader
- **AWS SDK**: AWS SDK v2 for Java

### 3. Batch Job Service
- **Purpose**: Orchestrates batch job execution with idempotency guarantees
- **Key Features**:
  - **Idempotency** via `FileProcessingLogService` — claims files with a UNIQUE-constrained `transaction_file_log` row before processing. Duplicate SQS deliveries are detected and skipped.
  - **Job status check** — after `jobLauncher.run()`, verifies `BatchStatus.COMPLETED` before marking success. Non-completed jobs are marked FAILED.
  - **TransactionJobListener** registered on each job for lifecycle logging.
  - S3 stream managed in try-with-resources; wrapped in `NonClosingInputStream` so Spring Batch's `reader.close()` doesn't close the stream prematurely.
  - Dynamic job parameter creation
  - Returns `ProcessingOutcome` (COMPLETED, ALREADY_COMPLETED, SKIPPED_IN_PROGRESS, FAILED) to drive SQS ack decision

### 3a. File Processing Log Service
- **Purpose**: DB-backed idempotency log
- **Key Features**:
  - `transaction_file_log` table with UNIQUE constraint on `object_key`
  - Status machine: IN_PROGRESS → COMPLETED | FAILED
  - `markCompleted()` and `markFailed()` verify rows affected and log warnings if no row matched
  - FAILED rows can be retried via `resetFailedToInProgress()`

### 4. Spring Batch Components

#### FlatFileItemReader
- Reads # delimited file
- Maps columns to TransactionRecord DTO
- Handles line-by-line parsing
- No header row — data starts at line 1

#### TransactionProcessor
- Validates transaction records
- Transforms TransactionRecord DTO to TransactionProcess Java record (adds processedDate via factory method)
- Returns null to skip records with an empty transactionId

#### TransactionItemWriter
- Batch writes to Oracle database using JdbcTemplate
- Primary strategy: `jdbcTemplate.batchUpdate()` with optional Oracle DML error logging (`LOG ERRORS INTO ERR$_TRANSACTION_PROCESS`)
- **DML errors tagged by file** — each batch insert tags errors with the current file name via `ORA_ERR_TAG$`, so `logDmlErrors()` only queries errors from the current file (not historical)
- Fallback strategy: on `DataIntegrityViolationException`, waits (`fallback-initial-delay-ms`), then retries records individually with exponential backoff on lock errors (`lock-retry-*` config)
- Error logging

### 5. Database Layer
- **JdbcTemplate**: All writes use `JdbcTemplate.batchUpdate()` — no JPA or Spring Data repositories
- **Model**: `TransactionProcess` is a plain Java record with no ORM annotations
- **Connection Pool**: HikariCP for optimal performance

## Data Flow

1. **File Upload**: User/System uploads transaction file to S3
2. **S3 Event**: S3 emits `ObjectCreated` event
3. **SQS Message**: Event notification sent to SQS queue
4. **Message Reception**: Spring app receives message via `@SqsListener`; visibility heartbeat started
5. **Idempotency Check**: `FileProcessingLogService` claims the file (UNIQUE constraint prevents races)
6. **File Streaming**: App streams file from S3 (no local storage)
7. **Batch Processing**:
   - Reader: Parses file line by line
   - Processor: Validates and transforms
   - Writer: Persists to Oracle in chunks (DML errors tagged by file name)
8. **Job Status Check**: Verifies `BatchStatus.COMPLETED` before marking success
9. **Database Persistence**: Records saved with transaction management; file log updated
10. **Acknowledgment**: SQS message acknowledged only on COMPLETED/ALREADY_COMPLETED

## Key Design Decisions

### 1. Streaming vs Download
**Choice**: Streaming
**Reason**: 
- Memory efficient for large files
- No disk I/O overhead
- Direct processing pipeline

### 2. Chunk-Based Processing
**Chunk Size**: 1000 records (configurable)
**Benefits**:
- Optimal database batch inserts
- Memory management
- Transaction boundaries

### 3. Error Handling Strategy
**Skip Policy**: Skip limit is `Integer.MAX_VALUE` — individual record failures never abort the job
**Benefits**:
- Partial file processing
- Individual record error isolation
- Complete job tracking

### 4. Duplicate Handling
**Strategy**: Database unique constraint + try-catch
**Benefits**:
- Database-level integrity
- Log duplicate attempts
- Continue processing

## Configuration Properties

### Batch Configuration
```yaml
batch:
  chunk-size: 1000                    # Records per chunk
  skip-limit: 2147483647              # Integer.MAX_VALUE — no effective limit
  file-delimiter: "#"
  enable-dml-error-logging: true
  fallback-initial-delay-ms: 500      # Delay before individual fallback inserts
  lock-retry-max-attempts: 3          # Max retries for transient lock errors
  lock-retry-base-delay-ms: 200       # Exponential backoff base (ms)
  lock-retry-max-delay-ms: 2000       # Exponential backoff ceiling (ms)
```

### AWS Configuration
```yaml
aws:
  region: ap-south-1
  s3:
    bucket-name: amit-transaction-process
  sqs:
    queue-url: https://sqs.ap-south-1.amazonaws.com/...

spring:
  cloud:
    aws:
      sqs:
        listener:
          max-concurrent-messages: 1   # One file processed at a time
          max-messages-per-poll: 1
```

### Database Configuration
```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 10
      minimum-idle: 5
      connection-timeout: 30000
```

## Performance Considerations

### Throughput
- **Expected**: 10,000-50,000 records/minute
- **Factors**: Chunk size, DB connection pool, network latency

### Scalability
- **Horizontal**: Deploy multiple instances
- **Vertical**: Increase chunk size and thread pool
- **Database**: Connection pool tuning

### Memory Usage
- **Streaming**: ~10MB base + (chunk_size × record_size)
- **Typical**: 50-100MB for normal operations

## Monitoring Points

### Application Metrics
1. Job execution time
2. Records read/written/skipped
3. SQS message processing time
4. S3 download time
5. Database write time

### Health Checks
1. Database connectivity
2. SQS queue accessibility
3. S3 bucket permissions
4. Memory utilization

### Alerts
1. Job failures
2. High skip rate (>5%)
3. Long execution time (>threshold)
4. Database connection pool exhaustion

## Security Considerations

### AWS Credentials
- Use IAM roles (EC2/ECS)
- Avoid hardcoding keys
- Rotate credentials regularly
- Use AWS Secrets Manager

### Database
- Encrypted connections (TLS)
- Password encryption
- Principle of least privilege
- Connection timeout limits

### Data
- No sensitive data logging
- PII handling compliance
- Audit trail (processed_date field)

## Extension Points

### Custom Processors
Implement `ItemProcessor` interface for:
- Data enrichment
- External API calls
- Complex transformations

### Custom Writers
Implement `ItemWriter` interface for:
- Multi-database writes
- API submissions
- File generation

### Job Listeners
Implement `JobExecutionListener` for:
- Notifications (email, Slack)
- Metrics collection
- Custom logging

## Testing Strategy

### Unit Tests
- Repository operations
- Processor logic
- Data transformations

### Integration Tests
- Full batch job execution
- Database transactions
- Error scenarios

### End-to-End Tests
- S3 upload → SQS → Processing → DB
- Mock AWS services (LocalStack)
- Performance testing
