package com.severinu.dynamicpricing.security;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;

/**
 * Checks on a Cognito access token beyond its signature: not expired, issued by the pool of
 * this environment, and an access token. Cognito signs ID tokens with the same keys, and an ID
 * token must never open the API.
 */
public final class AccessTokenValidators {

    static final String TOKEN_USE_CLAIM = "token_use";

    private AccessTokenValidators() {
    }

    public static OAuth2TokenValidator<Jwt> forIssuer(String issuerUri) {
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuerUri),
                AccessTokenValidators::isAccessToken);
    }

    private static OAuth2TokenValidatorResult isAccessToken(Jwt jwt) {
        if ("access".equals(jwt.getClaimAsString(TOKEN_USE_CLAIM))) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, "Not an access token", null));
    }
}
