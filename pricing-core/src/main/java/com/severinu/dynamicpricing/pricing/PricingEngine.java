package com.severinu.dynamicpricing.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Decides the price of one product from its demand. Pure function of its inputs: no clock, no I/O,
 * so the same inputs always give the same decision and every rule is unit tested.
 *
 * <p>The steps, in order:
 * <ol>
 *   <li>Out of stock or without a baseline: keep the price.</li>
 *   <li>Demand ratio = demand score / baseline score.</li>
 *   <li>Target multiplier = 1 + elasticity x (ratio - 1), plus the low stock premium when stock is
 *       low and demand above baseline, clamped to [floor, ceiling].</li>
 *   <li>Target price = base price x multiplier, rounded half up to cents.</li>
 *   <li>Anomaly guard: when demand is at least the anomaly ratio and less than the minimum share
 *       of its score comes from orders, a rise is held. Views and carts are free to fake, so a
 *       surge without purchases is treated as possible bot traffic. A decrease still goes ahead.</li>
 *   <li>Cooldown: no change within the cooldown after the minute of the last change.</li>
 *   <li>Step limit: move towards the target by at most the max step of the current price.</li>
 *   <li>Band: the result always lies within [floor, ceiling] of the base price, even when that
 *       needs a bigger step (for example after the base price was lowered).</li>
 * </ol>
 *
 * <p>The cooldown counts from the start of the minute of the last change. The scheduler starts
 * runs at about the same second every minute, give or take a few milliseconds; counted from
 * the exact instant, a run a few milliseconds early would fall into the cooldown and the change
 * would slip by a whole minute. Counted from the minute, a 10 minute cooldown means one change
 * per 10 clock minutes, and a 1 minute cooldown in demo mode really allows a change every run.
 *
 * <p>Limits are rounded inwards (floor up, ceiling down, step limits towards the current price),
 * so rounding to cents can never break a guardrail.
 */
public class PricingEngine {

    private static final int RATIO_SCALE = 4;
    private static final int PRICE_SCALE = 2;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final PricingRules rules;

    public PricingEngine(PricingRules rules) {
        this.rules = rules;
    }

    public PricingDecision decide(ProductPricingState product, DemandCounts demand, Instant now) {
        long score = demand.score();
        BigDecimal current = product.currentPrice();

        if (product.stock() <= 0) {
            return unchanged(product, score, BigDecimal.ZERO, current, DecisionOutcome.OUT_OF_STOCK, now,
                    "Out of stock: price kept at %s.".formatted(current));
        }
        if (product.baselineScore() <= 0) {
            return unchanged(product, score, BigDecimal.ZERO, current, DecisionOutcome.NO_BASELINE, now,
                    "No baseline demand: price kept at %s.".formatted(current));
        }

        BigDecimal ratio = BigDecimal.valueOf(score)
                .divide(BigDecimal.valueOf(product.baselineScore()), RATIO_SCALE, RoundingMode.HALF_UP);
        boolean lowStockPremium = product.stock() <= rules.lowStockThreshold() && ratio.compareTo(BigDecimal.ONE) > 0;
        BigDecimal target = targetPrice(product.basePrice(), ratio, lowStockPremium);
        String demandText = "Demand %sx baseline (score %d, baseline %d)%s"
                .formatted(ratio.setScale(2, RoundingMode.HALF_UP), score, product.baselineScore(),
                        lowStockPremium ? " with low stock (" + product.stock() + " left)" : "");

        if (target.compareTo(current) == 0) {
            return unchanged(product, score, ratio, target, DecisionOutcome.NO_CHANGE, now,
                    "%s: price already at target %s.".formatted(demandText, target));
        }

        if (target.compareTo(current) > 0 && isNotBackedByOrders(demand, ratio)) {
            return unchanged(product, score, ratio, target, DecisionOutcome.HELD_ANOMALY, now,
                    "%s, but only %s %% of it from orders (%d views, %d carts, %d orders; at least %s %% needed): "
                            .formatted(demandText, percent(orderShare(demand)), demand.views(), demand.carts(),
                                    demand.orders(), percent(rules.minOrderShare()))
                            + "rise to target %s held as possible fake demand, price kept at %s."
                            .formatted(target, current));
        }

        Instant nextChangeAllowed = product.lastPriceChange()
                .map(lastChange -> lastChange.truncatedTo(ChronoUnit.MINUTES).plus(rules.cooldown()))
                .orElse(Instant.MIN);
        if (now.isBefore(nextChangeAllowed)) {
            return unchanged(product, score, ratio, target, DecisionOutcome.COOLDOWN, now,
                    "%s: target %s, but the price changed less than %d minutes ago; next change allowed at %s."
                            .formatted(demandText, target, rules.cooldown().toMinutes(), nextChangeAllowed));
        }

        BigDecimal stepped = limitStep(current, target);
        BigDecimal newPrice = clampToBand(product.basePrice(), stepped);

        if (newPrice.compareTo(current) == 0) {
            return unchanged(product, score, ratio, target, DecisionOutcome.NO_CHANGE, now,
                    "%s: target %s, but the allowed step is smaller than one cent.".formatted(demandText, target));
        }

        DecisionOutcome outcome = newPrice.compareTo(current) > 0 ? DecisionOutcome.PRICE_RAISED : DecisionOutcome.PRICE_LOWERED;
        String limitText = explainLimit(target, stepped, newPrice);
        String reason = "%s: target %s, price %s from %s to %s (%s%%)%s."
                .formatted(demandText, target, outcome == DecisionOutcome.PRICE_RAISED ? "raised" : "lowered",
                        current, newPrice, percentChange(current, newPrice), limitText);
        return new PricingDecision(product.productId(), current, newPrice, target, score, product.baselineScore(),
                ratio, outcome, reason, now);
    }

