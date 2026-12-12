package com.severinu.dynamicpricing.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Lets the allowed browser origins read prices and send events.
 *
 * <p>Only the shop endpoints are open to other origins; actuator and the OpenAPI document are
 * not. A preflight answer is cached by the browser for an hour, so a page does not send an
 * OPTIONS request before every event.
 *
 * <p>{@link EnableConfigurationProperties} registers {@link CorsProperties} here as well as through
 * the scan of the application class: {@code @WebMvcTest} slices load this configurer but not
 * the scan, and every controller test runs with CORS in place.
 */
@Configuration
@EnableConfigurationProperties(CorsProperties.class)
public class CorsConfig implements WebMvcConfigurer {

    private static final long PREFLIGHT_CACHE_SECONDS = 3600;

    private final CorsProperties properties;

    public CorsConfig(CorsProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = properties.allowedOrigins().toArray(String[]::new);
        registry.addMapping("/products/**")
                .allowedOrigins(origins)
                .allowedMethods("GET")
                .maxAge(PREFLIGHT_CACHE_SECONDS);
        registry.addMapping("/events")
                .allowedOrigins(origins)
                .allowedMethods("POST")
                .allowedHeaders("Content-Type")
                .maxAge(PREFLIGHT_CACHE_SECONDS);
    }
}
