package com.severinu.dynamicpricing.demand;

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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@WebMvcTest(DemandController.class)
@Import({DemandControllerTest.FixedClockConfig.class, SecurityConfig.class})
@WithMockUser(authorities = ApiScopes.PRODUCTS_READ)
class DemandControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-12T11:48:26Z");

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
    private DemandRepository demandRepository;

    @MockitoBean
    private ProductRepository productRepository;

    @Test
    void returnsTheDemandPerMinute() {
        given(productRepository.findById("p-005")).willReturn(Optional.of(product("p-005")));
        given(demandRepository.lastMinutes("p-005", 2, NOW)).willReturn(new DemandHistory("p-005", List.of(
                DemandMinute.quiet(Instant.parse("2026-12-12T11:47:00Z")),
                DemandMinute.of(Instant.parse("2026-12-12T11:48:00Z"), 200, 0, 1))));

        var response = mvc.get().uri("/products/p-005/demand?minutes=2");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.productId").isEqualTo("p-005");
        assertThat(response).bodyJson().extractingPath("$.minutes.length()").isEqualTo(2);
        assertThat(response).bodyJson().extractingPath("$.minutes[1].minute").isEqualTo("2026-12-12T11:48:00Z");
        assertThat(response).bodyJson().extractingPath("$.minutes[1].views").isEqualTo(200);
        assertThat(response).bodyJson().extractingPath("$.minutes[1].score").isEqualTo(210);
    }

    @Test
    void defaultsToTheLastHour() {
        given(productRepository.findById("p-005")).willReturn(Optional.of(product("p-005")));
        given(demandRepository.lastMinutes("p-005", 60, NOW)).willReturn(new DemandHistory("p-005", List.of()));

        assertThat(mvc.get().uri("/products/p-005/demand")).hasStatusOk();
    }

    @Test
    void answers404ForAnUnknownProduct() {
        given(productRepository.findById("p-999")).willReturn(Optional.empty());

        var response = mvc.get().uri("/products/p-999/demand");

        assertThat(response).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(response).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        verify(demandRepository, never()).lastMinutes(anyString(), anyInt(), any());
    }

    @Test
    void rejectsRangesTheTableDoesNotKeep() {
        assertThat(mvc.get().uri("/products/p-005/demand?minutes=0")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().uri("/products/p-005/demand?minutes=121")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private static Product product(String productId) {
        return new Product(productId, "Product " + productId, "electronics", new BigDecimal("119.00"),
                new BigDecimal("119.00"), 10, Instant.parse("2026-12-12T10:00:00Z"), 0, null);
    }
}
