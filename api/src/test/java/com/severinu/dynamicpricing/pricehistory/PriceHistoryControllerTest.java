package com.severinu.dynamicpricing.pricehistory;

import com.severinu.dynamicpricing.product.Product;
import com.severinu.dynamicpricing.product.ProductRepository;
import com.severinu.dynamicpricing.security.ApiScopes;
import com.severinu.dynamicpricing.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@WebMvcTest(PriceHistoryController.class)
@Import({PriceHistoryControllerTest.FixedClockConfig.class, SecurityConfig.class})
@WithMockUser(authorities = ApiScopes.PRODUCTS_READ)
class PriceHistoryControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-12T12:00:00Z");

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private PriceHistoryRepository priceHistoryRepository;

    @MockitoBean
    private ProductRepository productRepository;

    @Test
    void returnsTheChangesWithBaseAndCurrentPrice() {
        given(productRepository.findById("p-009")).willReturn(Optional.of(product("p-009")));
        given(priceHistoryRepository.changesSince("p-009", Instant.parse("2026-12-12T10:00:00Z"))).willReturn(List.of(
                new PriceChange(Instant.parse("2026-12-12T11:47:27.298Z"), new BigDecimal("276.21"),
                        new BigDecimal("303.83"), new BigDecimal("362.70"), 300, "PRICE_RAISED", "Demand up.")));

        var response = mvc.get().uri("/products/p-009/price-history?hours=2");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.productId").isEqualTo("p-009");
        assertThat(response).bodyJson().extractingPath("$.basePrice").isEqualTo(279.00);
        assertThat(response).bodyJson().extractingPath("$.currentPrice").isEqualTo(303.83);
        assertThat(response).bodyJson().extractingPath("$.from").isEqualTo("2026-12-12T10:00:00Z");
        assertThat(response).bodyJson().extractingPath("$.changes[0].changedAt").isEqualTo("2026-12-12T11:47:27.298Z");
        assertThat(response).bodyJson().extractingPath("$.changes[0].newPrice").isEqualTo(303.83);
        assertThat(response).bodyJson().extractingPath("$.changes[0].reason").isEqualTo("Demand up.");
    }

    @Test
    void defaultsToTheLastDay() {
        given(productRepository.findById("p-009")).willReturn(Optional.of(product("p-009")));
        given(priceHistoryRepository.changesSince("p-009", Instant.parse("2026-12-11T12:00:00Z"))).willReturn(List.of());

        var response = mvc.get().uri("/products/p-009/price-history");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.changes.length()").isEqualTo(0);
    }

    @Test
    void answers404ForAnUnknownProduct() {
        given(productRepository.findById("p-999")).willReturn(Optional.empty());

        var response = mvc.get().uri("/products/p-999/price-history");

        assertThat(response).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(response).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        verify(priceHistoryRepository, never()).changesSince(anyString(), any());
    }

    @Test
    void rejectsRangesTheTableDoesNotKeep() {
        assertThat(mvc.get().uri("/products/p-009/price-history?hours=0")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().uri("/products/p-009/price-history?hours=169")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private static Product product(String productId) {
        return new Product(productId, "Product " + productId, "home", new BigDecimal("279.00"),
                new BigDecimal("303.83"), 10, Instant.parse("2026-12-12T11:47:27.298Z"), 300, null);
    }
}
