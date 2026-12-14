package com.severinu.dynamicpricing.probe;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ProbeMetricsTest {

    private static final Instant NOW = Instant.parse("2026-12-13T22:00:00Z");

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final ProbeMetrics metrics = new ProbeMetrics("np",
            new PrintStream(output, true, StandardCharsets.UTF_8), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void writesAHealthyApiAsAnEmbeddedMetric() {
        metrics.apiHealth(new HealthResult(true, 200, 12, null));

        JsonNode line = onlyLine();
        JsonNode definition = line.at("/_aws/CloudWatchMetrics/0");
        assertThat(line.at("/_aws/Timestamp").asLong()).isEqualTo(NOW.toEpochMilli());
        assertThat(definition.get("Namespace").asString()).isEqualTo("RealtimeDynamicPricing");
        assertThat(definition.at("/Dimensions/0/0").asString()).isEqualTo("Environment");
        assertThat(definition.at("/Metrics/0/Name").asString()).isEqualTo("ApiHealthy");
        assertThat(line.get("Environment").asString()).isEqualTo("np");
        assertThat(line.get("ApiHealthy").asInt()).isEqualTo(1);
        assertThat(line.get("latencyMs").asLong()).isEqualTo(12);
        assertThat(line.has("problem")).isFalse();
    }

    @Test
    void writesAnUnhealthyApiWithTheReason() {
        metrics.apiHealth(new HealthResult(false, 0, 5000, "HttpConnectTimeoutException"));

        JsonNode line = onlyLine();
        assertThat(line.get("ApiHealthy").asInt()).isZero();
        assertThat(line.get("level").asString()).isEqualTo("WARN");
        assertThat(line.get("problem").asString()).isEqualTo("HttpConnectTimeoutException");
    }

    private JsonNode onlyLine() {
        String text = output.toString(StandardCharsets.UTF_8).strip();
        assertThat(text.lines()).hasSize(1);
        return JsonMapper.builder().build().readTree(text);
    }
}
