package com.severinu.dynamicpricing.security;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Where the API finds the issuer of the access tokens it accepts, bound from {@code app.auth}.
 *
 * <p>The issuer is the Cognito user pool of the environment. Its id changes whenever the stack
 * is recreated, so by default it is read from SSM Parameter Store, where the stack writes it.
 * COGNITO_ISSUER_URI sets it directly, for local runs.
 *
 * @param issuerUri       issuer URL, for example {@code https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_abc};
 *                        empty to read it from {@code issuerParameter}
 * @param issuerParameter SSM parameter holding the issuer URL
 * @param region          AWS region of the parameter
 */
@Validated
@ConfigurationProperties(prefix = "app.auth")
public record AuthProperties(String issuerUri, @NotBlank String issuerParameter, @NotBlank String region) {

    public boolean hasIssuerUri() {
        return issuerUri != null && !issuerUri.isBlank();
    }
}
