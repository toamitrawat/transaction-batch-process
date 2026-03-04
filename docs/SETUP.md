# Setup and Deployment Guide

## Prerequisites

1. **Java Development Kit (JDK) 21 or higher**
   ```powershell
   java -version
   ```

2. **Apache Maven 3.6+**
   ```powershell
   mvn -version
   ```

3. **Oracle Database 12c or higher**
   - Ensure database is running and accessible
   - Create a dedicated schema/user for the application

4. **AWS Account**
   - S3 bucket for file uploads
   - SQS queue for event notifications
   - IAM user with appropriate permissions

## Step 1: Database Setup

### 1.1 Create Oracle User (if needed)
```sql
CREATE USER transaction_user IDENTIFIED BY YourPassword123;
GRANT CONNECT, RESOURCE TO transaction_user;
GRANT CREATE SESSION TO transaction_user;
GRANT UNLIMITED TABLESPACE TO transaction_user;
```

### 1.2 Connect to Database
Update `src/main/resources/application.yml`:
```yaml
spring:
  datasource:
    url: jdbc:oracle:thin:@your-host:1521/service_name   # service name format, not SID
    username: transaction_user
    password: YourPassword123
```

### 1.3 Run Database Schema
The table is **not** created automatically — `initialize-schema: never` is set intentionally. Apply the DDL manually before first run:
```sql
-- Run the SQL from src/main/resources/schema.sql
```

## Step 2: AWS Configuration

### 2.1 Create S3 Bucket
```bash
# Using AWS CLI
aws s3 mb s3://your-transaction-bucket --region ap-south-1
```

### 2.2 Create SQS Queue
```bash
# Create queue
aws sqs create-queue --queue-name transaction-file-queue --region ap-south-1

# Note the Queue URL from output
```

### 2.3 Configure S3 Event Notification

**Option A: Using AWS Console**
1. Go to S3 → Select your bucket → Properties
2. Scroll to "Event notifications" → Create event notification
3. Configure:
   - **Name**: `TransactionFileUpload`
   - **Event types**: Check "All object create events"
   - **Destination**: SQS Queue
   - **SQS Queue**: Select your queue

**Option B: Using AWS CLI**
```bash
# Create notification configuration (save as notification.json)
{
  "QueueConfigurations": [
    {
      "QueueArn": "arn:aws:sqs:ap-south-1:YOUR-ACCOUNT-ID:transaction-file-queue",
      "Events": ["s3:ObjectCreated:*"]
    }
  ]
}

# Apply configuration
aws s3api put-bucket-notification-configuration \
  --bucket your-transaction-bucket \
  --notification-configuration file://notification.json
```

### 2.4 Set SQS Queue Policy
The SQS queue needs permission to receive messages from S3:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Principal": {
        "Service": "s3.amazonaws.com"
      },
      "Action": "SQS:SendMessage",
      "Resource": "arn:aws:sqs:ap-south-1:YOUR-ACCOUNT-ID:transaction-file-queue",
      "Condition": {
        "ArnLike": {
          "aws:SourceArn": "arn:aws:s3:::your-transaction-bucket"
        }
      }
    }
  ]
}
```

### 2.5 Create IAM User/Role
Create IAM user with policies:
- `AmazonS3ReadOnlyAccess` or custom policy for your bucket
- `AmazonSQSFullAccess` or custom policy for your queue

## Step 3: Application Configuration

### 3.1 Configure Application Properties
Copy `.env.template` to `.env` and fill in values, or update `application.yml`:

```yaml
aws:
  region: ap-south-1
  s3:
    bucket-name: your-transaction-bucket
  sqs:
    queue-url: https://sqs.ap-south-1.amazonaws.com/YOUR-ACCOUNT-ID/transaction-file-queue

spring:
  datasource:
    url: jdbc:oracle:thin:@your-oracle-host:1521/service_name   # service name, not SID
    username: transaction_user
    password: YourPassword123
```

AWS credentials are resolved via the **Default Credential Provider Chain** — no credential properties are read from `application.yml`. Configure via `~/.aws/credentials`, standard AWS environment variables (`AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY`), or an IAM role.

### 3.2 Security Best Practices
**Don't commit credentials!** Use one of these approaches:

**Option A: AWS Credentials File**
```
~/.aws/credentials:
[default]
aws_access_key_id=YOUR_ACCESS_KEY_ID
aws_secret_access_key=YOUR_SECRET_ACCESS_KEY
```

**Option B: AWS Secrets Manager** (Recommended for production)
**Option C: IAM Role** (Recommended when running on EC2/ECS)

## Step 4: Build and Run

### 4.1 Build the Application
```powershell
mvn clean install
```

### 4.2 Run the Application
```powershell
# Option 1: Using Maven
mvn spring-boot:run

# Option 2: Using JAR
java -jar target/transaction-batch-process-1.0.0.jar

