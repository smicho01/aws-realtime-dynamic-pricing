package com.severinu.dynamicpricing.pricing;

/**
 * Views, add-to-carts and orders of one product over the pricing window (15 minutes).
 *
 * <p>The demand score weighs the events by how strongly they signal intent to buy:
 * a view counts 1, an add-to-cart 3 and an order 10.
 */
public record DemandCounts(long views, long carts, long orders) {

    public static final DemandCounts NONE = new DemandCounts(0, 0, 0);

    static final int VIEW_WEIGHT = 1;
    static final int CART_WEIGHT = 3;
    static final int ORDER_WEIGHT = 10;

    public DemandCounts {
        if (views < 0 || carts < 0 || orders < 0) {
            throw new IllegalArgumentException("Demand counts cannot be negative: " + views + ", " + carts + ", " + orders);
        }
    }

    public DemandCounts plus(DemandCounts other) {
        return new DemandCounts(views + other.views, carts + other.carts, orders + other.orders);
    }

    public long score() {
        return VIEW_WEIGHT * views + CART_WEIGHT * carts + orderScore();
    }

    /** The part of the score that comes from orders, the one signal that costs money to fake. */
    public long orderScore() {
        return ORDER_WEIGHT * orders;
    }
}