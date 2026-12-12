package com.severinu.dynamicpricing.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * DynamoDB settings bound from the {@code app.dynamodb} section of application.yml.
 *
 * <p>Validated at startup, so a missing table name stops the application immediately
 * instead of failing on the first request. Table names default to the naming convention
 * of the CloudFormation stack and can be overridden with PRODUCTS_TABLE_NAME and
 * DEMAND_TABLE_NAME.
 *
 * @param region        AWS region of the tables, for example {@code eu-west-2}
 * @param productsTable name of the products table, the system of record for prices
 * @param demandTable   name of the demand table, views, carts and orders per product and minute
 */
@Validated
@ConfigurationProperties(prefix = "app.dynamodb")
public record DynamoDbProperties(
        @NotBlank String region,
        @NotBlank String productsTable,
        @NotBlank String demandTable
) {
}