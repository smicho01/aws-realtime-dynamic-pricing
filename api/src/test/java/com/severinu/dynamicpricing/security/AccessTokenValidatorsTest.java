package com.severinu.dynamicpricing.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real signed tokens, shaped like Cognito's, through the same decoder setup the API uses,
 * with a local key pair instead of the pool's JWKS endpoint.
 */
class AccessTokenValidatorsTest {

    private static final String ISSUER = "https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_test";

    private final KeyPair poolKeys = rsaKeyPair();
    private final NimbusJwtDecoder decoder = decoderTrusting(poolKeys);

    @Test
    void acceptsAccessTokenOfThePool() {
        Jwt jwt = decoder.decode(sign(poolKeys, claims(ISSUER, "access", Instant.now().plus(1, ChronoUnit.HOURS))));

        assertThat(jwt.getClaimAsString("scope")).isEqualTo("dynamic-pricing-api/products.read");
        assertThat(jwt.getClaimAsString("client_id")).isEqualTo("traffic-generator-client");
    }

    @Test
    void rejectsIdToken() {
        String token = sign(poolKeys, claims(ISSUER, "id", Instant.now().plus(1, ChronoUnit.HOURS)));

        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("Not an access token");
    }

    @Test
    void rejectsTokenWithoutTokenUse() {
        String token = sign(poolKeys, claims(ISSUER, null, Instant.now().plus(1, ChronoUnit.HOURS)));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtValidationException.class);
    }

    @Test
    void rejectsTokenOfAnotherPool() {
        String token = sign(poolKeys, claims("https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_other",
                "access", Instant.now().plus(1, ChronoUnit.HOURS)));

        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("iss");
    }

    @Test
    void rejectsExpiredToken() {
        String token = sign(poolKeys, claims(ISSUER, "access", Instant.now().minus(5, ChronoUnit.MINUTES)));

        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void rejectsTokenSignedWithAnotherKey() {
        String token = sign(rsaKeyPair(), claims(ISSUER, "access", Instant.now().plus(1, ChronoUnit.HOURS)));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(BadJwtException.class);
    }

    private static NimbusJwtDecoder decoderTrusting(KeyPair keys) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keys.getPublic()).build();
        decoder.setJwtValidator(AccessTokenValidators.forIssuer(ISSUER));
        return decoder;
    }

    private static JWTClaimsSet claims(String issuer, String tokenUse, Instant expiresAt) {
        return new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("traffic-generator-client")
                .claim("client_id", "traffic-generator-client")
                .claim("token_use", tokenUse)
                .claim("scope", "dynamic-pricing-api/products.read")
                .issueTime(Date.from(expiresAt.minus(1, ChronoUnit.HOURS)))
                .expirationTime(Date.from(expiresAt))
                .build();
    }

    private static String sign(KeyPair keys, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
            jwt.sign(new RSASSASigner(keys.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair rsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
