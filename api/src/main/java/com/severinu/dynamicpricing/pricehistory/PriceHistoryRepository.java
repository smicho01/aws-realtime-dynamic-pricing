package com.severinu.dynamicpricing.pricehistory;

import com.severinu.dynamicpricing.config.DynamoDbProperties;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Reads the price changes that the pricing job records in the price-history table.
 *
 * <p>The sort key {@code changedAt} is text with three decimals ({@code 11:48:26.559Z}), the
 * format the pricing job writes, so "changed since" is a key condition and the result comes back
 * in time order. The paginator follows LastEvaluatedKey: in demo mode a busy product can collect
 * thousands of changes in 7 days, more than one page of 1 MB.
 */
@Repository
public class PriceHistoryRepository {

    static final DateTimeFormatter CHANGED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private static final int PRICE_SCALE = 2;

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public PriceHistoryRepository(DynamoDbClient dynamoDb, DynamoDbProperties properties) {
        this.dynamoDb = dynamoDb;
        this.tableName = properties.priceHistoryTable();
    }

    public List<PriceChange> changesSince(String productId, Instant from) {
        return dynamoDb.queryPaginator(QueryRequest.builder()
                        .tableName(tableName)
                        .keyConditionExpression("#productId = :productId AND #changedAt >= :from")
                        .expressionAttributeNames(Map.of("#productId", "productId", "#changedAt", "changedAt"))
                        .expressionAttributeValues(Map.of(
                                ":productId", AttributeValue.fromS(productId),
                                ":from", AttributeValue.fromS(CHANGED_AT_FORMAT.format(from))))
                        .scanIndexForward(true)
                        .build())
                .items()
                .stream()
                .map(PriceHistoryRepository::toChange)
                .toList();
    }

    private static PriceChange toChange(Map<String, AttributeValue> item) {
        return new PriceChange(
                Instant.parse(item.get("changedAt").s()),
                price(item.get("previousPrice")),
                price(item.get("newPrice")),
                price(item.get("targetPrice")),
                Long.parseLong(item.get("demandScore").n()),
                item.get("outcome").s(),
                item.get("reason").s());
    }

    /** DynamoDB drops trailing zeros, so 105.00 comes back as 105; prices always carry cents here. */
    private static BigDecimal price(AttributeValue value) {
        return new BigDecimal(value.n()).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
    }
}