# Option 3: With external configuration
java -jar target/transaction-batch-process-1.0.0.jar --spring.config.location=file:./config/application.yml
```

## Step 5: Testing

### 5.1 Upload Test File to S3
```powershell
# Upload sample file
aws s3 cp sample-data/transactions.txt s3://your-transaction-bucket/transactions.txt
```

### 5.2 Monitor Application Logs
```
2024-12-15 10:15:30 INFO  - Received SQS message
2024-12-15 10:15:31 INFO  - Processing S3 event: bucket=your-transaction-bucket, key=transactions.txt
2024-12-15 10:15:31 INFO  - Starting batch job for file: transactions.txt
2024-12-15 10:15:32 INFO  - === Starting Transaction Processing Job ===
2024-12-15 10:15:35 INFO  - Batch write completed: 10 successful, 0 skipped
2024-12-15 10:15:36 INFO  - === Transaction Processing Job Completed ===
2024-12-15 10:15:36 INFO  - Job Status: COMPLETED
```

### 5.3 Verify Database Records
```sql
SELECT COUNT(*) FROM transaction_process;
SELECT * FROM transaction_process ORDER BY processed_date DESC;
```

## Step 6: Production Deployment

### 6.1 Build Production JAR
```powershell
mvn clean package -DskipTests
```

### 6.2 Create Systemd Service (Linux) or Windows Service

**Windows Service Example:**
```powershell
# Install as Windows Service using NSSM (Non-Sucking Service Manager)
nssm install TransactionBatchProcess "C:\Program Files\Java\jdk-21\bin\java.exe"
nssm set TransactionBatchProcess AppParameters "-jar C:\apps\transaction-batch-process-1.0.0.jar"
nssm set TransactionBatchProcess AppDirectory "C:\apps"
nssm start TransactionBatchProcess
```

### 6.3 Docker Deployment (Optional)

Create `Dockerfile`:
```dockerfile
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY target/transaction-batch-process-1.0.0.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

Build and run:
```powershell
docker build -t transaction-batch-process .
docker run -d -p 8080:8080 `
  -e DB_USERNAME=user `
  -e DB_PASSWORD=pass `
  -e AWS_ACCESS_KEY=key `
  -e AWS_SECRET_KEY=secret `
  transaction-batch-process
```

## Troubleshooting

### Issue: Connection to Oracle DB fails
- Check Oracle database is running: `lsnrctl status`
- Verify connection: `sqlplus username/password@host:1521/service_name`
- Check firewall rules

### Issue: No messages received from SQS
- Verify S3 event notification is configured
- Check SQS queue policy allows S3 to send messages
- Test SQS manually: `aws sqs receive-message --queue-url YOUR_QUEUE_URL`

### Issue: S3 access denied
- Verify IAM credentials have S3 read permissions
- Check bucket policy
- Verify bucket name is correct

### Issue: Duplicate key errors
- Transaction IDs must be unique
- Check `transaction_id` field in your data
- Review application logs for duplicate entries

## Monitoring and Maintenance

### Application Metrics
Monitor these key metrics:
- Job execution time
- Records processed per minute
- Skip/error rate
- SQS message processing time

### Database Maintenance
```sql
-- Check table size
SELECT COUNT(*) FROM transaction_process;

-- Archive old records (example)
CREATE TABLE transaction_process_archive AS 
SELECT * FROM transaction_process 
WHERE transaction_date < ADD_MONTHS(SYSDATE, -12);

-- Delete archived records
DELETE FROM transaction_process 
WHERE transaction_date < ADD_MONTHS(SYSDATE, -12);
```

### Log Configuration
Logging is configured in `src/main/resources/logback-spring.xml`:
- **Rolling file appender**: `logs/transaction-batch.log` with size-and-time-based rolling (50MB max file size, 30-day history, 1GB total cap)
- **Application package**: `com.transaction.batch` at DEBUG level
- **AWS SDK**: `software.amazon.awssdk` at WARN level (suppresses verbose SDK logs)
- **Root**: INFO level

For production, you can override log levels via `application.yml`:
```yaml
logging:
  level:
    root: WARN
    com.transaction.batch: INFO
```

## Scaling Considerations

1. **Increase Chunk Size**: Adjust `batch.chunk-size` for larger files
2. **Thread Pool**: Increase `batch.thread-pool-size` for parallel processing
3. **Database Connection Pool**: Adjust Hikari pool settings
4. **Multiple Instances**: Deploy multiple app instances with load balancing
5. **SQS Concurrency**: Adjust `spring.cloud.aws.sqs.listener.max-concurrent-messages` and `max-messages-per-poll`

## Support and Resources

- Spring Batch Documentation: https://spring.io/projects/spring-batch
- AWS SDK for Java: https://aws.amazon.com/sdk-for-java/
- Oracle JDBC Documentation: https://docs.oracle.com/en/database/oracle/oracle-database/
