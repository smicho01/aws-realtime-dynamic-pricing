package com.severinu.dynamicpricing.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import com.severinu.dynamicpricing.security.AuthProperties;
import org.springframework.stereotype.Component;

/**
 * Logs the application version, target environment, tables, events stream, allowed browser
 * origins and the source of the token issuer once the application has started.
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
    private final CorsProperties corsProperties;
    private final AuthProperties authProperties;

    public StartupInfoLogger(@Value("${app.environment}") String environment,
                             @Value("${app.version}") String version,
                             DynamoDbProperties dynamoDbProperties,
                             KinesisProperties kinesisProperties,
                             CorsProperties corsProperties,
                             AuthProperties authProperties) {
        this.environment = environment;
        this.version = version;
        this.dynamoDbProperties = dynamoDbProperties;
        this.kinesisProperties = kinesisProperties;
        this.corsProperties = corsProperties;
        this.authProperties = authProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logTarget() {
        log.info("Version: {} | Environment: {} | Tables: {}, {}, {} | Events stream: {} | region: {} | CORS: {} | Token issuer: {}",
                version, environment, dynamoDbProperties.productsTable(), dynamoDbProperties.demandTable(),
                dynamoDbProperties.priceHistoryTable(), kinesisProperties.streamName(), dynamoDbProperties.region(),
                String.join(", ", corsProperties.allowedOrigins()), issuerSource());
    }

    private String issuerSource() {
        return authProperties.hasIssuerUri()
                ? authProperties.issuerUri()
                : "SSM " + authProperties.issuerParameter() + " (read on the first request)";
    }
}
