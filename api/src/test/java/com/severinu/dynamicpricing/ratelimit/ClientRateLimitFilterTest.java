package com.severinu.dynamicpricing.ratelimit;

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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * The limit in the real security chain: keyed by the token's client_id, 429 with Retry-After and
 * a problem body, health never limited. The clock stands still, so nothing refills.
 */
@WebMvcTest(ProductController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = {"app.rate-limit.requests-per-minute=60", "app.rate-limit.burst=2"})
class ClientRateLimitFilterTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductRepository productRepository;

    @MockitoBean
    private Clock clock;

    @Test
    void answers429WithRetryAfterAboveTheLimit() {
        given(productRepository.findAll()).willReturn(List.of());

        assertThat(mvc.get().uri("/products").with(client("shop-a"))).hasStatusOk();
        assertThat(mvc.get().uri("/products").with(client("shop-a"))).hasStatusOk();
        var refused = mvc.get().uri("/products").with(client("shop-a")).exchange();

        assertThat(refused).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(refused).hasContentType("application/problem+json");
        assertThat(refused).bodyJson().extractingPath("$.status").isEqualTo(429);
        assertThat(mvc.get().uri("/products").with(client("shop-b")))
                .as("another client has its own bucket").hasStatusOk();
    }

    @Test
    void requestsWithoutTokenAreNotCountedHere() {
        for (int request = 0; request < 5; request++) {
            assertThat(mvc.get().uri("/products")).hasStatus(HttpStatus.UNAUTHORIZED);
        }
    }

    private static RequestPostProcessor client(String clientId) {
        return jwt().jwt(token -> token.claim("client_id", clientId))
                .authorities(new SimpleGrantedAuthority(ApiScopes.PRODUCTS_READ));
    }
}
