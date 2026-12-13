package com.severinu.dynamicpricing.security;

import com.severinu.dynamicpricing.event.EventController;
import com.severinu.dynamicpricing.event.ShopperEventPublisher;
import com.severinu.dynamicpricing.product.ProductController;
import com.severinu.dynamicpricing.product.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * Which token opens which endpoint. The token itself is already decoded here (jwt() post
 * processor); signature, issuer and token type are covered by {@link AccessTokenValidatorsTest}.
 */
@WebMvcTest({ProductController.class, EventController.class})
@Import(SecurityConfig.class)
class SecurityConfigTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductRepository productRepository;

    @MockitoBean
    private ShopperEventPublisher publisher;

    @MockitoBean
    private Clock clock;

    @Test
    void rejectsRequestWithoutToken() {
        var response = mvc.get().uri("/products").exchange();

        assertThat(response).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(response.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
        assertThat(response).hasContentType("application/problem+json");
        assertThat(response).bodyJson().extractingPath("$.status").isEqualTo(401);
    }

    @Test
    void readScopeOpensProducts() {
        given(productRepository.findAll()).willReturn(List.of());

        var response = mvc.get().uri("/products").with(jwt().authorities(scope(ApiScopes.PRODUCTS_READ)));

        assertThat(response).hasStatusOk();
    }

    @Test
    void readScopeDoesNotOpenEvents() {
        var response = mvc.post().uri("/events").contentType(MediaType.APPLICATION_JSON).content("[]")
                .with(jwt().authorities(scope(ApiScopes.PRODUCTS_READ)));

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(response).headers().containsHeader(HttpHeaders.WWW_AUTHENTICATE);
        assertThat(response).bodyJson().extractingPath("$.status").isEqualTo(403);
    }

    @Test
    void writeScopeOpensEvents() {
        var response = mvc.post().uri("/events").contentType(MediaType.APPLICATION_JSON).content("[]")
                .with(jwt().authorities(scope(ApiScopes.EVENTS_WRITE)));

        assertThat(response).as("past the token check, the empty batch fails validation")
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void writeScopeDoesNotOpenProducts() {
        var response = mvc.get().uri("/products/p-001").with(jwt().authorities(scope(ApiScopes.EVENTS_WRITE)));

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void tokenWithoutScopesOpensNothing() {
        var response = mvc.get().uri("/products").with(jwt().authorities(List.of()));

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void endpointsNotListedAreDenied() {
        var response = mvc.delete().uri("/products/p-001")
                .with(jwt().authorities(scope(ApiScopes.PRODUCTS_READ), scope(ApiScopes.PRODUCTS_WRITE)));

        assertThat(response).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void preflightNeedsNoToken() {
        var response = mvc.options().uri("/events")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type");

        assertThat(response).hasStatusOk();
    }

    private static SimpleGrantedAuthority scope(String authority) {
        return new SimpleGrantedAuthority(authority);
    }
}
