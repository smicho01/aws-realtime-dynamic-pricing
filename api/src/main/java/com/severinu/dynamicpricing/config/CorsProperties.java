package com.severinu.dynamicpricing.config;

import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * Browser origins allowed to call the API, bound from {@code app.cors}.
 *
 * <p>Set per environment in {@code environments/<env>.yml}, overridable with
 * CORS_ALLOWED_ORIGINS (comma-separated). Only browsers need this: curl, scripts and a shop's
 * backend ignore CORS.
 *
 * @param allowedOrigins exact origins such as {@code http://localhost:5173}, no wildcards
 */
@Validated
@ConfigurationProperties(prefix = "app.cors")
public record CorsProperties(@NotEmpty List<String> allowedOrigins) {
}
