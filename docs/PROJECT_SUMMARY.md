# Project Summary: Transaction Batch Process

## Overview
This is a production-ready Spring Boot application that automatically processes transaction flat files from AWS S3 and loads them into Oracle Database. The system is triggered by S3 upload events via SQS messaging.

## Technology Stack

### Core Framework
- **Spring Boot 3.4.0**: Main application framework
- **Spring Batch**: Batch processing framework
- **JdbcTemplate**: Database persistence layer (no JPA/Spring Data)
- **Java 21**: Programming language

### AWS Integration
- **AWS SDK 2.29.0**: S3 and SQS operations
- **Spring Cloud AWS 3.2.1**: SQS listener integration
- **S3**: File storage
- **SQS**: Event notification queue

### Database
- **Oracle Database**: Primary data store
- **HikariCP**: Connection pooling
- **Oracle JDBC 23.5.0**: Database driver

### Additional Libraries
- **Lombok**: Reduce boilerplate code
- **Jackson**: JSON processing with Java 8 Time support
- **H2 Database**: Testing purposes

## Project Structure

```
transaction-batch-process/
├── src/
│   ├── main/
│   │   ├── java/com/transaction/batch/
│   │   │   ├── config/
│   │   │   │   ├── AppConfiguration.java
│   │   │   │   ├── AwsConfiguration.java
│   │   │   │   ├── BatchConfiguration.java
│   │   │   │   ├── TransactionItemWriter.java
│   │   │   │   ├── TransactionJobListener.java
│   │   │   │   ├── TransactionProcessor.java
│   │   │   │   └── TransactionStepListener.java
│   │   │   ├── model/
│   │   │   │   ├── TransactionRecord.java
│   │   │   │   ├── TransactionProcess.java
│   │   │   │   └── S3EventNotification.java
│   │   │   ├── service/
│   │   │   │   ├── BatchJobService.java
│   │   │   │   ├── S3Service.java
│   │   │   │   ├── SqsListenerService.java
│   │   │   │   └── FileProcessingLogService.java
│   │   │   └── TransactionBatchProcessApplication.java
│   │   └── resources/
│   │       ├── application.yml
│   │       └── schema.sql
│   └── test/
│       └── java/com/transaction/batch/
├── sample-data/
│   └── transactions.txt
├── .env.template
├── .gitignore
├── ARCHITECTURE.md
├── pom.xml
├── README.md
└── SETUP.md
```

## Key Features

### 1. Event-Driven Architecture
- S3 bucket configured to send notifications to SQS on file upload
- Spring application listens to SQS queue via `@SqsListener`
- **Late acknowledgment** — messages acknowledged only after successful processing
- **Visibility heartbeat** — prevents premature redelivery during long-running jobs
- Automatic job triggering on message receipt

### 1a. Idempotent Processing
- DB-backed file processing log (`transaction_file_log` table with UNIQUE constraint on `object_key`)
- Status machine: IN_PROGRESS → COMPLETED | FAILED
- Duplicate SQS deliveries detected and skipped
- FAILED files retried automatically on redelivery

### 2. Streaming File Processing
- Files streamed directly from S3 (no local storage)
- Memory-efficient for large files
- Direct pipeline: S3 → InputStream → Batch Reader

### 3. Chunk-Based Batch Processing
- Configurable chunk size (default: 1000 records)
- Optimal database batch inserts
- Transaction management per chunk
- Commit on each chunk completion

