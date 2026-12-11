package com.severinu.dynamicpricing.pricing;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * Tunable parameters of the pricing model and its guardrails. Ratios are fractions of a price,
 * so {@code 0.05} means 5 %.
 *
 * @param floorRatio       lowest allowed price as a fraction of the base price (0.90)
 * @param ceilingRatio     highest allowed price as a fraction of the base price (1.30)
 * @param maxStepRatio     largest change of the current price in one decision (0.05)
 * @param cooldown         minimum time between two price changes of one product (10 minutes)
 * @param elasticity       how strongly the target follows demand: the target multiplier is
 *                         {@code 1 + elasticity x (demandRatio - 1)}. With 0.10, demand at twice the
 *                         baseline targets +10 %, four times the baseline reaches the ceiling and
 *                         no demand at all reaches the floor.
 * @param lowStockThreshold stock at or below which the low stock premium can apply (5)
 * @param lowStockPremium  extra multiplier when stock is low and demand is above baseline (0.05),
 *                         like the last seats of a cheap fare class
 */
public record PricingRules(
        BigDecimal floorRatio,
        BigDecimal ceilingRatio,
        BigDecimal maxStepRatio,
        Duration cooldown,
        BigDecimal elasticity,
        int lowStockThreshold,
        BigDecimal lowStockPremium
) {

    public PricingRules {
        requirePositive(floorRatio, "floorRatio");
        requirePositive(maxStepRatio, "maxStepRatio");
        requireNotNegative(elasticity, "elasticity");
        requireNotNegative(lowStockPremium, "lowStockPremium");
        if (floorRatio.compareTo(BigDecimal.ONE) > 0 || ceilingRatio.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalArgumentException("The base price must lie between floor and ceiling: floorRatio "
                    + floorRatio + ", ceilingRatio " + ceilingRatio);
        }
        if (cooldown.isNegative()) {
            throw new IllegalArgumentException("cooldown cannot be negative: " + cooldown);
        }
        if (lowStockThreshold < 0) {
            throw new IllegalArgumentException("lowStockThreshold cannot be negative: " + lowStockThreshold);
        }
    }

    /** The rules described in the README: 90-130 % of base, 5 % steps, 10 minutes cooldown. */
    public static PricingRules defaults() {
        return new PricingRules(
                new BigDecimal("0.90"),
                new BigDecimal("1.30"),
                new BigDecimal("0.05"),
                Duration.ofMinutes(10),
                new BigDecimal("0.10"),
                5,
                new BigDecimal("0.05"));
    }

    private static void requirePositive(BigDecimal value, String name) {
        if (value.signum() <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }

    private static void requireNotNegative(BigDecimal value, String name) {
        if (value.signum() < 0) {
            throw new IllegalArgumentException(name + " cannot be negative: " + value);
        }
    }
}