package com.severinu.dynamicpricing.event;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Kinds of shopper behaviour that make up demand. Written in lowercase in JSON
 * ({@code "view"}, {@code "cart"}, {@code "order"}), the format shops and analytics tools
 * usually use. The pricing weights live in the pricing rules, not here.
 */
public enum EventType {
    @JsonProperty("view") VIEW,
    @JsonProperty("cart") CART,
    @JsonProperty("order") ORDER
}