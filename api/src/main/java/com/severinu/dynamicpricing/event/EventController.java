package com.severinu.dynamicpricing.event;

import com.severinu.dynamicpricing.config.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Receives shopper events and puts them on the stream. Clients send a JSON array of
 * 1 to 500 events; a single event is an array with one element.
 *
 * <p>Responses:
 * <ul>
 *   <li>202 Accepted: every event is in the stream. Accepted, not Created: demand and prices
 *       change later, asynchronously.</li>
 *   <li>400 Bad Request: the batch is invalid; nothing was published.</li>
 *   <li>503 Service Unavailable: some events were still rejected after retries. The client
 *       resends the whole batch with the same event ids; duplicates are skipped downstream.</li>
 * </ul>
 *
 * <p>Product ids are not checked against the catalogue here: that would cost a database read
 * per request. Consumers ignore events for unknown products.
 */
@RestController
@RequestMapping("/events")
@Tag(name = "Events", description = "Shopper behaviour in: the demand signal")
public class EventController {

    static final int MAX_EVENTS_PER_REQUEST = 500;

    private final ShopperEventPublisher publisher;
    private final Clock clock;

    public EventController(ShopperEventPublisher publisher, Clock clock) {
        this.publisher = publisher;
        this.clock = clock;
    }

    @PostMapping
    @Operation(summary = "Send shopper events",
            description = """
                    A JSON array of 1 to 500 events, a single event is an array with one element. \
                    Product ids are not checked: events for unknown products are ignored later. \
                    Safe to retry: send the same batch again with the same event ids and duplicates \
                    are skipped.""",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(array = @ArraySchema(minItems = 1, maxItems = MAX_EVENTS_PER_REQUEST,
                            schema = @Schema(implementation = ShopperEvent.class)))))
    @ApiResponse(responseCode = "202", description = "Every event is in the stream. Prices react within a minute.")
    @ApiResponse(responseCode = "400", ref = OpenApiConfig.INVALID_REQUEST)
    @ApiResponse(responseCode = "503",
            description = "Some events were still rejected after retries. Send the whole batch again, same event ids.",
            content = @Content(schema = @Schema(implementation = BatchPublishResult.class)))
    public ResponseEntity<BatchPublishResult> publishEvents(
            @RequestBody @NotEmpty @Size(max = MAX_EVENTS_PER_REQUEST) List<@Valid ShopperEvent> events) {
        Instant receivedAt = clock.instant();
        List<ShopperEventRecord> records = events.stream()
                .map(event -> ShopperEventRecord.from(event, receivedAt))
                .toList();

        BatchPublishResult result = publisher.publishAll(records);
        HttpStatus status = result.allSucceeded() ? HttpStatus.ACCEPTED : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).body(result);
    }
}