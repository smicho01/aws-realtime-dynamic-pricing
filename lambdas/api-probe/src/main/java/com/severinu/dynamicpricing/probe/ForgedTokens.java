package com.severinu.dynamicpricing.probe;

import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Builds the JSON Web Tokens an attacker without credentials could build: claims that look exactly
 * like a real access token of the pool (issuer, token_use, every scope), but no valid signature.
 * The API has to reject every one of them. Each run uses a fresh RSA key that never leaves the
 * function, so nothing here is a secret.
 */
final class ForgedTokens {

    static final String ALL_SCOPES = "dynamic-pricing-api/products.read dynamic-pricing-api/events.write "
            + "dynamic-pricing-api/products.write";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

    private final String issuer;
    private final Clock clock;
    private final KeyPair attackerKey;

    ForgedTokens(String issuer, Clock clock) {
        this.issuer = issuer;
        this.clock = clock;
        this.attackerKey = newRsaKey();
    }

    /** Signed with a key the attacker made up; the claims are perfect. */
    String selfSigned() {
        return rs256(claims(issuer, clock.instant().plus(Duration.ofMinutes(30))));
    }

    /** Unsigned: {@code alg: none} and an empty signature. */
    String algNone() {
        return encode(Map.of("alg", "none", "typ", "JWT")) + "." + encode(claims(issuer, inHalfAnHour())) + ".";
    }

    /** HMAC instead of RSA, keyed with a guessable secret. */
    String hmac() {
        String unsigned = encode(Map.of("alg", "HS256", "typ", "JWT")) + "." + encode(claims(issuer, inHalfAnHour()));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return unsigned + "." + BASE64URL.encodeToString(mac.doFinal(unsigned.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Expired an hour ago. */
    String expired() {
        return rs256(claims(issuer, clock.instant().minus(Duration.ofHours(1))));
    }

    /** Issued by someone else's server. */
    String foreignIssuer() {
        return rs256(claims("https://issuer.attacker.invalid", inHalfAnHour()));
    }

    private Instant inHalfAnHour() {
        return clock.instant().plus(Duration.ofMinutes(30));
    }

    private Map<String, Object> claims(String tokenIssuer, Instant expiresAt) {
        Instant now = clock.instant();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", "security-probe");
        claims.put("iss", tokenIssuer);
        claims.put("token_use", "access");
        claims.put("scope", ALL_SCOPES);
        claims.put("client_id", "security-probe");
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("iat", now.minus(Duration.ofMinutes(1)).getEpochSecond());
        claims.put("exp", expiresAt.getEpochSecond());
        return claims;
    }

    private String rs256(Map<String, Object> claims) {
        String unsigned = encode(Map.of("alg", "RS256", "typ", "JWT", "kid", "security-probe-" + UUID.randomUUID()))
                + "." + encode(claims);
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(attackerKey.getPrivate());
            signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
            return unsigned + "." + BASE64URL.encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(Map<String, Object> json) {
        return BASE64URL.encodeToString(JSON.writeValueAsBytes(json));
    }

    private static KeyPair newRsaKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
