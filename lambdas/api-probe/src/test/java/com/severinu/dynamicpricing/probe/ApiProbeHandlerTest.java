package com.severinu.dynamicpricing.probe;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiProbeHandlerTest {

    private final ByteArrayOutputStream logs = new ByteArrayOutputStream();
    private final ByteArrayOutputStream response = new ByteArrayOutputStream();

    @Test
    void healthCheckPublishesTheMetricAndReturnsTheResult() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "{\"status\":\"UP\"}")) {
            handlerFor(api).handleRequest(input("{\"check\":\"health\"}"), response, null);
        }

        assertThat(logs.toString(StandardCharsets.UTF_8)).contains("\"ApiHealthy\":1");
        assertThat(response.toString(StandardCharsets.UTF_8)).contains("\"healthy\":true");
    }

    @Test
    void anEmptyRequestRunsTheHealthCheck() throws IOException {
        try (FakeApi api = FakeApi.answering(503, "")) {
            handlerFor(api).handleRequest(input("{}"), response, null);
        }

        assertThat(logs.toString(StandardCharsets.UTF_8)).contains("\"ApiHealthy\":0", "\"problem\":\"HTTP 503\"");
    }

    @Test
    void anUnknownCheckFailsTheInvocation() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "{\"status\":\"UP\"}")) {
            ApiProbeHandler handler = handlerFor(api);

            assertThatThrownBy(() -> handler.handleRequest(input("{\"check\":\"everything\"}"), response, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Unknown check: everything");
        }
        assertThat(logs.size()).isZero();
    }

    @Test
    void securityCheckPublishesTheBreachCount() throws IOException {
        try (FakeApi api = FakeApi.answering(401, "")) {
            handlerFor(api).handleRequest(input("{\"check\":\"security\"}"), response, null);
        }

        assertThat(logs.toString(StandardCharsets.UTF_8))
                .contains("\"SecurityProbeBreaches\":0", "\"attempts\":16", "\"blocked\":16");
        assertThat(response.toString(StandardCharsets.UTF_8)).contains("\"outcome\":\"BLOCKED\"");
    }

    @Test
    void aBreachIsLoggedAsAnError() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "[]")) {
            handlerFor(api).handleRequest(input("{\"check\":\"security\"}"), response, null);
        }

        assertThat(logs.toString(StandardCharsets.UTF_8))
                .contains("\"message\":\"Security probe breach\"", "\"SecurityProbeBreaches\":16");
    }

    private ApiProbeHandler handlerFor(FakeApi api) {
        return new ApiProbeHandler(new HealthCheck(api.baseUrl()),
                () -> new SecurityProbe(api.baseUrl(), "https://issuer.example", "np", Clock.systemUTC()),
                new ProbeMetrics("np", new PrintStream(logs, true, StandardCharsets.UTF_8), Clock.systemUTC()));
    }

    private static ByteArrayInputStream input(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }
}
