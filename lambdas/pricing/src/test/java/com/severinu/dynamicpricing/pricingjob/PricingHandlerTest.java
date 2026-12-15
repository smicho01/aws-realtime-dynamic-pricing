package com.severinu.dynamicpricing.pricingjob;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class PricingHandlerTest {

    private static final Instant NOW = Instant.parse("2026-12-15T09:00:00Z");

    private final PricingJob job = mock(PricingJob.class);
    private final ByteArrayOutputStream metricLines = new ByteArrayOutputStream();
    private final PricingMetrics metrics = new PricingMetrics(
            "np", new PrintStream(metricLines, true, StandardCharsets.UTF_8), Clock.fixed(NOW, ZoneOffset.UTC));
    private final PricingHandler handler = new PricingHandler(job, metrics);
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    @Test
    void returnsTheRunSummary() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 1, 25, 1, 1, 0, 0, 0, 0, 4, 180, 0, null));

        handler.handleRequest(emptyInput(), output, null);

        assertThat(output.toString(StandardCharsets.UTF_8))
                .contains("\"products\":30", "\"raised\":2", "\"lowered\":1", "\"durationMs\":180");
    }

    @Test
    void failsTheInvocationWhenTheRunIsIncomplete() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 0, 25, 0, 0, 0, 0, 1, 2, 2, 180, 0, null));

        assertThatThrownBy(() -> handler.handleRequest(emptyInput(), output, null))
                .isInstanceOf(PricingRunFailedException.class)
                .hasMessage("Pricing run incomplete: 2 products failed, 1 price changes not published");
        assertThat(output.size()).isZero();
    }

    @Test
    void theRunSpanCarriesTheCounts() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 1, 25, 1, 1, 0, 0, 0, 0, 4, 180, 0, null));
        InMemorySpanExporter spans = InMemorySpanExporter.create();

        new PricingHandler(job, Tracing.exportingTo(spans, "np-pricing"), metrics).handleRequest(emptyInput(), output, null);

        var attributes = spans.getFinishedSpanItems().getFirst().getAttributes();
        assertThat(attributes.get(AttributeKey.longKey("pricing.products"))).isEqualTo(30);
        assertThat(attributes.get(AttributeKey.longKey("pricing.raised"))).isEqualTo(2);
    }

    @Test
    void anIncompleteRunMarksTheSpanAsFailed() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 0, 25, 0, 0, 0, 0, 1, 2, 2, 180, 0, null));
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        PricingHandler traced = new PricingHandler(job, Tracing.exportingTo(spans, "np-pricing"), metrics);

        assertThatThrownBy(() -> traced.handleRequest(emptyInput(), output, null))
                .isInstanceOf(PricingRunFailedException.class);
        assertThat(spans.getFinishedSpanItems().getFirst().getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void publishesTheFakeDemandMetricsInEmbeddedMetricFormat() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 1, 23, 1, 1, 2, 0, 0, 0, 4, 180, 240, "p-007"));

        handler.handleRequest(emptyInput(), output, null);

        JsonNode line = JsonMapper.builder().build().readTree(metricLines.toString(StandardCharsets.UTF_8));
        assertThat(line.path("message").asString()).isEqualTo("Pricing metrics");
        assertThat(line.path("Environment").asString()).isEqualTo("np");
        assertThat(line.path("DemandAnomaliesHeld").asLong()).isEqualTo(2);
        assertThat(line.path("MaxEventsPerProductPerMinute").asLong()).isEqualTo(240);
        assertThat(line.path("busiestProductId").asString()).isEqualTo("p-007");
        JsonNode metadata = line.path("_aws");
        assertThat(metadata.path("Timestamp").asLong()).isEqualTo(NOW.toEpochMilli());
        JsonNode directive = metadata.path("CloudWatchMetrics").get(0);
        assertThat(directive.path("Namespace").asString()).isEqualTo("RealtimeDynamicPricing");
        assertThat(directive.path("Dimensions").toString()).isEqualTo("[[\"Environment\"]]");
        assertThat(directive.path("Metrics").findValuesAsString("Name"))
                .containsExactly("DemandAnomaliesHeld", "MaxEventsPerProductPerMinute");
    }

    @Test
    void publishesTheMetricsOfAnIncompleteRunToo() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 0, 25, 0, 0, 0, 0, 1, 2, 2, 180, 0, null));

        assertThatThrownBy(() -> handler.handleRequest(emptyInput(), output, null))
                .isInstanceOf(PricingRunFailedException.class);
        assertThat(metricLines.toString(StandardCharsets.UTF_8)).contains("\"DemandAnomaliesHeld\":0");
    }

    private static ByteArrayInputStream emptyInput() {
        return new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8));
    }
}
