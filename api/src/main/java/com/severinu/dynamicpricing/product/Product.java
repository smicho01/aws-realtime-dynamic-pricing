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
 */
public record Product(
        String productId,
        String name,
        String category,
        BigDecimal basePrice,
        BigDecimal currentPrice,
        int stock,
        Instant priceUpdatedAt
) {
}