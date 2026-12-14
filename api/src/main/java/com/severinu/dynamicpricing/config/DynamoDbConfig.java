package com.severinu.dynamicpricing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/**
 * Creates the AWS SDK v2 DynamoDB client used by the whole application.
 *
 * <p>Credentials are resolved by the SDK's default provider chain: environment variables
 * or the local AWS profile during development, and the instance profile role on EC2.
 * No access keys are stored in the application. The client is thread-safe and meant
 * to be shared, so there is exactly one.
 */
@Configuration
public class DynamoDbConfig {

    @Bean
    public DynamoDbClient dynamoDbClient(DynamoDbProperties properties, ExecutionInterceptor awsSdkTracingInterceptor) {
        return DynamoDbClient.builder()
                .region(Region.of(properties.region()))
                .overrideConfiguration(config -> config.addExecutionInterceptor(awsSdkTracingInterceptor))
                .build();
    }
}