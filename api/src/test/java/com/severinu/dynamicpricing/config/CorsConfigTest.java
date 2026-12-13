package com.severinu.dynamicpricing.config;

import com.severinu.dynamicpricing.event.EventController;
import com.severinu.dynamicpricing.event.ShopperEventPublisher;
import com.severinu.dynamicpricing.product.ProductController;
import com.severinu.dynamicpricing.product.ProductRepository;
import com.severinu.dynamicpricing.security.ApiScopes;
import com.severinu.dynamicpricing.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/**
 * Browser preflight requests as a browser sends them, against the np settings
 * (environments/np.yml allows the local demo UI).
 */
@WebMvcTest({ProductController.class, EventController.class})
@Import(SecurityConfig.class)
@WithMockUser(authorities = {ApiScopes.PRODUCTS_READ, ApiScopes.EVENTS_WRITE})
class CorsConfigTest {

    private static final String DEMO_UI = "http://localhost:5173";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductRepository productRepository;

    @MockitoBean
    private ShopperEventPublisher publisher;

    @MockitoBean
    private Clock clock;

    @Test
    void letsTheDemoUiReadProducts() {
        var response = mvc.options().uri("/products/p-005")
                .header(HttpHeaders.ORIGIN, DEMO_UI)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");

        assertThat(response).hasStatusOk();
        assertThat(response).headers().hasValue(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, DEMO_UI);
        assertThat(response).headers().hasValue(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600");
    }

    @Test
    void letsTheDemoUiSendEventsAsJson() {
        var response = mvc.options().uri("/events")
                .header(HttpHeaders.ORIGIN, DEMO_UI)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type");

        assertThat(response).hasStatusOk();
        assertThat(response).headers().hasValue(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, DEMO_UI);
    }

    @Test
    void rejectsOtherOrigins() {
        var response = mvc.options().uri("/products")
                .header(HttpHeaders.ORIGIN, "https://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void rejectsMethodsTheShopDoesNotNeed() {
        var response = mvc.options().uri("/products/p-005")
                .header(HttpHeaders.ORIGIN, DEMO_UI)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "DELETE");

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void addsTheOriginHeaderToTheRealRequest() {
        given(productRepository.findAll()).willReturn(List.of());

        var response = mvc.get().uri("/products").header(HttpHeaders.ORIGIN, DEMO_UI);

        assertThat(response).hasStatusOk();
        assertThat(response).headers().hasValue(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, DEMO_UI);
    }
}
