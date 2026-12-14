package com.severinu.dynamicpricing.demand;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Kinds of shopper events, written in lowercase in the stream. Each one increments its own
 * counter attribute in the demand table.
 *
 * <p>Views and carts are free to send, so they count once per session, product and window.
 * An order always counts: each one is a purchase, already deduplicated by its event id.
 */
public enum EventType {
    @JsonProperty("view") VIEW("views", true),
    @JsonProperty("cart") CART("carts", true),
    @JsonProperty("order") ORDER("orders", false);

    private final String counterAttribute;
    private final boolean countsOncePerSession;

    EventType(String counterAttribute, boolean countsOncePerSession) {
        this.counterAttribute = counterAttribute;
        this.countsOncePerSession = countsOncePerSession;
    }

    public String counterAttribute() {
        return counterAttribute;
    }

    public boolean countsOncePerSession() {
        return countsOncePerSession;
    }
}
