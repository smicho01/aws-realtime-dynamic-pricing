package com.severinu.dynamicpricing.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The whole application with its real security setup. The issuer is set directly, so no
 * parameter is read from SSM; a malformed token is rejected before any key is fetched.
 */
@SpringBootTest(properties = "app.auth.issuer-uri=https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_test")
@AutoConfigureMockMvc
class PublicEndpointsTest {

    @Autowired
    private MockMvcTester mvc;

    @Test
    void healthIsPublic() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void openApiDocumentIsPublicInNp() {
        assertThat(mvc.get().uri("/v3/api-docs")).hasStatusOk();
    }

    @Test
    void otherActuatorEndpointsStayClosed() {
        assertThat(mvc.get().uri("/actuator/env")).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void malformedTokenIsRejected() {
        var response = mvc.get().uri("/products").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt");

        assertThat(response).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(response).headers().containsHeader(HttpHeaders.WWW_AUTHENTICATE);
    }
}
