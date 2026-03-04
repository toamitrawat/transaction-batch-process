# AWS Setup Instructions

## Step-by-Step AWS Configuration

### Step 1: Create S3 Bucket

#### Using AWS Console
1. Go to AWS Console → S3
2. Click "Create bucket"
3. **Bucket name**: `transaction-process` (must be globally unique)
4. **Region**: Select your region (e.g., us-east-1)
5. **Block Public Access**: Keep all blocked (recommended)
6. Click "Create bucket"

#### Using AWS CLI
```bash
aws s3 mb s3://amit-transaction-process --region ap-south-1
```

---

### Step 2: Create SQS Queue

#### Using AWS Console
1. Go to AWS Console → SQS
2. Click "Create queue"
3. **Type**: Standard queue
4. **Name**: `transaction-file-queue`
5. **Configuration**:
   - Visibility timeout: **600 seconds** (required — the app uses late acknowledgment with a visibility heartbeat every 300s; set to at least 2x the heartbeat interval)
   - Message retention: 4 days (default)
   - Delivery delay: 0 seconds
   - Maximum message size: 256 KB
   - Receive message wait time: 20 seconds (enable long polling)
6. Click "Create queue"
7. **Copy the Queue URL** - you'll need this later

#### Using AWS CLI
```bash
aws sqs create-queue \
  --queue-name transaction-file-queue \
  --region ap-south-1 \
  --attributes ReceiveMessageWaitTimeSeconds=20

# Note the QueueUrl from output
```

---

### Step 3: Configure SQS Access Policy

The SQS queue needs permission to receive messages from S3.

#### Using AWS Console
1. Go to SQS → Select your queue
2. Click "Access policy" tab
3. Click "Edit"
4. Replace with this policy (update ARNs):

