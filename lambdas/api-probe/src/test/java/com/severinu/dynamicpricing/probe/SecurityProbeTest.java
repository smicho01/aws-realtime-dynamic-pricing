package com.severinu.dynamicpricing.probe;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Clock;
import java.util.Map;

import static com.severinu.dynamicpricing.probe.AttemptResult.Outcome.BLOCKED;
import static com.severinu.dynamicpricing.probe.AttemptResult.Outcome.BREACH;
import static com.severinu.dynamicpricing.probe.AttemptResult.Outcome.NO_RESPONSE;
import static com.severinu.dynamicpricing.probe.AttemptResult.Outcome.UNEXPECTED;
import static org.assertj.core.api.Assertions.assertThat;

class SecurityProbeTest {

    private static final String ISSUER = "https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_example";

    @Test
    void anApiThatRefusesEverythingHasNoBreaches() throws IOException {
        try (FakeApi api = FakeApi.answering(401, "")) {
            SecurityReport report = probe(api.baseUrl(), "np").run();

            assertThat(report.attempts()).hasSize(16).allMatch(result -> result.outcome() == BLOCKED);
            assertThat(report.breaches()).isZero();
        }
    }

    @Test
    void anApiThatLetsEverythingThroughIsOneBreachPerAttempt() throws IOException {
        try (FakeApi api = FakeApi.answering(200, "[]")) {
            SecurityReport report = probe(api.baseUrl(), "np").run();

            assertThat(report.breaches()).isEqualTo(16);
        }
    }

    @Test
    void aRequestThatReachesValidationIsABreach() throws IOException {
        try (FakeApi api = FakeApi.answering(400, "")) {
            SecurityReport report = probe(api.baseUrl(), "np").run();

            assertThat(report.attempts()).allMatch(result -> result.outcome() == BREACH);
        }
    }

    @Test
    void closedPathsMayAnswerNotFound() throws IOException {
        try (FakeApi api = FakeApi.answering(404, "")) {
            SecurityReport report = probe(api.baseUrl(), "np").run();

            assertThat(report.attempts())
                    .filteredOn(result -> result.outcome() == BLOCKED)
                    .extracting(AttemptResult::name)
                    .containsExactly("change-product", "delete-product", "actuator-env", "actuator-heapdump");
        }
    }

    @Test
    void aForeignOriginAllowedByCorsIsABreachEvenWhenRefused() throws IOException {
        try (FakeApi api = FakeApi.answering(403, "", Map.of("Access-Control-Allow-Origin", "*"))) {
            SecurityReport report = probe(api.baseUrl(), "np").run();

            assertThat(report.attempts())
                    .filteredOn(result -> result.outcome() == BREACH)
                    .extracting(AttemptResult::name)
                    .contains("foreign-origin");
        }
    }

    @Test
    void serverErrorsAreUnexpectedButNotBreaches() throws IOException {
        try (FakeApi api = FakeApi.answering(500, "")) {
            SecurityReport report = probe(api.baseUrl(), "np").run();

            assertThat(report.attempts()).allMatch(result -> result.outcome() == UNEXPECTED);
            assertThat(report.breaches()).isZero();
        }
    }

    @Test
    void anUnreachableApiGivesNoResponseInsteadOfBreaches() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        SecurityReport report = probe(URI.create("http://127.0.0.1:" + closedPort), "np").run();

        assertThat(report.attempts()).allMatch(result -> result.outcome() == NO_RESPONSE);
        assertThat(report.breaches()).isZero();
    }

    @Test
    void sendsTheTokensWhereAnAttackerWould() throws IOException {
        try (FakeApi api = FakeApi.answering(401, "")) {
            probe(api.baseUrl(), "np").run();

            assertThat(api.received()).hasSize(16);
            assertThat(api.received()).filteredOn(request -> request.pathAndQuery().contains("access_token="))
                    .singleElement()
                    .satisfies(request -> assertThat(request.authorization()).isNull());
            assertThat(api.received()).filteredOn(request -> request.authorization() != null)
                    .extracting(FakeApi.Received::authorization)
                    .allMatch(header -> header.startsWith("Bearer ") || header.startsWith("Basic "));
            assertThat(api.received()).extracting(FakeApi.Received::method)
                    .contains("GET", "POST", "PUT", "DELETE", "OPTIONS");
        }
    }

    @Test
    void productionAlsoChecksThatTheApiDocumentIsOff() throws IOException {
        try (FakeApi api = FakeApi.answering(404, "")) {
            SecurityReport report = probe(api.baseUrl(), "pr").run();

            assertThat(report.attempts()).hasSize(17)
                    .filteredOn(result -> result.name().equals("api-docs-in-production"))
                    .singleElement()
                    .extracting(AttemptResult::outcome)
                    .isEqualTo(BLOCKED);
        }
    }

    private static SecurityProbe probe(URI baseUrl, String environment) {
        return new SecurityProbe(baseUrl, ISSUER, environment, Clock.systemUTC());
    }
}
