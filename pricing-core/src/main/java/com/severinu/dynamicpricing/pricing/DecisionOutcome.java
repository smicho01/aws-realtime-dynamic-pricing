package com.severinu.dynamicpricing.pricing;

/** What a pricing decision did. Only the first two change the price. */
public enum DecisionOutcome {
    PRICE_RAISED,
    PRICE_LOWERED,
    NO_CHANGE,
    COOLDOWN,
    OUT_OF_STOCK,
    NO_BASELINE;

    public boolean changesPrice() {
        return this == PRICE_RAISED || this == PRICE_LOWERED;
    }
}