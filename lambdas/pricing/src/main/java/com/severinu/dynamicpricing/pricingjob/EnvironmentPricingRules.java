package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.PricingRules;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Builds the pricing rules of the Lambda: the defaults of {@link PricingRules}, with cooldown and
 * max step taken from environment variables when they are set.
 *
 * <p>This is what demo mode changes. A real shop changes a price at most every 10 minutes, which
 * is too slow to watch in a demo; with a 1 minute cooldown and 10 % steps, a burst of demand shows
 * on the price within a few minutes. The stack sets the variables from its {@code PricingMode}
 * parameter, so the code never needs to know which mode it runs in.
 *
 * <p>Values outside a sane range stop the function at start-up instead of pricing with them:
 * a typo like a 50 % step must not reach real prices.
 */
public final class EnvironmentPricingRules {

    static final String COOLDOWN_MINUTES = "PRICING_COOLDOWN_MINUTES";
    static final String MAX_STEP_PERCENT = "PRICING_MAX_STEP_PERCENT";

    private static final int MAX_COOLDOWN_MINUTES = 60;
    private static final int MIN_STEP_PERCENT = 1;
    private static final int MAX_STEP_PERCENT_LIMIT = 30;

    private EnvironmentPricingRules() {
    }

    /** @param environment looks up a variable by name, {@code System::getenv} in the Lambda */
    public static PricingRules read(UnaryOperator<String> environment) {
        PricingRules defaults = PricingRules.defaults();
        Duration cooldown = wholeNumber(environment, COOLDOWN_MINUTES, 0, MAX_COOLDOWN_MINUTES)
                .map(Duration::ofMinutes)
                .orElse(defaults.cooldown());
        BigDecimal maxStepRatio = wholeNumber(environment, MAX_STEP_PERCENT, MIN_STEP_PERCENT, MAX_STEP_PERCENT_LIMIT)
                .map(percent -> BigDecimal.valueOf(percent).movePointLeft(2))
                .orElse(defaults.maxStepRatio());
        return new PricingRules(
                defaults.floorRatio(),
                defaults.ceilingRatio(),
                maxStepRatio,
                cooldown,
                defaults.elasticity(),
                defaults.lowStockThreshold(),
                defaults.lowStockPremium(),
                defaults.anomalyDemandRatio(),
                defaults.minOrderShare());
    }

    private static Optional<Integer> wholeNumber(UnaryOperator<String> environment, String name, int min, int max) {
        String value = environment.apply(name);
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        int number;
        try {
            number = Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("%s must be a whole number, got '%s'".formatted(name, value));
        }
        if (number < min || number > max) {
            throw new IllegalStateException("%s must be between %d and %d, got %d".formatted(name, min, max, number));
        }
        return Optional.of(number);
    }
}