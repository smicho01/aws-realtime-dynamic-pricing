package com.severinu.dynamicpricing.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.severinu.dynamicpricing.support.ApiIntegrationTest;
import com.severinu.dynamicpricing.support.LocalAws;
import com.severinu.dynamicpricing.support.TestTokenIssuer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import static com.severinu.dynamicpricing.support.TestTokenIssuer.EVENTS_WRITE;
import static com.severinu.dynamicpricing.support.TestTokenIssuer.PRODUCTS_READ;
import static com.severinu.dynamicpricing.support.TestTokenIssuer.PRODUCTS_WRITE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Security regression tests: the ways an attacker tries to get past a JWT check, run against the
 * whole application with real signed tokens and a real key endpoint. Every rejected request must
 * fail before it reaches a controller, so none of them writes an event or reads a product.
 *
 * <p>The first test is the control: the same request with a valid token works, so each
 * rejection below is caused by the one thing the test changes.
 */
class AccessTokenAttacksIT extends ApiIntegrationTest {

    private static final String PRODUCTS = "/products";
    private static final String EVENTS = "/events";
    private static final String FIXED_401_DETAIL = "A valid bearer access token is required. See docs/integration.md.";

    @BeforeAll
    static void seedOneProduct() {
        LocalAws.dynamoDb().putItem(request -> request.tableName(LocalAws.PRODUCTS_TABLE).item(Map.of(
                "productId", AttributeValue.fromS("p-001"),
                "name", AttributeValue.fromS("Wireless Headphones"),
                "category", AttributeValue.fromS("electronics"),
                "basePrice", AttributeValue.fromN("199.99"),
                "currentPrice", AttributeValue.fromN("199.99"),
                "stock", AttributeValue.fromN("40"),
                "priceUpdatedAt", AttributeValue.fromS("2026-12-01T00:00:00Z"))));
    }

    @Test
    void validAccessTokenOpensTheCatalogue() {
        assertThat(get(PRODUCTS, TOKENS.accessToken(PRODUCTS_READ)).statusCode()).isEqualTo(200);
    }

    @Test
    void requestWithoutTokenIsUnauthorized() {
        assertUnauthorized(get(PRODUCTS, null));
    }

    @Test
    void expiredTokenIsRejected() {
        Instant issued = Instant.now().minus(Duration.ofHours(2));
        String token = TOKENS.sign(TOKENS.accessTokenClaims(PRODUCTS_READ)
                .issueTime(Date.from(issued))
                .expirationTime(Date.from(issued.plus(Duration.ofHours(1))))
                .build());

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() {
        String token = TOKENS.sign(TOKENS.accessTokenClaims(PRODUCTS_READ)
                .issuer("https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_SomeoneElse")
                .build());

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void idTokenIsNotAnAccessToken() {
        String token = TOKENS.sign(TOKENS.accessTokenClaims(PRODUCTS_READ).claim("token_use", "id").build());

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void tokenWithoutTokenUseIsRejected() {
        String token = TOKENS.sign(TOKENS.accessTokenClaims(PRODUCTS_READ).claim("token_use", null).build());

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void tokenSignedByAnotherKeyWithTheSameKeyIdIsRejected() {
        RSAKey attackerKey = TestTokenIssuer.generateRsaKey(TestTokenIssuer.KEY_ID);
        String token = TestTokenIssuer.signWith(attackerKey, TOKENS.accessTokenClaims(PRODUCTS_READ).build());

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void tokenSignedByAnUnknownKeyIsRejected() {
        RSAKey attackerKey = TestTokenIssuer.generateRsaKey("attacker-key");
        String token = TestTokenIssuer.signWith(attackerKey, TOKENS.accessTokenClaims(PRODUCTS_READ).build());

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void unsignedTokenWithAlgNoneIsRejected() {
        String token = new PlainJWT(TOKENS.accessTokenClaims(PRODUCTS_READ).build()).serialize();

        assertUnauthorized(get(PRODUCTS, token));
    }

    @Test
    void hmacTokenKeyedWithThePublicKeyIsRejected() throws JOSEException {
        byte[] publicKeyBytes = TOKENS.signingKey().toRSAPublicKey().getEncoded();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(TestTokenIssuer.KEY_ID).build(),
                TOKENS.accessTokenClaims(PRODUCTS_READ).build());
        jwt.sign(new MACSigner(publicKeyBytes));

        assertUnauthorized(get(PRODUCTS, jwt.serialize()));
    }

    @Test
    void scopeAddedToASignedTokenBreaksTheSignature() {
        JWTClaimsSet original = TOKENS.accessTokenClaims(PRODUCTS_READ).build();
        String[] parts = TOKENS.sign(original).split("\\.");
        JWTClaimsSet escalated = new JWTClaimsSet.Builder(original).claim("scope", PRODUCTS_READ + " " + EVENTS_WRITE).build();
        String tampered = parts[0] + "." + base64Url(escalated.toString()) + "." + parts[2];

        assertUnauthorized(post(EVENTS, tampered, oneViewEvent()));
    }

    @Test
    void tokenInTheQueryStringIsNotAccepted() {
        String token = URLEncoder.encode(TOKENS.accessToken(PRODUCTS_READ), StandardCharsets.UTF_8);

        assertUnauthorized(get(PRODUCTS + "?access_token=" + token, null));
    }

    @Test
    void readScopeCannotWriteEvents() {
        assertForbidden(post(EVENTS, TOKENS.accessToken(PRODUCTS_READ), oneViewEvent()));
    }

    @Test
    void writeScopeCannotReadProducts() {
        assertForbidden(get(PRODUCTS, TOKENS.accessToken(EVENTS_WRITE)));
    }

    @Test
    void tokenWithoutScopesOpensNothing() {
        assertForbidden(get(PRODUCTS, TOKENS.accessToken()));
    }

    @Test
    void endpointsNotListedStayClosedForEveryScope() {
        String allScopes = TOKENS.accessToken(PRODUCTS_READ, EVENTS_WRITE, PRODUCTS_WRITE);

        assertForbidden(delete(PRODUCTS + "/p-001", allScopes));
        assertForbidden(get("/actuator/env", allScopes));
    }

    private static void assertUnauthorized(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
                header -> assertThat(header).startsWith("Bearer"));
        assertThat(response.body()).contains(FIXED_401_DETAIL).doesNotContain("eyJ");
    }

    private static void assertForbidden(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("\"status\":403");
    }

    private static String oneViewEvent() {
        return """
                [{"eventId":"%s","type":"view","productId":"p-001","sessionId":"s-it","occurredAt":"%s"}]"""
                .formatted(UUID.randomUUID(), Instant.now());
    }

    private static String base64Url(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
