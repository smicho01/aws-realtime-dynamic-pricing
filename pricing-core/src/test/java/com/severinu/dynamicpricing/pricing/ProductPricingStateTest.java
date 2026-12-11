package com.severinu.dynamicpricing.pricing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ProductPricingStateTest {

    @Test
    void exposesLastPriceChangeWhenKnown() {
        Instant changedAt = Instant.parse("2026-12-10T19:00:00Z");

        assertThat(state("p-001", "100.00", "100.00", changedAt).lastPriceChange()).contains(changedAt);
        assertThat(state("p-001", "100.00", "100.00", null).lastPriceChange()).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "  ")
    void requiresProductId(String productId) {
        assertThatIllegalArgumentException().isThrownBy(() -> state(productId, "100.00", "100.00", null));
    }

    @ParameterizedTest
    @CsvSource({"0, 100.00", "100.00, 0", "-1, 100.00", "100.00, -1"})
    void requiresPositivePrices(String basePrice, String currentPrice) {
        assertThatIllegalArgumentException().isThrownBy(() -> state("p-001", basePrice, currentPrice, null));
    }

    private static ProductPricingState state(String productId, String basePrice, String currentPrice, Instant changedAt) {
        return new ProductPricingState(productId, new BigDecimal(basePrice), new BigDecimal(currentPrice), 10, 50, changedAt);
    }
}