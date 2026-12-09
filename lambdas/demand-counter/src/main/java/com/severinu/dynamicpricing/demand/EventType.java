package com.severinu.dynamicpricing.demand;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Kinds of shopper events, written in lowercase in the stream. Each one increments its own
 * counter attribute in the demand table.
 */
public enum EventType {
    @JsonProperty("view") VIEW("views"),
    @JsonProperty("cart") CART("carts"),
    @JsonProperty("order") ORDER("orders");

    private final String counterAttribute;

    EventType(String counterAttribute) {
        this.counterAttribute = counterAttribute;
    }

    public String counterAttribute() {
        return counterAttribute;
    }
}