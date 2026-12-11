package com.severinu.dynamicpricing.pricing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * What the pricing engine needs to know about one product, as stored in the products table.
 *
 * @param productId         product id
 * @param basePrice         reference price the guardrails are relative to
 * @param currentPrice      price customers see now
 * @param stock             units in stock
 * @param baselineScore     demand score of a normal 15 minutes for this product; demand is judged
 *                          relative to it, so a quiet product and a best seller are treated fairly
 * @param lastPriceChangeAt when the price last changed, or null when it never changed
 */
public record ProductPricingState(
        String productId,
        BigDecimal basePrice,
        BigDecimal currentPrice,
        int stock,
        long baselineScore,
        Instant lastPriceChangeAt
) {

    public ProductPricingState {
        if (productId == null || productId.isBlank()) {
            throw new IllegalArgumentException("productId is required");
        }
        if (basePrice.signum() <= 0 || currentPrice.signum() <= 0) {
            throw new IllegalArgumentException("Prices must be positive for " + productId
                    + ": base " + basePrice + ", current " + currentPrice);
        }
    }

    public Optional<Instant> lastPriceChange() {
        return Optional.ofNullable(lastPriceChangeAt);
    }
}