package com.severinu.dynamicpricing.pricehistory;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Price changes of one product since a point in time, oldest first.
 *
 * <p>Base and current price come along, so a chart can draw the base price line and the price
 * since the last change without a second request. A product without changes in the range has
 * an empty list and a flat line at its current price.
 *
 * @param productId    product id
 * @param basePrice    price set by the shop
 * @param currentPrice price right now
 * @param from         start of the range
 * @param changes      changes in the range, oldest first
 */
public record PriceHistory(
        String productId,
        BigDecimal basePrice,
        BigDecimal currentPrice,
        Instant from,
        List<PriceChange> changes
) {
}
