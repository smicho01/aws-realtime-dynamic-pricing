package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.ProductPricingState;

/**
 * A product as read from the products table: what the pricing engine needs, plus the item
 * version used for optimistic locking.
 *
 * @param state   pricing inputs of the product
 * @param version version of the item when it was read; the price update succeeds only if the
 *                item still has this version
 */
public record PricedProduct(ProductPricingState state, long version) {

    public String productId() {
        return state.productId();
    }
}