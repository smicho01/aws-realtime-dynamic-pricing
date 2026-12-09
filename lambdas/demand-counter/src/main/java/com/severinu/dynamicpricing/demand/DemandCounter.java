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
import java.util.List;
import java.util.Map;

/**
 * Counts one shopper event in the demand table, exactly once.
 *
 * <p>Both writes go into one DynamoDB transaction:
 * <ol>
 *   <li>a put of the event id into the processed-events table, allowed only when the id is not
 *       there yet,</li>
 *   <li>an {@code ADD} of 1 to the counter of the event type, in the item of the product and
 *       the minute the API received the event.</li>
 * </ol>
 * When Kinesis delivers the same event again, the condition fails, the whole transaction is
 * cancelled and the counter does not change. Both items expire through DynamoDB TTL, so
 * neither table grows without limit.
 */
public class DemandCounter {

    static final Duration DEMAND_RETENTION = Duration.ofHours(2);
    static final Duration PROCESSED_EVENT_RETENTION = Duration.ofHours(24);

    private static final DateTimeFormatter MINUTE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").withZone(ZoneOffset.UTC);
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";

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
        Instant now = clock.instant();

        Put markProcessed = Put.builder()
                .tableName(processedEventsTable)
                .item(Map.of(
                        "eventId", string(event.eventId().toString()),
                        "productId", string(event.productId()),
                        "expiresAt", number(now.plus(PROCESSED_EVENT_RETENTION).getEpochSecond())))
                .conditionExpression("attribute_not_exists(eventId)")
                .build();

        Update incrementCounter = Update.builder()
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

        try {
            dynamoDb.transactWriteItems(TransactWriteItemsRequest.builder()
                    .transactItems(
                            TransactWriteItem.builder().put(markProcessed).build(),
                            TransactWriteItem.builder().update(incrementCounter).build())
                    .build());
            return CountOutcome.COUNTED;
        } catch (TransactionCanceledException e) {
            if (isAlreadyProcessed(e.cancellationReasons())) {
                return CountOutcome.DUPLICATE;
            }
            throw e;
        }
    }

    /** Cancellation reasons come in the order of the transaction items; the first one is the put. */
    private static boolean isAlreadyProcessed(List<CancellationReason> reasons) {
        return !reasons.isEmpty() && CONDITIONAL_CHECK_FAILED.equals(reasons.getFirst().code());
    }

    private static AttributeValue string(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue number(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }
}