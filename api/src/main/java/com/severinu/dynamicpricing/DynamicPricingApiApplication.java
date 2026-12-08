package com.severinu.dynamicpricing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of the Dynamic Pricing API.
 *
 * <p>{@link ConfigurationPropertiesScan} registers every {@code @ConfigurationProperties}
 * record in this package tree, so settings classes need no extra annotations to be picked up.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class DynamicPricingApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(DynamicPricingApiApplication.class, args);
    }
}