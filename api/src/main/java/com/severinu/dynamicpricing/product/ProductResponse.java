package com.severinu.dynamicpricing.product;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Product as returned by the API.
 *
 * <p>Kept separate from {@link Product}, so internal fields added later (demand baseline,
 * version for optimistic locking) never leak into the public contract by accident.
 */
@Schema(description = "A product with its current price. Every shopper gets the same price.")
public record ProductResponse(
        @Schema(example = "p-005")
        String productId,
        @Schema(example = "Mechanical Keyboard")
        String name,
        @Schema(example = "electronics")
        String category,
        @Schema(description = "Price set by the shop. The current price stays between 90 % and 130 % of it.",
                example = "119.00")
        BigDecimal basePrice,
        @Schema(description = "The price to show and to charge.", example = "129.59")
        BigDecimal currentPrice,
        int stock,
        @Schema(description = "Last price change. Null until the price changes for the first time.")
        Instant priceUpdatedAt,
        @Schema(description = "Weighted demand of the last 15 minutes that the current price is based on.",
                example = "200")
        long demandScore,
        @Schema(description = "When the demand score last changed. Null until it changes for the first time.")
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