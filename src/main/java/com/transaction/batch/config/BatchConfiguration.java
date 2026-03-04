package com.transaction.batch.config;

import com.transaction.batch.model.TransactionProcess;
import com.transaction.batch.model.TransactionRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.ItemReader;
import org.springframework.batch.item.file.FlatFileItemReader;
import org.springframework.batch.item.file.builder.FlatFileItemReaderBuilder;
import org.springframework.batch.item.file.transform.DelimitedLineTokenizer;
import org.springframework.batch.item.file.transform.IncorrectTokenCountException;
import org.springframework.batch.item.file.FlatFileParseException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.InputStreamResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.io.InputStream;

/**
 * Spring Batch configuration for transaction file processing
 */
@Configuration
@RequiredArgsConstructor
@Slf4j
public class BatchConfiguration {
    
    @Value("${batch.chunk-size:1000}")
    private int chunkSize;
    
    @Value("${batch.skip-limit:2147483647}")
    private int skipLimit;
    
    @Value("${batch.file-delimiter:#}")
    private String fileDelimiter;
    
    @Value("${batch.enable-dml-error-logging:true}")
    private boolean enableDmlErrorLogging;
    
    public final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final TransactionProcessor transactionProcessor;
    private final DataSource dataSource;
    
    /**
     * Configure JdbcTemplate bean for batch operations
     */
    @Bean
    public JdbcTemplate jdbcTemplate() {
        return new JdbcTemplate(dataSource);
    }
    
    public boolean isEnableDmlErrorLogging() {
        return enableDmlErrorLogging;
    }
    
    /**
     * Creates a FlatFileItemReader to read transaction records from S3 stream
     */
    public FlatFileItemReader<TransactionRecord> createReader(InputStream inputStream, String fileName) {
        DelimitedLineTokenizer tokenizer = new DelimitedLineTokenizer();
        tokenizer.setDelimiter(fileDelimiter);
        tokenizer.setNames("customerId", "transNum", "transactionId", "transactionDate",
                          "withdrawalAmount", "depositAmount", "transactionType", "balance");
        
        return new FlatFileItemReaderBuilder<TransactionRecord>()
                .name("transactionItemReader")
                .resource(new InputStreamResource(inputStream))
                .lineTokenizer(tokenizer)
                .fieldSetMapper(fieldSet -> new TransactionRecord(
                        fieldSet.readString("customerId"),
                        fieldSet.readString("transNum"),
                        fieldSet.readString("transactionId"),
                        fieldSet.readDate("transactionDate", "yyyy-MM-dd").toInstant()
                                .atZone(java.time.ZoneId.systemDefault()).toLocalDate(),
                        fieldSet.readBigDecimal("withdrawalAmount"),
                        fieldSet.readBigDecimal("depositAmount"),
                        fieldSet.readString("transactionType"),
                        fieldSet.readBigDecimal("balance"),
                        fileName
                ))
                .linesToSkip(1) // Skip header line if exists
                .build();
    }
    
    /**
     * Creates a step for processing transaction file
     */
    public Step createProcessingStep(ItemReader<TransactionRecord> reader, String stepName, 
                                     TransactionItemWriter transactionItemWriter) {
        return new StepBuilder(stepName, jobRepository)
                .<TransactionRecord, TransactionProcess>chunk(chunkSize, transactionManager)
                .reader(reader)
                .processor(transactionProcessor)
                .writer(transactionItemWriter)
                .faultTolerant()
                .skipLimit(skipLimit)
                .skip(FlatFileParseException.class)               // bad line format
                .skip(IncorrectTokenCountException.class)         // wrong number of fields
                .skip(DataIntegrityViolationException.class)      // DB constraint violation (ERR$ captures these)
                .skip(InvalidDataAccessResourceUsageException.class) // Oracle type/syntax errors
                .skip(PessimisticLockingFailureException.class)   // ORA-00060 deadlock / ORA-00054 lock timeout
                .listener(new TransactionStepListener())
                .build();
    }
}
