package com.severinu.dynamicpricing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kinesis.KinesisClient;

/**
 * Creates the AWS SDK v2 Kinesis client used to publish shopper events.
 *
 * <p>Same credential rules as the DynamoDB client: the default provider chain, so local
 * credentials during development and the instance profile role on EC2.
 */
@Configuration
public class KinesisConfig {

    @Bean
    public KinesisClient kinesisClient(KinesisProperties properties, ExecutionInterceptor awsSdkTracingInterceptor) {
        return KinesisClient.builder()
                .region(Region.of(properties.region()))
                .overrideConfiguration(config -> config.addExecutionInterceptor(awsSdkTracingInterceptor))
                .build();
    }
}