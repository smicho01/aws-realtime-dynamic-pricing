package com.severinu.dynamicpricing.demand;

import java.time.Instant;

/**
 * Shopper events of one product in one minute, one point of the demand chart.
 *
 * <p>The score uses the same weights as the pricing job (view 1, add-to-cart 3, order 10), so the
 * chart shows the signal prices are made from. The weights are defined in {@code pricing-core};
 * the API stays independent of that module, so they are repeated here and pinned by a test.
 *
 * @param minute start of the minute, UTC
 * @param views  product page views
 * @param carts  add-to-carts
 * @param orders orders
 * @param score  weighted demand of this minute
 */
public record DemandMinute(Instant minute, long views, long carts, long orders, long score) {

    static final int VIEW_WEIGHT = 1;
    static final int CART_WEIGHT = 3;
    static final int ORDER_WEIGHT = 10;

    static DemandMinute of(Instant minute, long views, long carts, long orders) {
        return new DemandMinute(minute, views, carts, orders,
                VIEW_WEIGHT * views + CART_WEIGHT * carts + ORDER_WEIGHT * orders);
    }

    static DemandMinute quiet(Instant minute) {
        return of(minute, 0, 0, 0);
    }
}
