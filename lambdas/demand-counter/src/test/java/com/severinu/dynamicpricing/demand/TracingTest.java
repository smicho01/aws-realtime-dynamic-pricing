package com.severinu.dynamicpricing.demand;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.distro.opentelemetry.exporter.xray.udp.trace.AwsXrayUdpSpanExporterBuilder;

import com.sun.net.httpserver.HttpServer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class TracingTest {

    private static final String TRACE_HEADER_PROPERTY = "com.amazonaws.xray.traceHeader";
    private static final String SAMPLED_HEADER = "Root=1-5759e988-bd862e3fe1be46a994272793;Parent=53995c3f42cd8ad8;Sampled=1";

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final Tracing tracing = Tracing.exportingTo(exporter, "np-demand-counter");

    @AfterEach
    void clearTraceHeader() {
        System.clearProperty(TRACE_HEADER_PROPERTY);
    }

    @Test
    void anInvocationContinuesTheTraceLambdaStarted() {
        System.setProperty(TRACE_HEADER_PROPERTY, SAMPLED_HEADER);

        String result = tracing.invocation(() -> "done");

        assertThat(result).isEqualTo("done");
        SpanData span = exporter.getFinishedSpanItems().getFirst();
        assertThat(span.getName()).isEqualTo("np-demand-counter");
        assertThat(span.getKind()).isEqualTo(SpanKind.SERVER);
        assertThat(span.getTraceId()).isEqualTo("5759e988bd862e3fe1be46a994272793");
        assertThat(span.getParentSpanId()).isEqualTo("53995c3f42cd8ad8");
    }

    @Test
    void anInvocationLambdaDidNotSampleRecordsNothing() {
        System.setProperty(TRACE_HEADER_PROPERTY, SAMPLED_HEADER.replace("Sampled=1", "Sampled=0"));

        tracing.invocation(() -> "done");

        assertThat(exporter.getFinishedSpanItems()).isEmpty();
    }

    @Test
    void anEventWithoutValidTraceContextRunsWithoutSpan() {
        assertThat(tracing.eventFromRequest(null, () -> "counted")).isEqualTo("counted");
        assertThat(tracing.eventFromRequest("not-a-traceparent", () -> "counted")).isEqualTo("counted");

        assertThat(exporter.getFinishedSpanItems()).isEmpty();
    }

    @Test
    void anEventFromAnUnsampledRequestRecordsNothing() {
        tracing.eventFromRequest("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-00", () -> "counted");

        assertThat(exporter.getFinishedSpanItems()).isEmpty();
    }

    @Test
    void aFailedEventIsMarkedOnItsSpan() {
        assertThatThrownBy(() -> tracing.eventFromRequest("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", () -> {
            throw new IllegalStateException("throttled");
        })).isInstanceOf(IllegalStateException.class);

        SpanData span = exporter.getFinishedSpanItems().getFirst();
        assertThat(span.getKind()).isEqualTo(SpanKind.CONSUMER);
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void aFailureIsRecordedOnTheSpanAndRethrown() {
        System.setProperty(TRACE_HEADER_PROPERTY, SAMPLED_HEADER);

        assertThatThrownBy(() -> tracing.invocation(() -> {
            throw new IllegalStateException("table missing");
        })).isInstanceOf(IllegalStateException.class);

        SpanData span = exporter.getFinishedSpanItems().getFirst();
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(span.getEvents()).extracting(EventData::getName).contains("exception");
    }

    @Test
    void everyAwsSdkCallBecomesAChildSpan() throws IOException {
        System.setProperty(TRACE_HEADER_PROPERTY, SAMPLED_HEADER);
        HttpServer dynamoDb = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        dynamoDb.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/x-amz-json-1.0");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        dynamoDb.start();
        try (DynamoDbClient client = DynamoDbClient.builder()
                .region(Region.EU_WEST_2)
                .endpointOverride(URI.create("http://127.0.0.1:" + dynamoDb.getAddress().getPort()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .httpClient(UrlConnectionHttpClient.create())
                .overrideConfiguration(config -> config.addExecutionInterceptor(tracing.awsSdkInterceptor()))
                .build()) {

            tracing.invocation(() -> client.getItem(request -> request.tableName("products")
                    .key(Map.of("productId", AttributeValue.fromS("p-001")))));
        } finally {
            dynamoDb.stop(0);
        }

        List<SpanData> spans = exporter.getFinishedSpanItems();
        SpanData invocation = spans.stream().filter(span -> span.getKind() == SpanKind.SERVER).findFirst().orElseThrow();
        assertThat(spans).anySatisfy(span -> {
            assertThat(span.getName()).isEqualTo("DynamoDb.GetItem");
            assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT);
            assertThat(span.getParentSpanId()).isEqualTo(invocation.getSpanId());
        });
    }

    @Test
    void disabledTracingOnlyRunsTheWork() {
        assertThat(Tracing.disabled().invocation(() -> 42)).isEqualTo(42);
    }

    @Test
    void spansReachTheXrayEndpointOverUdp() throws IOException {
        System.setProperty(TRACE_HEADER_PROPERTY, SAMPLED_HEADER);
        try (DatagramSocket xrayEndpoint = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            xrayEndpoint.setSoTimeout(5000);
            Tracing udpTracing = Tracing.exportingTo(new AwsXrayUdpSpanExporterBuilder()
                    .setEndpoint("127.0.0.1:" + xrayEndpoint.getLocalPort()).build(), "np-demand-counter");

            udpTracing.invocation(() -> "done");

            DatagramPacket packet = new DatagramPacket(new byte[65_536], 65_536);
            xrayEndpoint.receive(packet);
            String payload = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.ISO_8859_1);
            String header = "{\"format\": \"json\", \"version\": 1}\nT1S";
            assertThat(payload).startsWith(header);
            byte[] spans = Base64.getDecoder().decode(payload.substring(header.length()));
            assertThat(new String(spans, StandardCharsets.ISO_8859_1)).contains("np-demand-counter");
        }
    }

    @Test
    void idsAreUniqueAndTraceIdsCarryTheTime() {
        SnapSafeIdGenerator ids = new SnapSafeIdGenerator();

        String traceId = ids.generateTraceId();

        assertThat(Long.parseLong(traceId.substring(0, 8), 16))
                .isCloseTo(Instant.now().getEpochSecond(), within(5L));
        assertThat(ids.generateSpanId()).isNotEqualTo(ids.generateSpanId()).hasSize(16);
    }
}
