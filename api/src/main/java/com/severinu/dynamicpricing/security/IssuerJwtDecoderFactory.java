package com.severinu.dynamicpricing.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;

/**
 * Builds the decoder that verifies access tokens of the Cognito user pool.
 *
 * <p>Called on the first request that carries a token, not at startup, so the application
 * starts without AWS access and a missing parameter shows up as a failed request instead of a
 * failed boot. The public keys come from the pool's JWKS endpoint and are cached by Nimbus,
 * so a request does not cost a call to Cognito.
 */
final class IssuerJwtDecoderFactory {

    private static final Logger log = LoggerFactory.getLogger(IssuerJwtDecoderFactory.class);

    private IssuerJwtDecoderFactory() {
    }

    static JwtDecoder create(AuthProperties properties) {
        String issuerUri = properties.hasIssuerUri() ? properties.issuerUri() : readIssuerParameter(properties);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(issuerUri + "/.well-known/jwks.json").build();
        decoder.setJwtValidator(AccessTokenValidators.forIssuer(issuerUri));
        log.info("Accepting access tokens issued by {}", issuerUri);
        return decoder;
    }

    private static String readIssuerParameter(AuthProperties properties) {
        try (SsmClient ssm = SsmClient.builder().region(Region.of(properties.region())).build()) {
            return ssm.getParameter(request -> request.name(properties.issuerParameter())).parameter().value();
        }
    }
}
