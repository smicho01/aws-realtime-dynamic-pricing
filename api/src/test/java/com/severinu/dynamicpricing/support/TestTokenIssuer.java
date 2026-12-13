package com.severinu.dynamicpricing.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * Stands in for the Cognito user pool: an RSA key pair generated per test run and its public
 * half served as JWKS at {@code <issuer>/.well-known/jwks.json}, the URL the API derives from the
 * issuer. The API under test fetches and checks keys exactly as it does against Cognito.
 *
 * <p>Tokens look like Cognito client credentials access tokens: {@code token_use=access},
 * {@code client_id}, and scopes as one space-separated {@code scope} claim.
 */
public final class TestTokenIssuer {

    public static final String KEY_ID = "it-signing-key";
    public static final String CLIENT_ID = "it-client";
    public static final String PRODUCTS_READ = "dynamic-pricing-api/products.read";
    public static final String EVENTS_WRITE = "dynamic-pricing-api/events.write";
    public static final String PRODUCTS_WRITE = "dynamic-pricing-api/products.write";

    private static final TestTokenIssuer INSTANCE = new TestTokenIssuer();

    private final RSAKey signingKey;
    private final String issuerUri;

    private TestTokenIssuer() {
        signingKey = generateRsaKey(KEY_ID);
        issuerUri = serveJwks(new JWKSet(signingKey.toPublicJWK()).toString());
    }

    public static TestTokenIssuer instance() {
        return INSTANCE;
    }

    public String issuerUri() {
        return issuerUri;
    }

    public RSAKey signingKey() {
        return signingKey;
    }

    public String accessToken(String... scopes) {
        return sign(accessTokenClaims(scopes).build());
    }

    /** Claims of a valid access token, valid for one hour, for tests to change one at a time. */
    public JWTClaimsSet.Builder accessTokenClaims(String... scopes) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(issuerUri)
                .subject(CLIENT_ID)
                .claim("client_id", CLIENT_ID)
                .claim("token_use", "access")
                .claim("scope", String.join(" ", scopes))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(Duration.ofHours(1))))
                .jwtID(UUID.randomUUID().toString());
    }

    public String sign(JWTClaimsSet claims) {
        return signWith(signingKey, claims);
    }

    public static String signWith(RSAKey key, JWTClaimsSet claims) {
        try {
            JWSSigner signer = new RSASSASigner(key);
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public static RSAKey generateRsaKey(String keyId) {
        try {
            return new RSAKeyGenerator(2048).keyID(keyId).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String serveJwks(String jwksJson) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            byte[] body = jwksJson.getBytes(StandardCharsets.UTF_8);
            server.createContext("/.well-known/jwks.json", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            });
            server.start();
            return "http://localhost:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the JWKS server", e);
        }
    }
}