    private boolean isNotBackedByOrders(DemandCounts demand, BigDecimal ratio) {
        return ratio.compareTo(rules.anomalyDemandRatio()) >= 0
                && BigDecimal.valueOf(demand.orderScore())
                .compareTo(rules.minOrderShare().multiply(BigDecimal.valueOf(demand.score()))) < 0;
    }

    private static BigDecimal orderShare(DemandCounts demand) {
        return BigDecimal.valueOf(demand.orderScore())
                .divide(BigDecimal.valueOf(demand.score()), RATIO_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal targetPrice(BigDecimal basePrice, BigDecimal ratio, boolean lowStockPremium) {
        BigDecimal multiplier = BigDecimal.ONE.add(rules.elasticity().multiply(ratio.subtract(BigDecimal.ONE)));
        if (lowStockPremium) {
            multiplier = multiplier.add(rules.lowStockPremium());
        }
        BigDecimal clamped = multiplier.max(rules.floorRatio()).min(rules.ceilingRatio());
        return clampToBand(basePrice, basePrice.multiply(clamped).setScale(PRICE_SCALE, RoundingMode.HALF_UP));
    }

    private BigDecimal limitStep(BigDecimal current, BigDecimal target) {
        BigDecimal maxUp = current.multiply(BigDecimal.ONE.add(rules.maxStepRatio())).setScale(PRICE_SCALE, RoundingMode.FLOOR);
        BigDecimal maxDown = current.multiply(BigDecimal.ONE.subtract(rules.maxStepRatio())).setScale(PRICE_SCALE, RoundingMode.CEILING);
        return target.min(maxUp).max(maxDown);
    }

    private BigDecimal clampToBand(BigDecimal basePrice, BigDecimal price) {
        BigDecimal floor = basePrice.multiply(rules.floorRatio()).setScale(PRICE_SCALE, RoundingMode.CEILING);
        BigDecimal ceiling = basePrice.multiply(rules.ceilingRatio()).setScale(PRICE_SCALE, RoundingMode.FLOOR);
        return price.max(floor).min(ceiling);
    }

    private String explainLimit(BigDecimal target, BigDecimal stepped, BigDecimal newPrice) {
        if (stepped.compareTo(newPrice) != 0) {
            return ", moved straight into the allowed band of %s-%s %% of base price"
                    .formatted(percent(rules.floorRatio()), percent(rules.ceilingRatio()));
        }
        if (stepped.compareTo(target) != 0) {
            return ", limited by the max step of %s %%".formatted(percent(rules.maxStepRatio()));
        }
        return "";
    }

    private static String percentChange(BigDecimal from, BigDecimal to) {
        BigDecimal change = to.subtract(from).multiply(HUNDRED).divide(from, 1, RoundingMode.HALF_UP);
        return (change.signum() > 0 ? "+" : "") + change.toPlainString();
    }

    private static String percent(BigDecimal ratio) {
        return ratio.multiply(HUNDRED).stripTrailingZeros().toPlainString();
    }

    private static PricingDecision unchanged(ProductPricingState product, long score, BigDecimal ratio,
                                             BigDecimal target, DecisionOutcome outcome, Instant now, String reason) {
        return new PricingDecision(product.productId(), product.currentPrice(), product.currentPrice(), target,
                score, product.baselineScore(), ratio, outcome, reason, now);
    }
}