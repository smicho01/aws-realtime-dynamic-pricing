package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.PricingDecision;
import com.severinu.dynamicpricing.pricing.ProductPricingState;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Reads products from the products table and writes new prices back.
 *
 * <p>Price updates use optimistic locking: every item carries a {@code version} number, and an
 * update is applied only when the version is still the one that was read, incrementing it in
 * the same write. If anything else changed the product in the meantime (another pricing run,
 * a stock update), the update is rejected instead of overwriting that change.
 *
 * <p>Every run also stores the demand score of each product ({@code demandScore},
 * {@code scoreUpdatedAt}), which the API sorts by for trending products. Trending and pricing
 * therefore use the same signal. The score is written only when it changed, so quiet products
 * cost no writes, and {@code scoreUpdatedAt} is the time of the last change.
 */
public class ProductCatalog {

    private static final List<String> ATTRIBUTES = List.of(
            "productId", "basePrice", "currentPrice", "stock", "baselineDemand", "version", "lastPriceChangeAt",
            "demandScore");

    /**
     * Every attribute name goes through a placeholder ({@code #stock}), so no name can clash with
     * one of the several hundred reserved words of DynamoDB expressions.
     */
    private static final Map<String, String> PROJECTION_NAMES =
            ATTRIBUTES.stream().collect(Collectors.toMap(name -> "#" + name, name -> name));
    private static final String PROJECTION =
            ATTRIBUTES.stream().map(name -> "#" + name).collect(Collectors.joining(", "));

    private static final int PRICE_SCALE = 2;

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public ProductCatalog(DynamoDbClient dynamoDb, String tableName) {
        this.dynamoDb = dynamoDb;
        this.tableName = tableName;
    }

    /**
     * All products. A scan reads the whole table, which is right for a catalogue of 30 items;
     * it follows the pagination so it stays correct when the table outgrows one page (1 MB).
     */
    public List<PricedProduct> loadAll() {
        List<PricedProduct> products = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanResponse page = dynamoDb.scan(ScanRequest.builder()
                    .tableName(tableName)
                    .projectionExpression(PROJECTION)
                    .expressionAttributeNames(PROJECTION_NAMES)
                    .exclusiveStartKey(startKey)
                    .build());
            page.items().forEach(item -> products.add(toProduct(item)));
            startKey = page.hasLastEvaluatedKey() ? page.lastEvaluatedKey() : null;
        } while (startKey != null);
        return products;
    }

    /**
     * Writes the new price of a decision that changes the price.
     *
     * @return false when the product changed since it was read, so nothing was written
     */
    public boolean updatePrice(PricedProduct product, PricingDecision decision) {
        String decidedAt = decision.decidedAt().toString();
        try {
            dynamoDb.updateItem(UpdateItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of("productId", AttributeValue.fromS(product.productId())))
                    .updateExpression("SET #currentPrice = :newPrice, #priceUpdatedAt = :decidedAt, "
                            + "#lastPriceChangeAt = :decidedAt, #demandScore = :score, #scoreUpdatedAt = :decidedAt, "
                            + "#version = #version + :one")
                    .conditionExpression("#version = :expectedVersion")
                    .expressionAttributeNames(Map.of(
                            "#currentPrice", "currentPrice",
                            "#priceUpdatedAt", "priceUpdatedAt",
                            "#lastPriceChangeAt", "lastPriceChangeAt",
                            "#demandScore", "demandScore",
                            "#scoreUpdatedAt", "scoreUpdatedAt",
                            "#version", "version"))
                    .expressionAttributeValues(Map.of(
                            ":newPrice", AttributeValue.fromN(decision.newPrice().toPlainString()),
                            ":decidedAt", AttributeValue.fromS(decidedAt),
                            ":score", AttributeValue.fromN(Long.toString(decision.demandScore())),
                            ":one", AttributeValue.fromN("1"),
                            ":expectedVersion", AttributeValue.fromN(Long.toString(product.version()))))
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    /**
     * Writes the demand score of a decision that keeps the price.
     *
     * <p>No version check and no version increment: the score is a reading that every run
     * overwrites, not part of the state the price is decided from. Bumping the version here
     * would make a stock update and a score write conflict for no reason. The condition only
     * keeps the write from creating a half item when the product was deleted during the run.
     *
     * @return false when the product no longer exists
     */
    public boolean updateScore(PricedProduct product, PricingDecision decision) {
        try {
            dynamoDb.updateItem(UpdateItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of("productId", AttributeValue.fromS(product.productId())))
                    .updateExpression("SET #demandScore = :score, #scoreUpdatedAt = :decidedAt")
                    .conditionExpression("attribute_exists(#productId)")
                    .expressionAttributeNames(Map.of(
                            "#productId", "productId",
                            "#demandScore", "demandScore",
                            "#scoreUpdatedAt", "scoreUpdatedAt"))
                    .expressionAttributeValues(Map.of(
                            ":score", AttributeValue.fromN(Long.toString(decision.demandScore())),
                            ":decidedAt", AttributeValue.fromS(decision.decidedAt().toString())))
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    static PricedProduct toProduct(Map<String, AttributeValue> item) {
        AttributeValue lastChange = item.get("lastPriceChangeAt");
        AttributeValue demandScore = item.get("demandScore");
        ProductPricingState state = new ProductPricingState(
                item.get("productId").s(),
                price(item.get("basePrice")),
                price(item.get("currentPrice")),
                Integer.parseInt(item.get("stock").n()),
                Long.parseLong(item.get("baselineDemand").n()),
                lastChange == null ? null : Instant.parse(lastChange.s()));
        return new PricedProduct(state, Long.parseLong(item.get("version").n()),
                demandScore == null ? null : Long.valueOf(demandScore.n()));
    }

    /**
     * DynamoDB keeps numbers without trailing zeros, so a seeded 119.00 comes back as 119.
     * Prices always carry two decimals from here on, also in events and reasons.
     */
    private static BigDecimal price(AttributeValue value) {
        return new BigDecimal(value.n()).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
    }
}