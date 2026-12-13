package com.severinu.dynamicpricing.product;

import com.severinu.dynamicpricing.security.ApiScopes;
import com.severinu.dynamicpricing.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@WebMvcTest(ProductController.class)
@Import(SecurityConfig.class)
@WithMockUser(authorities = ApiScopes.PRODUCTS_READ)
class ProductControllerTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductRepository productRepository;

    @Test
    void listsAllProducts() {
        given(productRepository.findAll()).willReturn(List.of(
                product("p-001", "199.99", "209.99"),
                product("p-002", "59.99", "59.99")));

        var response = mvc.get().uri("/products");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.length()").isEqualTo(2);
        assertThat(response).bodyJson().extractingPath("$[0].productId").isEqualTo("p-001");
        assertThat(response).bodyJson().extractingPath("$[0].currentPrice").isEqualTo(209.99);
    }

    @Test
    void returnsOneProduct() {
        given(productRepository.findById("p-001")).willReturn(Optional.of(product("p-001", "199.99", "209.99")));

        var response = mvc.get().uri("/products/p-001");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.name").isEqualTo("Product p-001");
        assertThat(response).bodyJson().extractingPath("$.basePrice").isEqualTo(199.99);
        assertThat(response).bodyJson().extractingPath("$.priceUpdatedAt").isEqualTo("2026-12-08T15:58:00Z");
    }

    @Test
    void returnsProblemDetailWhenProductDoesNotExist() {
        given(productRepository.findById("p-999")).willReturn(Optional.empty());

        var response = mvc.get().uri("/products/p-999");

        assertThat(response).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(response).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response).bodyJson().extractingPath("$.title").isEqualTo("Product not found");
        assertThat(response).bodyJson().extractingPath("$.productId").isEqualTo("p-999");
    }

    @Test
    void listsTrendingProductsByDemandScoreWithoutQuietOnes() {
        given(productRepository.findAll()).willReturn(List.of(
                trending("p-001", 40),
                trending("p-002", 0),
                trending("p-003", 250),
                trending("p-004", 40),
                trending("p-005", 90)));

        var response = mvc.get().uri("/products/trending");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$[*].productId")
                .isEqualTo(List.of("p-003", "p-005", "p-001", "p-004"));
        assertThat(response).bodyJson().extractingPath("$[0].demandScore").isEqualTo(250);
        assertThat(response).bodyJson().extractingPath("$[0].scoreUpdatedAt").isEqualTo("2026-12-12T09:00:00Z");
    }

    @Test
    void limitsTheTrendingList() {
        given(productRepository.findAll()).willReturn(List.of(
                trending("p-001", 10), trending("p-002", 30), trending("p-003", 20)));

        var response = mvc.get().uri("/products/trending?limit=2");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$[*].productId").isEqualTo(List.of("p-002", "p-003"));
    }

    @Test
    void rejectsLimitOutsideTheAllowedRange() {
        var response = mvc.get().uri("/products/trending?limit=0");

        assertThat(response).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(response).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mvc.get().uri("/products/trending?limit=31")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private static Product product(String productId, String basePrice, String currentPrice) {
        return new Product(productId, "Product " + productId, "electronics",
                new BigDecimal(basePrice), new BigDecimal(currentPrice), 10,
                Instant.parse("2026-12-08T15:58:00Z"), 0, null);
    }

    private static Product trending(String productId, long demandScore) {
        return new Product(productId, "Product " + productId, "electronics",
                new BigDecimal("100.00"), new BigDecimal("100.00"), 10,
                Instant.parse("2026-12-08T15:58:00Z"), demandScore,
                demandScore > 0 ? Instant.parse("2026-12-12T09:00:00Z") : null);
    }
}
