# Quick Start Guide

Get the Transaction Batch Process application running in 10 minutes!

## Prerequisites Check

```powershell
# Check Java
java -version  # Should be 21+

# Check Maven
mvn -version   # Should be 3.6+

# Check Oracle DB connection
sqlplus username/password@host:1521/ORCL
```

## Step 1: Configure Application (2 minutes)

### Edit application.yml
Edit `src/main/resources/application.yml` with your database and AWS values:
```yaml
spring:
  datasource:
    url: jdbc:oracle:thin:@your-host:1521/service_name   # service name format, not SID
    username: your_user
    password: your_password

aws:
  region: ap-south-1
  s3:
    bucket-name: your-bucket
  sqs:
    queue-url: https://sqs.ap-south-1.amazonaws.com/.../your-queue
```

AWS credentials are resolved via the **Default Credential Provider Chain** — configure `~/.aws/credentials`, or set `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` environment variables, or use an IAM role.

## Step 2: Build Application (2 minutes)

```powershell
cd d:\Java_Projects\transaction-batch-process
mvn clean package -DskipTests
```

## Step 3: Run Application (1 minute)

```powershell
java -jar target/transaction-batch-process-1.0.0.jar
```

You should see:
```
  .   ____          _            __ _ _
 /\\ / ___'_ __ _ _(_)_ __  __ _ \ \ \ \
( ( )\___ | '_ | '_| | '_ \/ _` | \ \ \ \
 \\/  ___)| |_)| | | | | || (_| |  ) ) ) )
  '  |____| .__|_| |_|_| |_\__, | / / / /
 =========|_|==============|___/=/_/_/_/
 :: Spring Boot ::                (v3.4.0)

... Application started successfully
```

## Step 4: Test with Sample File (2 minutes)

### Upload test file to S3:
```powershell
aws s3 cp sample-data/transactions.txt s3://your-bucket/test-transactions.txt
```

### Watch the logs:
You should see:
```
INFO  - Received SQS message
INFO  - Processing S3 event: bucket=your-bucket, key=test-transactions.txt
INFO  - Starting batch job for file: test-transactions.txt
INFO  - Downloading file from S3
INFO  - === Starting Transaction Processing Job ===
INFO  - Batch write completed: 10 successful, 0 skipped
INFO  - === Transaction Processing Job Completed ===
INFO  - Job Status: COMPLETED
INFO  - Records Read: 10
INFO  - Records Written: 10
```

## Step 5: Verify Database (1 minute)

```sql
-- Connect to Oracle
sqlplus your_user/your_password@host:1521/service_name

-- Check records
SELECT COUNT(*) FROM transaction_process;
-- Expected: 10

-- View records
SELECT transaction_id, customer_id, transaction_type, balance 
FROM transaction_process 
ORDER BY processed_date DESC;
```

## Common Issues & Quick Fixes

### Issue: "Connection refused" to Oracle
**Fix:**
```powershell
# Test connection
sqlplus username/password@host:1521/service_name

# Check listener status
lsnrctl status
```

### Issue: "Access Denied" on S3
**Fix:** Verify IAM permissions:
```powershell
aws s3 ls s3://your-bucket  # Should list contents
```

### Issue: "No messages received from SQS"
**Fix:** 
1. Check S3 event notification is configured
2. Manually send test to SQS:
```powershell
aws sqs send-message --queue-url YOUR_URL --message-body "test"
```

### Issue: "Table not found"
**Fix:** Create table manually:
```sql
-- Run the SQL from src/main/resources/schema.sql
CREATE TABLE transaction_process ( ... );
```

### Issue: Maven build fails
**Fix:**
```powershell
# Clean and retry
mvn clean
mvn install -U  # Update dependencies
```

## Configuration Checklist

Before running, ensure you have:

- [x] Oracle database accessible
- [x] Database user with CREATE TABLE permission
- [x] AWS S3 bucket created
- [x] AWS SQS queue created
- [x] S3 event notification → SQS configured
- [x] IAM credentials with S3/SQS access
- [x] application.yml updated OR environment variables set

## Production Checklist

Before deploying to production:

- [ ] Use IAM roles instead of access keys (if on EC2/ECS)
- [ ] Store credentials in AWS Secrets Manager
- [ ] Set up CloudWatch logging
- [ ] Configure database connection pool
- [ ] Set up monitoring/alerting
- [ ] Enable SSL for Oracle connection
- [x] Configure log rotation (built-in: 50MB/file, 30-day history, 1GB cap)
- [ ] Set up backup for transaction_process table
- [ ] Document disaster recovery procedures
- [ ] Load test with production volume

## Testing Different Scenarios

### Test 1: Normal Processing
```powershell
aws s3 cp sample-data/transactions.txt s3://your-bucket/normal-test.txt
# Check logs for SUCCESS
```

### Test 2: Duplicate Records
```powershell
# Upload same file twice
aws s3 cp sample-data/transactions.txt s3://your-bucket/dup-test1.txt
aws s3 cp sample-data/transactions.txt s3://your-bucket/dup-test2.txt
# Check logs for "Duplicate transaction ID found, skipping"
```

### Test 3: Large File
```powershell
# Create a large file with 100,000 records
# Monitor memory usage and performance
```

## Performance Tuning

For better performance, adjust in `application.yml`:

```yaml
batch:
  chunk-size: 2000        # Increase for larger batches
  thread-pool-size: 10    # More parallel processing

spring:
  datasource:
    hikari:
      maximum-pool-size: 20  # More DB connections
```

## Next Steps

1. **Read SETUP.md** for detailed AWS configuration
2. **Review ARCHITECTURE.md** to understand the design
3. **Check PROJECT_SUMMARY.md** for complete feature list
4. **Customize** processor logic for your business rules
5. **Add monitoring** and alerting for production

## Quick Commands Reference

```powershell
# Build
mvn clean package

# Run
java -jar target/transaction-batch-process-1.0.0.jar

# Run with profile
java -jar target/transaction-batch-process-1.0.0.jar --spring.profiles.active=prod

# Upload test file
aws s3 cp file.txt s3://bucket/

# Check SQS messages
aws sqs receive-message --queue-url YOUR_URL

# View logs
Get-Content logs/transaction-batch.log -Tail 50 -Wait

# Database query
sqlplus user/pass@host:1521/service_name
SELECT COUNT(*) FROM transaction_process;
```

## Support

If you encounter issues:

1. Check application logs
2. Verify AWS connectivity: `aws s3 ls`
3. Test DB connection: `sqlplus user/pass@host:port/sid`
4. Review `SETUP.md` for troubleshooting section

---

**You're all set!** 🚀

The application is now running and ready to process transaction files from S3.
