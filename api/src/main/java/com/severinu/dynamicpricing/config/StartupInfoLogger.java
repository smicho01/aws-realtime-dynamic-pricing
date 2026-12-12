package com.severinu.dynamicpricing.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Logs the application version, target environment, tables and events stream once
 * the application has started.
 *
 * <p>The environment is selected with the APP_ENVIRONMENT variable rather than Spring
 * profiles, so the same jar runs anywhere and the runtime decides which data it uses.
 * The version comes from pom.xml through Maven resource filtering ({@code @project.version@}
 * in application.yml), so it is never maintained by hand.
 */
@Component
public class StartupInfoLogger {

    private static final Logger log = LoggerFactory.getLogger(StartupInfoLogger.class);

    private final String environment;
    private final String version;
    private final DynamoDbProperties dynamoDbProperties;
    private final KinesisProperties kinesisProperties;

    public StartupInfoLogger(@Value("${app.environment}") String environment,
                             @Value("${app.version}") String version,
                             DynamoDbProperties dynamoDbProperties,
                             KinesisProperties kinesisProperties) {
        this.environment = environment;
        this.version = version;
        this.dynamoDbProperties = dynamoDbProperties;
        this.kinesisProperties = kinesisProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logTarget() {
        log.info("Version: {} | Environment: {} | Tables: {}, {}, {} | Events stream: {} | region: {}",
                version, environment, dynamoDbProperties.productsTable(), dynamoDbProperties.demandTable(),
                dynamoDbProperties.priceHistoryTable(), kinesisProperties.streamName(), dynamoDbProperties.region());
    }
}