### 4. Error Handling
- **Skip Policy**: Continue processing on errors (default: unlimited — `Integer.MAX_VALUE`)
- **Duplicate Detection**: Unique constraint on transaction_id
- **DML Error Logging**: Scoped per file via `ORA_ERR_TAG$` (only current file's errors queried)
- **Fallback Strategy**: Individual inserts with exponential backoff on lock errors
- **Job Status Check**: Verifies `BatchStatus.COMPLETED` before marking success
- **Logging**: Comprehensive error tracking
- **Job Statistics**: Read/Write/Skip counts

### 5. Data Validation
- Record validation in processor
- Invalid records skipped with logging
- Business rule enforcement

## File Format

The application processes flat files with `#` delimiter:

```
673440#245894#MGEIQ3RW9Q#2021-12-23#4459.12#3011.44#CREDIT#70945.54
```

> No header row — data starts at line 1.

### Field Mapping
1. `customerId` → Customer identifier
2. `trans_num` → Transaction number
3. `transaction_id` → Unique transaction ID (primary key)
4. `transaction_date` → Date of transaction (YYYY-MM-DD)
5. `withdrawal_amount` → Withdrawal amount (decimal)
6. `deposit_amount` → Deposit amount (decimal)
7. `transaction_type` → Type (CREDIT/DEBIT/WITHDRAWAL/DEPOSIT)
8. `balance` → Account balance after transaction

## Database Schema

### Table: `transaction_process`
```sql
- id: Auto-increment primary key
- customer_id: VARCHAR2(50)
- trans_num: VARCHAR2(50)
- transaction_id: VARCHAR2(50) UNIQUE
- transaction_date: DATE
- withdrawal_amount: NUMBER(15,2)
- deposit_amount: NUMBER(15,2)
- transaction_type: VARCHAR2(20)
- balance: NUMBER(15,2)
- file_name: VARCHAR2(255)
- processed_date: TIMESTAMP
```

### Indexes
- `customer_id` - for customer queries
- `transaction_date` - for date range queries
- `trans_num` - for transaction lookups

## Configuration

### Application Properties
Key configurations in `application.yml`:

```yaml
# Database
spring.datasource.url: jdbc:oracle:thin:@localhost:1521/service_name   # service name, not SID

# AWS (credentials via Default Credential Provider Chain, not application properties)
aws.region: ap-south-1
aws.s3.bucket-name: your-transaction-bucket
aws.sqs.queue-url: https://sqs.ap-south-1.amazonaws.com/...

# Batch
batch.chunk-size: 1000
batch.skip-limit: 2147483647              # Integer.MAX_VALUE
batch.file-delimiter: "#"
batch.enable-dml-error-logging: true
batch.fallback-initial-delay-ms: 500      # Delay before individual fallback inserts
batch.lock-retry-max-attempts: 3          # Max retries for transient lock errors
batch.lock-retry-base-delay-ms: 200       # Exponential backoff base (ms)
batch.lock-retry-max-delay-ms: 2000       # Exponential backoff ceiling (ms)
```

## Build and Deployment

### Build
```powershell
mvn clean package
```

### Run
```powershell
# Using Maven
mvn spring-boot:run

# Using JAR
java -jar target/transaction-batch-process-1.0.0.jar
```

### Docker (Optional)
```powershell
docker build -t transaction-batch-process .
docker run -p 8080:8080 transaction-batch-process
```

## Testing

### Unit Tests
- Repository CRUD operations
- Data transformations
- Processor logic

### Integration Tests
- Full batch job execution
- Database transactions
- Error handling scenarios

### Manual Testing
1. Upload sample file to S3:
   ```powershell
   aws s3 cp sample-data/transactions.txt s3://your-bucket/
   ```
2. Monitor application logs for job execution
3. Verify data in Oracle database

## Performance

### Expected Throughput
- **10,000 - 50,000 records/minute**
- Factors: chunk size, DB performance, network latency

### Memory Usage
- Base: ~50-100MB
- Processing: Depends on chunk size
- Streaming minimizes memory footprint

### Scalability
- **Horizontal**: Multiple application instances
- **Vertical**: Increase chunk size and thread pool
- **Database**: Connection pool tuning

## Monitoring

### Application Logs
- SQS message reception
- File processing start/end
- Job execution statistics
- Error/skip details

### Metrics to Track
- Job execution time
- Records processed
- Skip/error rate
- SQS processing latency
- Database connection pool usage

## Security

### Best Practices Implemented
1. **No hardcoded credentials** - use environment variables
2. **IAM role support** - for AWS resources
3. **Database connection encryption** - Oracle TLS
4. **Audit trail** - processed_date tracking
5. **Error logging** - without exposing sensitive data

## Documentation

- **README.md**: Project overview and quick start
- **SETUP.md**: Detailed setup and deployment guide
- **ARCHITECTURE.md**: Technical architecture and design decisions
- **sample-data/**: Example transaction files for testing

## AWS Setup Checklist

- [ ] Create S3 bucket
- [ ] Create SQS queue
- [ ] Configure S3 event notification → SQS
- [ ] Set SQS queue policy (allow S3 to send messages)
- [ ] Create IAM user/role with S3 read and SQS permissions
- [ ] Note down bucket name and queue URL

## Database Setup Checklist

- [ ] Create Oracle database user
- [ ] Grant required permissions
- [ ] Test connection from application server
- [ ] Update application.yml with connection details
- [ ] Apply schema.sql DDL manually (table is not auto-created)

## Next Steps

### For Development
1. Set up local Oracle database or use Oracle XE
2. Configure AWS credentials (LocalStack for local testing)
3. Run the application
4. Upload test file to S3
5. Verify processing

### For Production
1. Set up production Oracle database
2. Configure AWS resources in production account
3. Use IAM roles instead of access keys
4. Configure monitoring and alerting
5. Set up log aggregation
6. Deploy as service (systemd/Windows Service/Docker)

## Support

For issues or questions:
1. Check logs in `logs/transaction-batch.log`
2. Review SETUP.md for common issues
3. Verify AWS and database connectivity
4. Check application.yml configuration

## License

[Your License Here]

## Version History

- **1.0.0** (Initial Release)
  - S3 to Oracle batch processing
  - SQS event-driven architecture
  - Chunk-based processing
  - Error handling and duplicate detection
