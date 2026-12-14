package com.severinu.dynamicpricing.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.severinu.dynamicpricing.security.ApiScopes;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.kinesis.KinesisClient;

/**
 * The whole application with tracing on: a request gets a server span, the DynamoDB call made
 * for it a client span in the same tree (under the Spring Security spans), and trace headers sent by the caller are ignored.
 * Requests go to a local HTTP server that answers every DynamoDB call with an empty item,
 * built like the application's client; a separate test checks that the real clients carry
 * the same interceptor.
 */
@SpringBootTest(properties = {
        "app.auth.issuer-uri=https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_test",
        "management.tracing.sampling.probability=1.0"
})
@AutoConfigureMockMvc
class RequestTracingTest {

    private static final String CALLER_TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    private static final HttpServer DYNAMO_DB = startFakeDynamoDb();

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private InMemorySpanExporter exporter;

    @Autowired
    private SdkTracerProvider tracerProvider;

    @Autowired
    @Qualifier("dynamoDbClient")
    private DynamoDbClient applicationDynamoDbClient;

    @Autowired
    @Qualifier("kinesisClient")
    private KinesisClient applicationKinesisClient;

    @Autowired
    private ExecutionInterceptor awsSdkTracingInterceptor;

    @AfterAll
    static void stopFakeDynamoDb() {
        DYNAMO_DB.stop(0);
    }

    @BeforeEach
    void forgetEarlierSpans() {
        exporter.reset();
    }

    @Test
    void dynamoDbCallIsTracedInsideTheRequest() {
        assertThat(mvc.get().uri("/products/p-001").with(productsReader())).hasStatus(404);

        List<SpanData> spans = finishedSpans();
        SpanData request = spans.stream().filter(span -> span.getKind() == SpanKind.SERVER).findFirst().orElseThrow();
        SpanData getItem = spans.stream().filter(span -> span.getName().equals("DynamoDb.GetItem")).findFirst().orElseThrow();

        assertThat(getItem.getKind()).isEqualTo(SpanKind.CLIENT);
        assertThat(getItem.getTraceId()).isEqualTo(request.getTraceId());
        assertThat(rootOf(getItem, spans)).isEqualTo(request);
        assertThat(request.getResource().getAttributes().asMap().values()).contains("realtime-dynamic-pricing-np-api");
    }

    @Test
    void awsClientsOfTheApplicationAreTraced() {
        assertThat(applicationDynamoDbClient.serviceClientConfiguration().overrideConfiguration().executionInterceptors())
                .contains(awsSdkTracingInterceptor);
        assertThat(applicationKinesisClient.serviceClientConfiguration().overrideConfiguration().executionInterceptors())
                .contains(awsSdkTracingInterceptor);
    }

    @Test
    void traceHeadersOfTheCallerAreIgnored() {
        var response = mvc.get().uri("/products/p-001").with(productsReader())
                .header("traceparent", "00-" + CALLER_TRACE_ID + "-b7ad6b7169203331-01")
                .header("b3", CALLER_TRACE_ID + "-b7ad6b7169203331-1")
                .header("baggage", "role=admin");

        assertThat(response).hasStatus(404);
        SpanData request = finishedSpans().stream().filter(span -> span.getKind() == SpanKind.SERVER).findFirst().orElseThrow();
        assertThat(request.getTraceId()).isNotEqualTo(CALLER_TRACE_ID);
        assertThat(request.getParentSpanContext().isValid()).isFalse();
    }

    @Test
    void tokensAndQueryStringsStayOutOfSpans() {
        var response = mvc.get().uri("/products?access_token=query-secret")
                .header("Authorization", "Bearer header-secret");

        assertThat(response).hasStatus(401);
        assertThat(finishedSpans()).isNotEmpty().allSatisfy(span ->
                assertThat(span.getAttributes().asMap().values().toString())
                        .doesNotContain("header-secret")
                        .doesNotContain("query-secret"));
    }

    private static RequestPostProcessor productsReader() {
        return jwt().authorities(new SimpleGrantedAuthority(ApiScopes.PRODUCTS_READ));
    }

    private static SpanData rootOf(SpanData span, List<SpanData> spans) {
        SpanData current = span;
        while (current.getParentSpanContext().isValid()) {
            String parentId = current.getParentSpanId();
            current = spans.stream().filter(candidate -> candidate.getSpanId().equals(parentId)).findFirst().orElseThrow();
        }
        return current;
    }

    private List<SpanData> finishedSpans() {
        tracerProvider.forceFlush().join(5, TimeUnit.SECONDS);
        return exporter.getFinishedSpanItems();
    }

    private static HttpServer startFakeDynamoDb() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/x-amz-json-1.0");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class InMemoryExport {

        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }

        @Bean
        @Primary
        DynamoDbClient fakeDynamoDbClient(ExecutionInterceptor awsSdkTracingInterceptor) {
            return DynamoDbClient.builder()
                    .region(Region.EU_WEST_2)
                    .endpointOverride(URI.create("http://127.0.0.1:" + DYNAMO_DB.getAddress().getPort()))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                    .overrideConfiguration(config -> config.addExecutionInterceptor(awsSdkTracingInterceptor))
                    .build();
        }
    }
}
