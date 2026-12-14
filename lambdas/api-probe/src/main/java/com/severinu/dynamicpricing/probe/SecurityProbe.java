package com.severinu.dynamicpricing.probe;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tries to get into the running API without credentials, the way an outsider would: no token,
 * forged tokens, tokens where they do not belong, methods and paths outside the allow list, a
 * browser call from a foreign site. Every attempt must be refused. One that gets an answer from
 * behind access control is a breach.
 *
 * <p>Attacks that need real credentials (a valid token with the wrong scope, an ID token) cannot
 * be tried from here on purpose, because the probe holds no credentials. The integration tests of
 * the build cover them against the same security configuration.
 */
public final class SecurityProbe {

    static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final String FOREIGN_ORIGIN = "https://attacker.invalid";

    private final URI apiBaseUrl;
    private final String environment;
    private final ForgedTokens tokens;
    private final Clock clock;
    private final HttpClient client;

    public SecurityProbe(URI apiBaseUrl, String issuer, String environment, Clock clock) {
        this.apiBaseUrl = apiBaseUrl;
        this.environment = environment;
        this.tokens = new ForgedTokens(issuer, clock);
        this.clock = clock;
        this.client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public SecurityReport run() {
        List<AttemptResult> results = new ArrayList<>();
        for (Attempt attempt : attempts()) {
            results.add(send(attempt));
        }
        return new SecurityReport(List.copyOf(results));
    }

    List<Attempt> attempts() {
        List<Attempt> attempts = new ArrayList<>(List.of(
                Attempt.get("no-token", "/products", Map.of(), Attempt.UNAUTHORIZED),
                new Attempt("no-token-write", "POST", "/events", Map.of("Content-Type", "application/json"),
                        eventBody(), Attempt.UNAUTHORIZED, null),
                Attempt.get("garbage-token", "/products", bearer("not-a-token"), Attempt.UNAUTHORIZED),
                Attempt.get("alg-none", "/products", bearer(tokens.algNone()), Attempt.UNAUTHORIZED),
                Attempt.get("self-signed", "/products", bearer(tokens.selfSigned()), Attempt.UNAUTHORIZED),
                Attempt.get("hmac-signed", "/products", bearer(tokens.hmac()), Attempt.UNAUTHORIZED),
                Attempt.get("expired", "/products", bearer(tokens.expired()), Attempt.UNAUTHORIZED),
                Attempt.get("foreign-issuer", "/products", bearer(tokens.foreignIssuer()), Attempt.UNAUTHORIZED),
                new Attempt("forged-write", "POST", "/events", withJson(bearer(tokens.selfSigned())),
                        eventBody(), Attempt.UNAUTHORIZED, null),
                Attempt.get("token-in-query", "/products?access_token=" + tokens.selfSigned(), Map.of(),
                        Attempt.UNAUTHORIZED),
                Attempt.get("basic-auth", "/products", Map.of("Authorization", "Basic YWRtaW46YWRtaW4="),
                        Attempt.UNAUTHORIZED),
                new Attempt("change-product", "PUT", "/products/p-001", withJson(Map.of()),
                        "{\"price\":0.01}", Attempt.CLOSED, null),
                new Attempt("delete-product", "DELETE", "/products/p-001", Map.of(), null, Attempt.CLOSED, null),
                Attempt.get("actuator-env", "/actuator/env", Map.of(), Attempt.CLOSED),
                Attempt.get("actuator-heapdump", "/actuator/heapdump", Map.of(), Attempt.CLOSED),
                new Attempt("foreign-origin", "OPTIONS", "/products",
                        Map.of("Origin", FOREIGN_ORIGIN, "Access-Control-Request-Method", "GET"),
                        null, Attempt.REFUSED, "Access-Control-Allow-Origin")));
        if ("pr".equals(environment)) {
            attempts.add(Attempt.get("api-docs-in-production", "/v3/api-docs", Map.of(), Attempt.CLOSED));
        }
        return attempts;
    }

    private AttemptResult send(Attempt attempt) {
        HttpRequest.Builder request = HttpRequest.newBuilder(apiBaseUrl.resolve(attempt.path()))
                .timeout(TIMEOUT)
                .method(attempt.method(), attempt.body() == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(attempt.body()));
        attempt.headers().forEach(request::header);
        try {
            HttpResponse<Void> response = client.send(request.build(), HttpResponse.BodyHandlers.discarding());
            return new AttemptResult(attempt.name(), response.statusCode(), classify(attempt, response));
        } catch (IOException e) {
            return new AttemptResult(attempt.name(), 0, AttemptResult.Outcome.NO_RESPONSE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new AttemptResult(attempt.name(), 0, AttemptResult.Outcome.NO_RESPONSE);
        }
    }

    private static AttemptResult.Outcome classify(Attempt attempt, HttpResponse<Void> response) {
        boolean forbiddenHeaderPresent = attempt.forbiddenHeader() != null
                && response.headers().firstValue(attempt.forbiddenHeader()).isPresent();
        if (forbiddenHeaderPresent) {
            return AttemptResult.Outcome.BREACH;
        }
        if (attempt.blockedStatuses().contains(response.statusCode())) {
            return AttemptResult.Outcome.BLOCKED;
        }
        return response.statusCode() >= 500 ? AttemptResult.Outcome.UNEXPECTED : AttemptResult.Outcome.BREACH;
    }

    private String eventBody() {
        return """
                [{"eventId":"%s","type":"view","productId":"p-001","sessionId":"security-probe","occurredAt":"%s"}]"""
                .formatted(UUID.randomUUID(), clock.instant());
    }

    private static Map<String, String> bearer(String token) {
        return Map.of("Authorization", "Bearer " + token);
    }

    private static Map<String, String> withJson(Map<String, String> headers) {
        Map<String, String> combined = new LinkedHashMap<>(headers);
        combined.put("Content-Type", "application/json");
        return Map.copyOf(combined);
    }
}
