package com.severinu.dynamicpricing.product;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A product of the shop with its base price and the current, demand-based price.
 *
 * <p>Prices are {@link BigDecimal} with two decimal places: money is never a
 * {@code double}, because binary floating point cannot represent most decimal fractions.
 *
 * @param productId      unique id, for example {@code p-001}
 * @param name           display name
 * @param category       category used for related products, for example {@code electronics}
 * @param basePrice      price set by the shop; the floor and ceiling of dynamic prices derive from it
 * @param currentPrice   price every customer sees right now
 * @param stock          units in stock
 * @param priceUpdatedAt when the current price was last set
 * @param demandScore    demand score of the last 15 minutes as computed by the pricing job; 0 until
 *                       the job has seen demand for the product
 * @param scoreUpdatedAt when the demand score last changed, or null before the first change
 */
public record Product(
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
}