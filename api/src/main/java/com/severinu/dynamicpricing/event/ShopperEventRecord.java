package com.severinu.dynamicpricing.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/**
 * The shopper event as stored in the Kinesis stream and later in the data lake.
 *
 * <p>Adds what only the server knows: the schema version, so consumers can handle format
 * changes, and the time the API received the event, which can differ from the client's
 * clock in {@code occurredAt}.
 *
 * <p>{@code traceparent} is the W3C trace context of the API request, present only when that
 * request was traced. The demand-counter continues the trace with it.
 */
public record ShopperEventRecord(
        int schemaVersion,
        UUID eventId,
        EventType type,
        String productId,
        String sessionId,
        Instant occurredAt,
        Instant receivedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String traceparent
) {

    static final int CURRENT_SCHEMA_VERSION = 1;

    static ShopperEventRecord from(ShopperEvent event, Instant receivedAt) {
        return new ShopperEventRecord(
                CURRENT_SCHEMA_VERSION,
                event.eventId(),
                event.type(),
                event.productId(),
                event.sessionId(),
                event.occurredAt(),
                receivedAt,
                null
        );
    }

    ShopperEventRecord withTraceparent(String traceparent) {
        return new ShopperEventRecord(schemaVersion, eventId, type, productId, sessionId, occurredAt, receivedAt,
                traceparent);
    }
}