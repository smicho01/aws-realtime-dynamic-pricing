package com.severinu.dynamicpricing.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The application as it starts in pr: the settings that only exist there must stay switched on.
 * No AWS call is made, so this test needs no container.
 */
@SpringBootTest(properties = {
        "APP_ENVIRONMENT=pr",
        "app.auth.issuer-uri=https://cognito-idp.eu-west-2.amazonaws.com/eu-west-2_test"})
@AutoConfigureMockMvc
class ProductionSettingsIT {

    @Autowired
    private MockMvcTester mvc;

    @Value("${app.environment}")
    private String environment;

    @Test
    void runsWithThePrSettings() {
        assertThat(environment).isEqualTo("pr");
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void openApiDocumentAndSwaggerUiAreOff() {
        assertThat(mvc.get().uri("/v3/api-docs")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/v3/api-docs.yaml")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/swagger-ui.html")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/swagger-ui/index.html")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void demoUiOriginIsNotAllowed() {
        var response = mvc.options().uri("/events")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST");

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(response).doesNotContainHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }
}
