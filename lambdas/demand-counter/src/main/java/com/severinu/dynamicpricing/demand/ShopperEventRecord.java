package com.severinu.dynamicpricing.demand;

import java.time.Instant;
import java.util.UUID;

/**
 * A shopper event as the API writes it to the stream. Only the fields the counter needs;
 * other fields in the record are ignored, so the API can add fields without breaking this
 * function.
 *
 * @param eventId    client-generated id, the idempotency key
 * @param type       view, cart or order
 * @param productId  product the shopper interacted with, the partition key of the stream
 * @param receivedAt when the API received the event; selects the minute that is counted
 */
public record ShopperEventRecord(
        UUID eventId,
        EventType type,
        String productId,
        Instant receivedAt
) {

    boolean isComplete() {
        return eventId != null && type != null && productId != null && !productId.isBlank() && receivedAt != null;
    }
}