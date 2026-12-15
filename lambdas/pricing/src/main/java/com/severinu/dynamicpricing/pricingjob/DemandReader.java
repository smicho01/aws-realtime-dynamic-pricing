package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.DemandCounts;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * Reads the demand of one product over the pricing window from the demand table, where the
 * demand-counter keeps one item per product and minute.
 *
 * <p>The window is the current minute and the 14 before it. The current minute is still
 * filling up, which lets prices react within a minute of a burst. Items older than the window
 * stay in the table until their TTL removes them; the key condition simply does not read them.
 *
 * <p>Attribute names go through placeholders ({@code #views}) because some of them, like
 * {@code views} and {@code minute}, are reserved words in DynamoDB expressions.
 */
public class DemandReader {

    public static final Duration WINDOW = Duration.ofMinutes(15);

    private static final DateTimeFormatter MINUTE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public DemandReader(DynamoDbClient dynamoDb, String tableName) {
        this.dynamoDb = dynamoDb;
        this.tableName = tableName;
    }

    /**
     * Sums the counters of the minutes in the window, and keeps the events of the minute before
     * last apart (see {@link DemandWindow}). At most 15 small items, always one page, so a single Query is enough.
     */
    public DemandWindow windowFor(String productId, Instant now) {
        Instant lastMinute = now.truncatedTo(ChronoUnit.MINUTES);
        Instant firstMinute = lastMinute.minus(WINDOW).plus(Duration.ofMinutes(1));
        String settledMinute = MINUTE_FORMAT.format(lastMinute.minus(Duration.ofMinutes(2)));

        var items = dynamoDb.query(QueryRequest.builder()
                        .tableName(tableName)
                        .keyConditionExpression("productId = :productId AND #minute BETWEEN :first AND :last")
                        .expressionAttributeNames(Map.of(
                                "#minute", "minute", "#views", "views", "#carts", "carts", "#orders", "orders"))
                        .expressionAttributeValues(Map.of(
                                ":productId", AttributeValue.fromS(productId),
                                ":first", AttributeValue.fromS(MINUTE_FORMAT.format(firstMinute)),
                                ":last", AttributeValue.fromS(MINUTE_FORMAT.format(lastMinute))))
                        .projectionExpression("#minute, #views, #carts, #orders")
                        .build())
                .items();

        DemandCounts total = DemandCounts.NONE;
        long eventsInSettledMinute = 0;
        for (Map<String, AttributeValue> item : items) {
            DemandCounts minute = new DemandCounts(counter(item, "views"), counter(item, "carts"), counter(item, "orders"));
            total = total.plus(minute);
            AttributeValue minuteKey = item.get("minute");
            if (minuteKey != null && settledMinute.equals(minuteKey.s())) {
                eventsInSettledMinute = minute.views() + minute.carts() + minute.orders();
            }
        }
        return new DemandWindow(total, eventsInSettledMinute);
    }

    /** A counter exists only once an event of its type arrived in that minute. */
    private static long counter(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? 0 : Long.parseLong(value.n());
    }
}