```json
{
  "Version": "2012-10-17",
  "Id": "AllowS3ToSendMessage",
  "Statement": [
    {
      "Sid": "AllowS3ToSendMessage",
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

**Replace:**
- `YOUR-ACCOUNT-ID` with your AWS account ID
- `your-transaction-bucket` with your bucket name
- `us-east-1` with your region

5. Click "Save"

#### Using AWS CLI
```bash
# Create policy file: sqs-policy.json
cat > sqs-policy.json << 'EOF'
{
  "Version": "2012-10-17",
  "Id": "AllowS3ToSendMessage",
  "Statement": [
    {
      "Sid": "AllowS3ToSendMessage",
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
EOF

# Apply policy
aws sqs set-queue-attributes \
  --queue-url https://sqs.ap-south-1.amazonaws.com/YOUR-ACCOUNT-ID/transaction-file-queue \
  --attributes file://sqs-policy.json
```

---

### Step 4: Configure S3 Event Notification

Configure S3 to send notifications to SQS when files are uploaded.

#### Using AWS Console
1. Go to S3 → Select your bucket
2. Click "Properties" tab
3. Scroll to "Event notifications"
4. Click "Create event notification"
5. Configure:
   - **Name**: `TransactionFileUploadNotification`
   - **Prefix**: (leave empty to trigger on all files, or specify folder like `transactions/`)
   - **Suffix**: (optional, e.g., `.txt` to trigger only for text files)
   - **Event types**: 
     - Check ☑ "All object create events" (`s3:ObjectCreated:*`)
     - Or specifically: `s3:ObjectCreated:Put` and `s3:ObjectCreated:Post`
   - **Destination**: 
     - Select "SQS queue"
     - Choose your queue: `transaction-file-queue`
6. Click "Save changes"

#### Using AWS CLI

Create notification configuration file:

```bash
cat > notification-config.json << 'EOF'
{
  "QueueConfigurations": [
    {
      "QueueArn": "arn:aws:sqs:ap-south-1:YOUR-ACCOUNT-ID:transaction-file-queue",
      "Events": ["s3:ObjectCreated:*"],
      "Filter": {
        "Key": {
          "FilterRules": [
            {
              "Name": "suffix",
              "Value": ".txt"
            }
          ]
        }
      }
    }
  ]
}
EOF
```

Apply configuration:

```bash
aws s3api put-bucket-notification-configuration \
  --bucket your-transaction-bucket \
  --notification-configuration file://notification-config.json
```

Verify configuration:

```bash
aws s3api get-bucket-notification-configuration \
  --bucket your-transaction-bucket
```

---

### Step 5: Create IAM User/Role

Create an IAM user with permissions to access S3 and SQS.

#### Option A: IAM User (for development/testing)

**Using AWS Console:**
1. Go to IAM → Users
2. Click "Create user"
3. **User name**: `transaction-batch-app`
4. Click "Next"
5. **Permissions**: Select "Attach policies directly"
6. Add these policies:
   - Search and select: `AmazonS3ReadOnlyAccess`
   - Search and select: `AmazonSQSFullAccess`
   - OR create custom policy (see below)
7. Click "Next" → "Create user"
8. Select the user → "Security credentials" tab
9. Click "Create access key"
10. **Use case**: Application running outside AWS
11. **Copy Access Key ID and Secret Access Key** - you'll need these!

**Using AWS CLI:**
```bash
# Create user
aws iam create-user --user-name transaction-batch-app

# Attach policies
aws iam attach-user-policy \
  --user-name transaction-batch-app \
  --policy-arn arn:aws:iam::aws:policy/AmazonS3ReadOnlyAccess

aws iam attach-user-policy \
  --user-name transaction-batch-app \
  --policy-arn arn:aws:iam::aws:policy/AmazonSQSFullAccess

# Create access key
aws iam create-access-key --user-name transaction-batch-app
# Save the AccessKeyId and SecretAccessKey from output!
```

#### Option B: Custom IAM Policy (Recommended - Least Privilege)

Create a custom policy with minimal required permissions:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "S3ReadAccess",
      "Effect": "Allow",
      "Action": [
        "s3:GetObject",
        "s3:HeadObject"
      ],
      "Resource": "arn:aws:s3:::your-transaction-bucket/*"
    },
    {
      "Sid": "S3ListBucket",
      "Effect": "Allow",
      "Action": [
        "s3:ListBucket"
      ],
      "Resource": "arn:aws:s3:::your-transaction-bucket"
    },
    {
      "Sid": "SQSAccess",
      "Effect": "Allow",
      "Action": [
        "sqs:ReceiveMessage",
        "sqs:DeleteMessage",
        "sqs:GetQueueAttributes",
        "sqs:ChangeMessageVisibility"
      ],
      "Resource": "arn:aws:sqs:ap-south-1:YOUR-ACCOUNT-ID:transaction-file-queue"
    }
  ]
}
```

**Apply custom policy:**

```bash
# Create policy file
cat > custom-policy.json << 'EOF'
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "S3ReadAccess",
      "Effect": "Allow",
      "Action": ["s3:GetObject", "s3:HeadObject"],
      "Resource": "arn:aws:s3:::your-transaction-bucket/*"
    },
    {
      "Sid": "SQSAccess",
      "Effect": "Allow",
      "Action": ["sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes"],
      "Resource": "arn:aws:sqs:ap-south-1:YOUR-ACCOUNT-ID:transaction-file-queue"
    }
  ]
}
EOF

# Create policy
aws iam create-policy \
  --policy-name TransactionBatchAppPolicy \
  --policy-document file://custom-policy.json

# Attach to user
aws iam attach-user-policy \
  --user-name transaction-batch-app \
  --policy-arn arn:aws:iam::YOUR-ACCOUNT-ID:policy/TransactionBatchAppPolicy
```

#### Option C: IAM Role (for EC2/ECS deployment)

If deploying on EC2 or ECS, use IAM roles:

```bash
# Create role
aws iam create-role \
  --role-name TransactionBatchRole \
  --assume-role-policy-document '{
    "Version": "2012-10-17",
    "Statement": [{
      "Effect": "Allow",
      "Principal": {"Service": "ec2.amazonaws.com"},
      "Action": "sts:AssumeRole"
    }]
  }'

# Attach policy
aws iam attach-role-policy \
  --role-name TransactionBatchRole \
  --policy-arn arn:aws:iam::YOUR-ACCOUNT-ID:policy/TransactionBatchAppPolicy

# Create instance profile
aws iam create-instance-profile \
  --instance-profile-name TransactionBatchProfile

# Add role to instance profile
aws iam add-role-to-instance-profile \
  --instance-profile-name TransactionBatchProfile \
  --role-name TransactionBatchRole
```

---

### Step 6: Test Configuration

#### Test 1: Upload file to S3
```bash
# Create test file
echo "test content" > test-file.txt

# Upload
aws s3 cp test-file.txt s3://your-transaction-bucket/

# Verify upload
aws s3 ls s3://your-transaction-bucket/
```

#### Test 2: Check SQS for message
```bash
# Receive messages (should show S3 event notification)
aws sqs receive-message \
  --queue-url https://sqs.ap-south-1.amazonaws.com/YOUR-ACCOUNT-ID/transaction-file-queue \
  --max-number-of-messages 1
```

Expected output:
```json
{
  "Messages": [
    {
      "MessageId": "...",
      "Body": "{\"Records\":[{\"eventName\":\"ObjectCreated:Put\",...}]}",
      ...
    }
  ]
}
```

If you see a message with S3 event data, **configuration is successful!** ✅

#### Test 3: Verify S3 access with credentials
```bash
# Configure AWS CLI with your access keys
aws configure set aws_access_key_id YOUR_ACCESS_KEY
aws configure set aws_secret_access_key YOUR_SECRET_KEY
aws configure set region ap-south-1

# Test S3 access
aws s3 ls s3://your-transaction-bucket/
```

---

### Step 7: Collect Configuration Values

Create a file with all your configuration values:

```bash
# Configuration Values for Application
AWS_REGION=ap-south-1
AWS_ACCOUNT_ID=123456789012
S3_BUCKET_NAME=your-transaction-bucket
SQS_QUEUE_URL=https://sqs.ap-south-1.amazonaws.com/123456789012/transaction-file-queue
AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE
AWS_SECRET_ACCESS_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY
```

**⚠️ Security Note:** Never commit these values to Git! Use environment variables or AWS Secrets Manager.

---

## Quick Reference Commands

### Get Account ID
```bash
aws sts get-caller-identity --query Account --output text
```

### Get Queue ARN
```bash
aws sqs get-queue-attributes \
  --queue-url YOUR_QUEUE_URL \
  --attribute-names QueueArn
```

### List S3 Buckets
```bash
aws s3 ls
```

### List SQS Queues
```bash
aws sqs list-queues
```

### Delete Test Messages
```bash
aws sqs purge-queue --queue-url YOUR_QUEUE_URL
```

### Check S3 Notification Config
```bash
aws s3api get-bucket-notification-configuration \
  --bucket your-transaction-bucket
```

---

## Troubleshooting

### Issue: Messages not appearing in SQS

**Checks:**
1. Verify S3 event notification is configured
   ```bash
   aws s3api get-bucket-notification-configuration --bucket your-bucket
   ```

2. Check SQS policy allows S3
   ```bash
   aws sqs get-queue-attributes --queue-url YOUR_URL --attribute-names Policy
   ```

3. Verify bucket and queue are in same region

4. Check S3 bucket CloudTrail logs for notification delivery

### Issue: Access Denied on S3

**Checks:**
1. Verify IAM user has S3 read permissions
   ```bash
   aws iam list-attached-user-policies --user-name transaction-batch-app
   ```

2. Test with AWS CLI
   ```bash
   aws s3 ls s3://your-bucket
   ```

3. Check bucket policy doesn't block access

### Issue: SQS permission errors

**Checks:**
1. Verify IAM user has SQS permissions
2. Check queue exists
   ```bash
   aws sqs get-queue-url --queue-name transaction-file-queue
   ```

---

## Cost Estimation

### S3 Costs (ap-south-1)
- Storage: $0.023 per GB/month
- PUT requests: $0.005 per 1,000 requests
- GET requests: $0.0004 per 1,000 requests

### SQS Costs
- Standard Queue: First 1M requests/month FREE
- Additional: $0.40 per 1M requests

### Example: 1,000 files/day
- S3 Storage (1GB): ~$0.02/month
- S3 Requests (1000 uploads + 1000 downloads): ~$0.01/month
- SQS (1000 messages): FREE (under 1M)

**Total: ~$0.03/month** for this workload

---

## Security Best Practices

1. **Use IAM Roles** instead of access keys when running on AWS (EC2/ECS/Lambda)
2. **Rotate access keys** regularly (every 90 days)
3. **Enable MFA** for AWS Console access
4. **Use AWS Secrets Manager** to store credentials in production
5. **Enable S3 bucket versioning** for data protection
6. **Enable CloudTrail** for audit logging
7. **Use VPC endpoints** for S3/SQS access from private subnets
8. **Enable S3 server-side encryption** (SSE-S3 or SSE-KMS)

---

## Next Steps

After completing AWS setup:

1. ✅ Update `application.yml` with your configuration values
2. ✅ Test the application locally
3. ✅ Upload sample file to S3
4. ✅ Verify processing in application logs
5. ✅ Check database for loaded records

**AWS Setup Complete!** 🎉
