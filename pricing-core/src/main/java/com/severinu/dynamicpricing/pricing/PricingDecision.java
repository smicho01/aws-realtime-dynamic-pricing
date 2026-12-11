package com.severinu.dynamicpricing.pricing;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The result of pricing one product, with every input needed to explain it later.
 * When the price changes, this becomes the {@code price_changed} event in the audit trail.
 *
 * @param productId     product id
 * @param previousPrice price before the decision
 * @param newPrice      price after the decision; equal to previousPrice unless the outcome changes the price
 * @param targetPrice   price the demand alone would ask for, before step limit and cooldown
 * @param demandScore   demand score over the pricing window
 * @param baselineScore normal demand score of the product
 * @param demandRatio   demandScore / baselineScore, 4 decimals; zero when there is no baseline
 * @param outcome       what the decision did
 * @param reason        one sentence for humans, for example in an Athena query result
 * @param decidedAt     when the decision was made
 */
public record PricingDecision(
        String productId,
        BigDecimal previousPrice,
        BigDecimal newPrice,
        BigDecimal targetPrice,
        long demandScore,
        long baselineScore,
        BigDecimal demandRatio,
        DecisionOutcome outcome,
        String reason,
        Instant decidedAt
) {

    public boolean priceChanged() {
        return outcome.changesPrice();
    }
}