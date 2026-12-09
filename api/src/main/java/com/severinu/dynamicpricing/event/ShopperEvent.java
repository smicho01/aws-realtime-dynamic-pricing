package com.severinu.dynamicpricing.event;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

/**
 * One shopper action as sent by the client (a browser, or the traffic generator).
 *
 * <p>The client creates {@code eventId}. If a request fails and the client sends the same
 * event again, the id stays the same, so consumers can recognise and skip the duplicate.
 * That is what makes a client retry safe.
 *
 * @param eventId    client-generated unique id, used for deduplication downstream
 * @param type       view, cart or order
 * @param productId  product the shopper interacted with
 * @param sessionId  anonymous browsing session; never a customer identity
 * @param occurredAt when the action happened on the client
 */
public record ShopperEvent(
        @NotNull UUID eventId,
        @NotNull EventType type,
        @NotBlank @Size(max = 64) String productId,
        @NotBlank @Size(max = 64) String sessionId,
        @NotNull Instant occurredAt
) {
}