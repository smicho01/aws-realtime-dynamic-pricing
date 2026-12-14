package com.severinu.dynamicpricing.probe;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class HealthCheckTest {

    @Test
    void healthyWhenTheApiReportsUp() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "{\"status\":\"UP\"}")) {
            HealthResult result = new HealthCheck(api.baseUrl()).run();

            assertThat(result.healthy()).isTrue();
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.problem()).isNull();
        }
    }

    @Test
    void unhealthyWhenTheApiReportsDown() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "{\"status\":\"DOWN\"}")) {
            HealthResult result = new HealthCheck(api.baseUrl()).run();

            assertThat(result.healthy()).isFalse();
            assertThat(result.problem()).isEqualTo("status DOWN");
        }
    }

    @Test
    void unhealthyOnAnErrorStatus() throws IOException {
        try (FakeApi api = FakeApi.answering(503, "{\"status\":\"DOWN\"}")) {
            HealthResult result = new HealthCheck(api.baseUrl()).run();

            assertThat(result.healthy()).isFalse();
            assertThat(result.statusCode()).isEqualTo(503);
            assertThat(result.problem()).isEqualTo("HTTP 503");
        }
    }

    @Test
    void unhealthyWhenTheBodyIsNotJson() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "<html>proxy page</html>")) {
            HealthResult result = new HealthCheck(api.baseUrl()).run();

            assertThat(result.healthy()).isFalse();
            assertThat(result.problem()).isEqualTo("status unreadable");
        }
    }

    @Test
    void unhealthyWhenNothingListens() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        HealthResult result = new HealthCheck(URI.create("http://127.0.0.1:" + closedPort)).run();

        assertThat(result.healthy()).isFalse();
        assertThat(result.statusCode()).isZero();
        assertThat(result.problem()).isEqualTo("ConnectException");
    }
}
