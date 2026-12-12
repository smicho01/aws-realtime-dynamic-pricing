package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.ProductPricingState;

/**
 * A product as read from the products table: what the pricing engine needs, plus the item
 * version used for optimistic locking and the demand score written by the previous run.
 *
 * @param state       pricing inputs of the product
 * @param version     version of the item when it was read; the price update succeeds only if the
 *                    item still has this version
 * @param demandScore demand score stored by an earlier run, or null before the first one
 */
public record PricedProduct(ProductPricingState state, long version, Long demandScore) {

    public String productId() {
        return state.productId();
    }

    /** True when the score of this run differs from the stored one, so it has to be written. */
    public boolean scoreChanged(long newScore) {
        return demandScore == null || demandScore != newScore;
    }
}