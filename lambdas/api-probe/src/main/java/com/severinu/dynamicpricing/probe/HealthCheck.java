package com.severinu.dynamicpricing.probe;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Calls the public health endpoint of the API, the one endpoint that needs no token, and decides
 * whether the API is up. Healthy means HTTP 200 with {@code "status":"UP"}; anything else, a
 * timeout included, is unhealthy with the reason attached.
 */
public final class HealthCheck {

    static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final URI healthUri;
    private final HttpClient client;

    public HealthCheck(URI apiBaseUrl) {
        this.healthUri = apiBaseUrl.resolve("/actuator/health");
        this.client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public HealthResult run() {
        HttpRequest request = HttpRequest.newBuilder(healthUri).timeout(TIMEOUT).GET().build();
        long started = System.nanoTime();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            long latencyMs = elapsedMs(started);
            if (response.statusCode() != 200) {
                return new HealthResult(false, response.statusCode(), latencyMs, "HTTP " + response.statusCode());
            }
            String status = status(response.body());
            return "UP".equals(status)
                    ? new HealthResult(true, 200, latencyMs, null)
                    : new HealthResult(false, 200, latencyMs, "status " + status);
        } catch (IOException e) {
            return new HealthResult(false, 0, elapsedMs(started), e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new HealthResult(false, 0, elapsedMs(started), "interrupted");
        }
    }

    private static String status(String body) {
        try {
            JsonNode status = JSON.readTree(body).get("status");
            return status == null ? "missing" : status.asString();
        } catch (JacksonException e) {
            return "unreadable";
        }
    }

    private static long elapsedMs(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }
}
