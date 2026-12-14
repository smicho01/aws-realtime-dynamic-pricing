package com.severinu.dynamicpricing.demand;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Counts one shopper event in the demand table, exactly once, and a view or cart at most once
 * per session, product, type and 15-minute window.
 *
 * <p>All writes go into one DynamoDB transaction:
 * <ol>
 *   <li>a put of the event id into the processed-events table, allowed only when the id is not
 *       there yet,</li>
 *   <li>for a view or cart, a put of the session marker
 *       {@code session#<sessionId>#<productId>#<type>#<window start>} into the same table, allowed only
 *       when the marker is not there yet,</li>
 *   <li>an {@code ADD} of 1 to the counter of the event type, in the item of the product and
 *       the minute the API received the event.</li>
 * </ol>
 * When Kinesis delivers the same event again, the first condition fails. When a session sends a
 * second view of the same product in the same window, the second one fails. Either way the whole
 * transaction is cancelled and the counter does not change; the cancellation reasons, in the
 * order of the items, tell which condition failed. A bot that repeats views from one session
 * therefore adds at most one view per product every 15 minutes. All items expire through
 * DynamoDB TTL, so neither table grows without limit; the window is part of the marker key, so
 * the dedup does not depend on when TTL deletes an item.
 */
public class DemandCounter {

    static final Duration DEMAND_RETENTION = Duration.ofHours(2);
    static final Duration PROCESSED_EVENT_RETENTION = Duration.ofHours(24);
    static final Duration SESSION_WINDOW = Duration.ofMinutes(15);
    static final Duration SESSION_MARKER_RETENTION = Duration.ofMinutes(30);

    private static final DateTimeFormatter MINUTE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").withZone(ZoneOffset.UTC);
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final int EVENT_ID_ITEM = 0;
    private static final int SESSION_MARKER_ITEM = 1;

    private final DynamoDbClient dynamoDb;
    private final String demandTable;
    private final String processedEventsTable;
    private final Clock clock;

    public DemandCounter(DynamoDbClient dynamoDb, String demandTable, String processedEventsTable, Clock clock) {
        this.dynamoDb = dynamoDb;
        this.demandTable = demandTable;
        this.processedEventsTable = processedEventsTable;
        this.clock = clock;
    }

    public CountOutcome count(ShopperEventRecord event) {
        Instant minuteStart = event.receivedAt().truncatedTo(ChronoUnit.MINUTES);

        List<TransactWriteItem> transaction = new ArrayList<>();
        transaction.add(TransactWriteItem.builder().put(markProcessed(event)).build());
        if (event.type().countsOncePerSession()) {
            transaction.add(TransactWriteItem.builder().put(markSessionSignal(event)).build());
        }
        transaction.add(TransactWriteItem.builder().update(incrementCounter(event, minuteStart)).build());

        try {
            dynamoDb.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(transaction).build());
            return CountOutcome.COUNTED;
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (conditionFailed(reasons, EVENT_ID_ITEM)) {
                return CountOutcome.DUPLICATE;
            }
            if (event.type().countsOncePerSession() && conditionFailed(reasons, SESSION_MARKER_ITEM)) {
                return CountOutcome.REPEAT_SESSION_SIGNAL;
            }
            throw e;
        }
    }

    static String sessionMarker(ShopperEventRecord event) {
        return "session#" + event.sessionId() + "#" + event.productId() + "#" + event.type().counterAttribute()
                + "#" + MINUTE_FORMAT.format(windowStart(event.receivedAt()));
    }

    static Instant windowStart(Instant receivedAt) {
        long windowSeconds = SESSION_WINDOW.toSeconds();
        return Instant.ofEpochSecond(Math.floorDiv(receivedAt.getEpochSecond(), windowSeconds) * windowSeconds);
    }

    private Put markProcessed(ShopperEventRecord event) {
        return Put.builder()
                .tableName(processedEventsTable)
                .item(Map.of(
                        "eventId", string(event.eventId().toString()),
                        "productId", string(event.productId()),
                        "expiresAt", number(clock.instant().plus(PROCESSED_EVENT_RETENTION).getEpochSecond())))
                .conditionExpression("attribute_not_exists(eventId)")
                .build();
    }

    private Put markSessionSignal(ShopperEventRecord event) {
        return Put.builder()
                .tableName(processedEventsTable)
                .item(Map.of(
                        "eventId", string(sessionMarker(event)),
                        "productId", string(event.productId()),
                        "expiresAt", number(windowStart(event.receivedAt())
                                .plus(SESSION_MARKER_RETENTION).getEpochSecond())))
                .conditionExpression("attribute_not_exists(eventId)")
                .build();
    }

    private Update incrementCounter(ShopperEventRecord event, Instant minuteStart) {
        return Update.builder()
                .tableName(demandTable)
                .key(Map.of(
                        "productId", string(event.productId()),
                        "minute", string(MINUTE_FORMAT.format(minuteStart))))
                .updateExpression("ADD #counter :one SET expiresAt = if_not_exists(expiresAt, :expiresAt)")
                .expressionAttributeNames(Map.of("#counter", event.type().counterAttribute()))
                .expressionAttributeValues(Map.of(
                        ":one", number(1),
                        ":expiresAt", number(minuteStart.plus(DEMAND_RETENTION).getEpochSecond())))
                .build();
    }

    private static boolean conditionFailed(List<CancellationReason> reasons, int item) {
        return reasons.size() > item && CONDITIONAL_CHECK_FAILED.equals(reasons.get(item).code());
    }

    private static AttributeValue string(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue number(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }
}
