package com.severinu.dynamicpricing.event;

import io.swagger.v3.oas.annotations.media.Schema;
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
@Schema(description = "One shopper action on one product.")
public record ShopperEvent(
        @Schema(description = "Created by the client, kept when the event is sent again, so duplicates are skipped.",
                example = "7f1c1a52-8f3e-4c55-9a7e-2f0c5b1d6e11")
        @NotNull UUID eventId,
        @Schema(description = "view counts 1, cart 3, order 10 towards the demand score.")
        @NotNull EventType type,
        @Schema(example = "p-005")
        @NotBlank @Size(max = 64) String productId,
        @Schema(description = "Anonymous browsing session. Never a customer id, email or other personal data.",
                example = "s-4b9e")
        @NotBlank @Size(max = 64) String sessionId,
        @Schema(description = "When the shopper did it, by the client's clock.", example = "2026-12-12T18:53:05Z")
        @NotNull Instant occurredAt
) {
}