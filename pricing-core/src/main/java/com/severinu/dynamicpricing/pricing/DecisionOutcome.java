package com.severinu.dynamicpricing.pricing;

/**
 * What a pricing decision did. Only the first two change the price. {@code HELD_ANOMALY} is a rise
 * the engine refused because the demand behind it was not backed by orders.
 */
public enum DecisionOutcome {
    PRICE_RAISED,
    PRICE_LOWERED,
    NO_CHANGE,
    COOLDOWN,
    OUT_OF_STOCK,
    NO_BASELINE,
    HELD_ANOMALY;

    public boolean changesPrice() {
        return this == PRICE_RAISED || this == PRICE_LOWERED;
    }
}