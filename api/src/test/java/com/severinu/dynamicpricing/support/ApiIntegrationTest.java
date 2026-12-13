package com.severinu.dynamicpricing.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.kinesis.KinesisClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Base of the API integration tests: the whole application on a random port, talking to
 * DynamoDB and Kinesis in LocalStack and checking tokens against {@link TestTokenIssuer}.
 * Requests go over real HTTP, through the full filter chain, as a client would send them.
 *
 * <p>Every subclass shares one Spring context, one container and one key pair.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ApiIntegrationTest.LocalAwsClients.class)
public abstract class ApiIntegrationTest {

    protected static final TestTokenIssuer TOKENS = TestTokenIssuer.instance();

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void localSettings(DynamicPropertyRegistry registry) {
        registry.add("app.auth.issuer-uri", TOKENS::issuerUri);
        registry.add("app.dynamodb.products-table", () -> LocalAws.PRODUCTS_TABLE);
        registry.add("app.dynamodb.demand-table", () -> LocalAws.DEMAND_TABLE);
        registry.add("app.dynamodb.price-history-table", () -> LocalAws.PRICE_HISTORY_TABLE);
        registry.add("app.kinesis.stream-name", () -> LocalAws.EVENTS_STREAM);
    }

    protected HttpResponse<String> get(String path, String token) {
        return send(request(path, token).GET());
    }

    protected HttpResponse<String> post(String path, String token, String jsonBody) {
        return send(request(path, token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody)));
    }

    protected HttpResponse<String> delete(String path, String token) {
        return send(request(path, token).DELETE());
    }

    private HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalAwsClients {

        @Bean
        @Primary
        DynamoDbClient localDynamoDbClient() {
            return LocalAws.createDynamoDbClient();
        }

        @Bean
        @Primary
        KinesisClient localKinesisClient() {
            return LocalAws.createKinesisClient();
        }
    }
}
