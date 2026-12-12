package com.severinu.dynamicpricing.product;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Product as returned by the API.
 *
 * <p>Kept separate from {@link Product}, so internal fields added later (demand baseline,
 * version for optimistic locking) never leak into the public contract by accident.
 */
public record ProductResponse(
        String productId,
        String name,
        String category,
        BigDecimal basePrice,
        BigDecimal currentPrice,
        int stock,
        Instant priceUpdatedAt,
        long demandScore,
        Instant scoreUpdatedAt
) {

    static ProductResponse from(Product product) {
        return new ProductResponse(
                product.productId(),
                product.name(),
                product.category(),
                product.basePrice(),
                product.currentPrice(),
                product.stock(),
                product.priceUpdatedAt(),
                product.demandScore(),
                product.scoreUpdatedAt()
        );
    }
}