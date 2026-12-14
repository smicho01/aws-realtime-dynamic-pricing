package com.severinu.dynamicpricing.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.awssdk.v2_2.AwsSdkTelemetry;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;

/**
 * Tracing of the API: Spring Boot traces every HTTP request, the interceptor adds a span for
 * each DynamoDB and Kinesis call, and the filter makes sure only the API decides what is traced.
 */
@Configuration
public class TracingConfig {

    @Bean
    public ExecutionInterceptor awsSdkTracingInterceptor(OpenTelemetry openTelemetry) {
        return AwsSdkTelemetry.create(openTelemetry).createExecutionInterceptor();
    }

    @Bean
    public FilterRegistrationBean<IncomingTraceHeadersFilter> incomingTraceHeadersFilter() {
        var registration = new FilterRegistrationBean<>(new IncomingTraceHeadersFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
