package com.severinu.dynamicpricing.probe;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class ForgedTokensTest {

    private static final String ISSUER = "https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_example";
    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    private final ForgedTokens tokens = new ForgedTokens(ISSUER, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void selfSignedTokenCarriesTheClaimsOfARealAccessToken() {
        String[] parts = tokens.selfSigned().split("\\.");

        assertThat(parts).hasSize(3);
        assertThat(part(parts[0]).get("alg").asString()).isEqualTo("RS256");
        JsonNode claims = part(parts[1]);
        assertThat(claims.get("iss").asString()).isEqualTo(ISSUER);
        assertThat(claims.get("token_use").asString()).isEqualTo("access");
        assertThat(claims.get("scope").asString()).contains("dynamic-pricing-api/events.write");
        assertThat(claims.get("exp").asLong()).isGreaterThan(NOW.getEpochSecond());
        assertThat(parts[2]).isNotEmpty();
    }

    @Test
    void algNoneTokenHasNoSignature() {
        String token = tokens.algNone();

        assertThat(token).endsWith(".");
        assertThat(part(token.split("\\.")[0]).get("alg").asString()).isEqualTo("none");
    }

    @Test
    void hmacTokenUsesHs256() {
        assertThat(part(tokens.hmac().split("\\.")[0]).get("alg").asString()).isEqualTo("HS256");
    }

    @Test
    void expiredTokenExpiredAnHourAgo() {
        JsonNode claims = part(tokens.expired().split("\\.")[1]);

        assertThat(claims.get("exp").asLong()).isEqualTo(NOW.getEpochSecond() - 3600);
    }

    @Test
    void foreignIssuerTokenNamesAnotherIssuer() {
        JsonNode claims = part(tokens.foreignIssuer().split("\\.")[1]);

        assertThat(claims.get("iss").asString()).isNotEqualTo(ISSUER);
    }

    private static JsonNode part(String encoded) {
        return JsonMapper.builder().build().readTree(Base64.getUrlDecoder().decode(encoded));
    }
}
