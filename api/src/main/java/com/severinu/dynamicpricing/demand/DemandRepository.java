package com.severinu.dynamicpricing.demand;

import com.severinu.dynamicpricing.config.DynamoDbProperties;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the per-minute demand counters that the demand-counter Lambda writes.
 *
 * <p>The table has one item per product and minute, and only for minutes with events. The
 * range is read with one Query on the sort key and the quiet minutes are filled in with zeros.
 * Items expire after 2 hours (TTL), which caps how far back the chart can go.
 *
 * <p>Attribute names go through placeholders because {@code minute} and {@code views} are
 * reserved words in DynamoDB expressions.
 */
@Repository
public class DemandRepository {

    private static final DateTimeFormatter MINUTE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public DemandRepository(DynamoDbClient dynamoDb, DynamoDbProperties properties) {
        this.dynamoDb = dynamoDb;
        this.tableName = properties.demandTable();
    }

    /**
     * The last {@code minutes} minutes up to and including the current one, which is still
     * filling up.
     */
    public DemandHistory lastMinutes(String productId, int minutes, Instant now) {
        Instant lastMinute = now.truncatedTo(ChronoUnit.MINUTES);
        Instant firstMinute = lastMinute.minus(Duration.ofMinutes(minutes - 1L));

        Map<String, DemandMinute> counted = new HashMap<>();
        dynamoDb.queryPaginator(QueryRequest.builder()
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
                .items()
                .forEach(item -> counted.put(item.get("minute").s(), toMinute(item)));

        List<DemandMinute> range = new ArrayList<>(minutes);
        for (Instant minute = firstMinute; !minute.isAfter(lastMinute); minute = minute.plus(Duration.ofMinutes(1))) {
            String key = MINUTE_FORMAT.format(minute);
            range.add(counted.getOrDefault(key, DemandMinute.quiet(minute)));
        }
        return new DemandHistory(productId, range);
    }

    private static DemandMinute toMinute(Map<String, AttributeValue> item) {
        Instant minute = Instant.parse(item.get("minute").s() + ":00Z");
        return DemandMinute.of(minute, counter(item, "views"), counter(item, "carts"), counter(item, "orders"));
    }

    /** A counter exists only once an event of its type arrived in that minute. */
    private static long counter(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? 0 : Long.parseLong(value.n());
    }
}
