package com.severinu.dynamicpricing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Provides the clock used for server-side timestamps. Injecting a {@link Clock} instead of
 * calling {@code Instant.now()} lets tests fix the time and assert exact values.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}