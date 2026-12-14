package com.severinu.dynamicpricing.demand;

import java.time.Instant;
import java.util.UUID;

/**
 * A shopper event as the API writes it to the stream. Only the fields the counter needs;
 * other fields in the record are ignored, so the API can add fields without breaking this
 * function.
 *
 * @param eventId     client-generated id, the idempotency key
 * @param type        view, cart or order
 * @param productId   product the shopper interacted with, the partition key of the stream
 * @param sessionId   anonymous browsing session; views and carts count once per session
 * @param receivedAt  when the API received the event; selects the minute that is counted
 * @param traceparent W3C trace context of the API request, only when that request was traced
 */
public record ShopperEventRecord(
        UUID eventId,
        EventType type,
        String productId,
        String sessionId,
        Instant receivedAt,
        String traceparent
) {

    boolean isComplete() {
        return eventId != null && type != null && isPresent(productId) && isPresent(sessionId) && receivedAt != null;
    }

    private static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }
}