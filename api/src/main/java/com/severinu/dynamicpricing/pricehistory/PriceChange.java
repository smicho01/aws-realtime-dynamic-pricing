package com.severinu.dynamicpricing.pricehistory;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One price change of a product, one step of the price chart.
 *
 * @param changedAt     when the pricing job changed the price
 * @param previousPrice price before the change
 * @param newPrice      price after the change
 * @param targetPrice   price the demand asked for; differs from newPrice when the step limit applied
 * @param demandScore   demand score of the last 15 minutes at that moment
 * @param outcome       PRICE_RAISED or PRICE_LOWERED
 * @param reason        the one-sentence explanation written by the pricing job
 */
public record PriceChange(
        Instant changedAt,
        BigDecimal previousPrice,
        BigDecimal newPrice,
        BigDecimal targetPrice,
        long demandScore,
        String outcome,
        String reason
) {
}
