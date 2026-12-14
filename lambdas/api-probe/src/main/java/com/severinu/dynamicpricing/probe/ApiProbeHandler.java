package com.severinu.dynamicpricing.probe;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.time.Clock;
import java.util.function.Supplier;

/**
 * Entry point of the api-probe Lambda, invoked by EventBridge Scheduler with the check to run:
 * {@code {"check":"health"}} every few minutes, {@code {"check":"security"}} a few times a day.
 *
 * <p>A failed check is a result, not an error: it is published as a metric and the alarm on that
 * metric sends the email. The invocation fails only when the probe itself is broken (unknown
 * check, missing configuration); the probe errors alarm reports that.
 */
public class ApiProbeHandler implements RequestStreamHandler {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HealthCheck healthCheck;
    private final Supplier<SecurityProbe> securityProbe;
    private final ProbeMetrics metrics;

    public ApiProbeHandler() {
        this(URI.create(requiredEnv("API_BASE_URL")), requiredEnv("ENVIRONMENT"), Clock.systemUTC());
    }

    private ApiProbeHandler(URI apiBaseUrl, String environment, Clock clock) {
        this(new HealthCheck(apiBaseUrl),
                () -> new SecurityProbe(apiBaseUrl, requiredEnv("ISSUER_URI"), environment, clock),
                new ProbeMetrics(environment, System.out, clock));
    }

    ApiProbeHandler(HealthCheck healthCheck, Supplier<SecurityProbe> securityProbe, ProbeMetrics metrics) {
        this.healthCheck = healthCheck;
        this.securityProbe = securityProbe;
        this.metrics = metrics;
    }

    @Override
    public void handleRequest(InputStream input, OutputStream output, Context context) {
        String check = requestedCheck(JSON.readTree(input));
        switch (check) {
            case "health" -> {
                HealthResult result = healthCheck.run();
                metrics.apiHealth(result);
                JSON.writeValue(output, result);
            }
            case "security" -> {
                SecurityReport report = securityProbe.get().run();
                metrics.securityRun(report);
                JSON.writeValue(output, report);
            }
            default -> throw new IllegalArgumentException("Unknown check: " + check);
        }
    }

    private static String requestedCheck(JsonNode request) {
        JsonNode check = request == null ? null : request.get("check");
        return check == null || check.isNull() ? "health" : check.asString();
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set");
        }
        return value;
    }
}
