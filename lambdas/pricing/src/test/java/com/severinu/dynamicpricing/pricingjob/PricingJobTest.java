package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.DemandCounts;
import com.severinu.dynamicpricing.pricing.PricingEngine;
import com.severinu.dynamicpricing.pricing.PricingRules;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughputExceededException;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kinesis.model.PutRecordRequest;
import software.amazon.awssdk.services.kinesis.model.PutRecordResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class PricingJobTest {

    private static final Instant NOW = Instant.parse("2026-12-10T14:00:30.123456789Z");

    private final DynamoDbClient dynamoDb = mock(DynamoDbClient.class);
    private final KinesisClient kinesis = mock(KinesisClient.class);
    private final PricingJob job = new PricingJob(
            new ProductCatalog(dynamoDb, "products", "price-history"),
            new DemandReader(dynamoDb, "demand"),
            new PricingEngine(PricingRules.defaults()),
            new PriceChangePublisher(kinesis, "events"),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void raisesPriceOfProductInDemandAndPublishesTheChange() {
        givenProducts(product("p-001", "100", 50, 50, 3));
        givenDemand("p-001", minute(40, 10, 0), minute(20, 0, 1));
        givenUpdatesSucceed();
        given(kinesis.putRecord(any(PutRecordRequest.class))).willReturn(PutRecordResponse.builder().build());

        PricingRunSummary summary = job.run();

        assertThat(summary.raised()).isEqualTo(1);
        assertThat(summary.failed()).isFalse();

        Update update = capturedPriceUpdate();
        assertThat(update.tableName()).isEqualTo("products");
        assertThat(update.key().get("productId").s()).isEqualTo("p-001");
        assertThat(update.conditionExpression()).isEqualTo("#version = :expectedVersion");
        assertThat(update.expressionAttributeNames()).containsEntry("#version", "version");
        assertThat(update.expressionAttributeValues().get(":expectedVersion").n()).isEqualTo("3");
        assertThat(update.expressionAttributeValues().get(":newPrice").n()).isEqualTo("105.00");
        assertThat(update.expressionAttributeValues().get(":decidedAt").s()).isEqualTo("2026-12-10T14:00:30.123Z");
        assertThat(update.updateExpression()).contains("#demandScore = :score", "#scoreUpdatedAt = :decidedAt");
        assertThat(update.expressionAttributeValues().get(":score").n()).isEqualTo("100");
        assertThat(summary.scoresUpdated()).isEqualTo(1);

        ArgumentCaptor<PutRecordRequest> put = ArgumentCaptor.forClass(PutRecordRequest.class);
        verify(kinesis).putRecord(put.capture());
        assertThat(put.getValue().streamName()).isEqualTo("events");
        assertThat(put.getValue().partitionKey()).isEqualTo("p-001");
        JsonNode event = JsonMapper.builder().build().readTree(put.getValue().data().asUtf8String());
        assertThat(event.path("type").asString()).isEqualTo("price_changed");
        assertThat(event.path("previousPrice").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(event.path("newPrice").decimalValue()).isEqualByComparingTo("105.00");
        assertThat(event.path("targetPrice").decimalValue()).isEqualByComparingTo("110.00");
        assertThat(event.path("demandScore").asLong()).isEqualTo(100);
        assertThat(event.path("productVersion").asLong()).isEqualTo(4);
        assertThat(event.path("decidedAt").asString()).isEqualTo("2026-12-10T14:00:30.123Z");
        assertThat(put.getValue().data().asUtf8String()).contains("\"previousPrice\":100.00,").endsWith("}\n");
        assertThat(event.path("reason").asString()).contains("price raised from 100.00 to 105.00");
    }

    @Test
    void holdsARiseOnDemandWithoutOrdersAndStillStoresTheScore() {
        givenProducts(product("p-001", "100.00", 50, 50, 3));
        givenDemand("p-001", minute(250, 10, 0), minute(20, 0, 0));

        PricingRunSummary summary = job.run();

        assertThat(summary.heldAnomalies()).isEqualTo(1);
        assertThat(summary.raised()).isZero();
        assertThat(summary.failed()).isFalse();
        assertThat(summary.scoresUpdated()).isEqualTo(1);
        ArgumentCaptor<UpdateItemRequest> update = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDb).updateItem(update.capture());
        assertThat(update.getValue().updateExpression()).doesNotContain("currentPrice");
        assertThat(update.getValue().expressionAttributeValues().get(":score").n()).isEqualTo("300");
        verify(kinesis, never()).putRecord(any(PutRecordRequest.class));
        verify(dynamoDb, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void reportsTheBusiestProductOfTheMinuteBeforeLast() {
        givenProducts(product("p-001", "100.00", 50, 50, 1), product("p-002", "100.00", 50, 50, 1));
        givenDemand("p-001", minuteAt("2026-12-10T13:58", 50, 0, 0));
        givenDemand("p-002", minuteAt("2026-12-10T13:58", 70, 5, 1), minuteAt("2026-12-10T13:59", 400, 0, 0));

        PricingRunSummary summary = job.run();

        assertThat(summary.maxEventsPerProductPerMinute()).isEqualTo(76);
        assertThat(summary.busiestProductId()).isEqualTo("p-002");
    }

    @Test
    void reportsNoBusiestProductWithoutEvents() {
        givenProducts(product("p-001", "100.00", 50, 50, 1));
        givenDemand("p-001", minute(50, 0, 0));

        PricingRunSummary summary = job.run();

        assertThat(summary.maxEventsPerProductPerMinute()).isZero();
        assertThat(summary.busiestProductId()).isNull();
    }

    @Test
    void lowersPriceWhenDemandIsGone() {
        givenProducts(product("p-002", "120.00", 50, 50, 7));
        givenDemand("p-002");
        givenUpdatesSucceed();
        given(kinesis.putRecord(any(PutRecordRequest.class))).willReturn(PutRecordResponse.builder().build());

        PricingRunSummary summary = job.run();

        assertThat(summary.lowered()).isEqualTo(1);
        assertThat(capturedPriceUpdate().expressionAttributeValues().get(":newPrice").n()).isEqualTo("114.00");
    }

    @Test
    void sameEventIdForTheSameChange() {
        var decision = new PricingEngine(PricingRules.defaults()).decide(
                ProductCatalog.toProduct(product("p-001", "100.00", 50, 50, 3)).state(),
                new DemandCounts(50, 0, 5), NOW);

        assertThat(PriceChangedEvent.from(decision, 4).eventId())
                .isEqualTo(PriceChangedEvent.from(decision, 4).eventId())
                .isNotEqualTo(PriceChangedEvent.from(decision, 5).eventId());
    }

    @Test
    void countsDecisionsThatDoNotChangeThePrice() {
        Map<String, AttributeValue> inCooldown = product("p-003", "100.00", 50, 50, 1);
        inCooldown.put("lastPriceChangeAt", AttributeValue.fromS("2026-12-10T13:55:00Z"));
        givenProducts(
                product("p-001", "100.00", 50, 50, 1),
                product("p-002", "100.00", 0, 50, 1),
                inCooldown,
                product("p-004", "100.00", 50, 0, 1));
        givenDemand("p-001", minute(50, 0, 0));
        givenDemand("p-002", minute(250, 0, 25));
        givenDemand("p-003", minute(250, 0, 25));
        givenDemand("p-004", minute(250, 0, 25));

        PricingRunSummary summary = job.run();

        assertThat(summary.products()).isEqualTo(4);
        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(summary.notPriced()).isEqualTo(2);
        assertThat(summary.cooldown()).isEqualTo(1);
        assertThat(summary.scoresUpdated()).isEqualTo(4);
        ArgumentCaptor<UpdateItemRequest> updates = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDb, times(4)).updateItem(updates.capture());
        assertThat(updates.getAllValues())
                .allSatisfy(update -> assertThat(update.updateExpression()).doesNotContain("currentPrice"));
        verify(kinesis, never()).putRecord(any(PutRecordRequest.class));
        verify(dynamoDb, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void recordsThePriceChangeInTheHistoryInTheSameTransaction() {
        givenProducts(product("p-001", "100", 50, 50, 3));
        givenDemand("p-001", minute(40, 10, 0), minute(20, 0, 1));
        givenUpdatesSucceed();
        given(kinesis.putRecord(any(PutRecordRequest.class))).willReturn(PutRecordResponse.builder().build());

        job.run();

        TransactWriteItemsRequest transaction = capturedTransaction();
        assertThat(transaction.transactItems()).hasSize(2);
        Put history = transaction.transactItems().get(1).put();
        assertThat(history.tableName()).isEqualTo("price-history");
        assertThat(history.item())
                .containsEntry("productId", AttributeValue.fromS("p-001"))
                .containsEntry("changedAt", AttributeValue.fromS("2026-12-10T14:00:30.123Z"))
                .containsEntry("previousPrice", AttributeValue.fromN("100.00"))
                .containsEntry("newPrice", AttributeValue.fromN("105.00"))
                .containsEntry("targetPrice", AttributeValue.fromN("110.00"))
                .containsEntry("demandScore", AttributeValue.fromN("100"))
                .containsEntry("outcome", AttributeValue.fromS("PRICE_RAISED"))
                .containsEntry("productVersion", AttributeValue.fromN("4"))
                .containsEntry("expiresAt", AttributeValue.fromN(Long.toString(
                        Instant.parse("2026-12-17T14:00:30Z").getEpochSecond())));
        assertThat(history.item().get("reason").s()).contains("price raised from 100.00 to 105.00");
    }

    @Test
    void keepsThreeDecimalsInTheHistoryKeySoItSortsAsText() {
        var decision = new PricingEngine(PricingRules.defaults()).decide(
                ProductCatalog.toProduct(product("p-001", "100.00", 50, 50, 3)).state(),
                new DemandCounts(50, 0, 5), Instant.parse("2026-12-10T14:00:30Z"));

        assertThat(PriceHistoryItem.from(decision, 4).get("changedAt").s()).isEqualTo("2026-12-10T14:00:30.000Z");
    }

    @Test
    void storesChangedScoreWithoutTouchingPriceOrVersion() {
        Map<String, AttributeValue> item = product("p-001", "100.00", 50, 50, 3);
        item.put("demandScore", AttributeValue.fromN("20"));
        givenProducts(item);
        givenDemand("p-001", minute(50, 0, 0));
        givenUpdatesSucceed();

        PricingRunSummary summary = job.run();

        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(summary.scoresUpdated()).isEqualTo(1);
        UpdateItemRequest update = capturedUpdate();
        assertThat(update.updateExpression()).isEqualTo("SET #demandScore = :score, #scoreUpdatedAt = :decidedAt");
        assertThat(update.conditionExpression()).isEqualTo("attribute_exists(#productId)");
        assertThat(update.expressionAttributeValues().get(":score").n()).isEqualTo("50");
        assertThat(update.expressionAttributeValues().get(":decidedAt").s()).isEqualTo("2026-12-10T14:00:30.123Z");
        verify(kinesis, never()).putRecord(any(PutRecordRequest.class));
    }

    @Test
    void skipsTheWriteWhenTheScoreDidNotChange() {
        Map<String, AttributeValue> item = product("p-001", "100.00", 50, 50, 3);
        item.put("demandScore", AttributeValue.fromN("50"));
        givenProducts(item);
        givenDemand("p-001", minute(50, 0, 0));

        PricingRunSummary summary = job.run();

        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(summary.scoresUpdated()).isZero();
        verify(dynamoDb, never()).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void doesNotCountTheScoreOfAProductDeletedDuringTheRun() {
        givenProducts(product("p-001", "100.00", 50, 50, 3));
        givenDemand("p-001", minute(50, 0, 0));
        given(dynamoDb.updateItem(any(UpdateItemRequest.class)))
                .willThrow(ConditionalCheckFailedException.builder().message("no such product").build());

        PricingRunSummary summary = job.run();

        assertThat(summary.scoresUpdated()).isZero();
        assertThat(summary.failed()).isFalse();
    }

    @Test
    void doesNotPublishWhenTheProductChangedDuringTheRun() {
        givenProducts(product("p-001", "100.00", 50, 50, 3));
        givenDemand("p-001", minute(100, 0, 10));
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class))).willThrow(canceled("ConditionalCheckFailed"));

        PricingRunSummary summary = job.run();

        assertThat(summary.conflicts()).isEqualTo(1);
        assertThat(summary.raised()).isZero();
        assertThat(summary.scoresUpdated()).isZero();
        assertThat(summary.failed()).isFalse();
        verify(kinesis, never()).putRecord(any(PutRecordRequest.class));
    }

    @Test
    void countsATransactionCanceledForAnotherReasonAsAnError() {
        givenProducts(product("p-001", "100.00", 50, 50, 3));
        givenDemand("p-001", minute(100, 0, 10));
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class))).willThrow(canceled("ThrottlingError"));

        PricingRunSummary summary = job.run();

        assertThat(summary.errors()).isEqualTo(1);
        assertThat(summary.conflicts()).isZero();
        assertThat(summary.failed()).isTrue();
        verify(kinesis, never()).putRecord(any(PutRecordRequest.class));
    }

    @Test
    void reportsChangeThatCouldNotBePublished() {
        givenProducts(product("p-001", "100.00", 50, 50, 3));
        givenDemand("p-001", minute(100, 0, 10));
        givenUpdatesSucceed();
        given(kinesis.putRecord(any(PutRecordRequest.class))).willThrow(
                software.amazon.awssdk.services.kinesis.model.ProvisionedThroughputExceededException.builder()
                        .message("slow down").build());

        PricingRunSummary summary = job.run();

        assertThat(summary.raised()).isEqualTo(1);
        assertThat(summary.unpublished()).isEqualTo(1);
        assertThat(summary.failed()).isTrue();
    }

    @Test
    void continuesWithTheNextProductAfterAnAwsError() {
        givenProducts(product("p-001", "100.00", 50, 50, 1), product("p-002", "100.00", 50, 50, 1));
        given(dynamoDb.query(argThat((QueryRequest request) -> isFor(request, "p-001"))))
                .willThrow(ProvisionedThroughputExceededException.builder().message("slow down").build());
        givenDemand("p-002", minute(100, 0, 10));
        givenUpdatesSucceed();
        given(kinesis.putRecord(any(PutRecordRequest.class))).willReturn(PutRecordResponse.builder().build());

        PricingRunSummary summary = job.run();

        assertThat(summary.errors()).isEqualTo(1);
        assertThat(summary.raised()).isEqualTo(1);
        assertThat(summary.failed()).isTrue();
    }

    @SafeVarargs
    private void givenProducts(Map<String, AttributeValue>... items) {
        given(dynamoDb.scan(any(ScanRequest.class))).willReturn(ScanResponse.builder().items(items).build());
    }

    @SafeVarargs
    private void givenDemand(String productId, Map<String, AttributeValue>... minutes) {
        given(dynamoDb.query(argThat((QueryRequest request) -> isFor(request, productId))))
                .willReturn(QueryResponse.builder().items(minutes).build());
    }

    private void givenUpdatesSucceed() {
        given(dynamoDb.updateItem(any(UpdateItemRequest.class))).willReturn(UpdateItemResponse.builder().build());
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());
    }

    private TransactWriteItemsRequest capturedTransaction() {
        ArgumentCaptor<TransactWriteItemsRequest> captor = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDb).transactWriteItems(captor.capture());
        return captor.getValue();
    }

    private Update capturedPriceUpdate() {
        return capturedTransaction().transactItems().getFirst().update();
    }

    private static TransactionCanceledException canceled(String productReason) {
        return TransactionCanceledException.builder()
                .message("Transaction cancelled")
                .cancellationReasons(
                        CancellationReason.builder().code(productReason).build(),
                        CancellationReason.builder().code("None").build())
                .build();
    }

    private UpdateItemRequest capturedUpdate() {
        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDb).updateItem(captor.capture());
        return captor.getValue();
    }

    private static boolean isFor(QueryRequest request, String productId) {
        return request != null && productId.equals(request.expressionAttributeValues().get(":productId").s());
    }

    static Map<String, AttributeValue> product(String productId, String currentPrice, int stock, long baselineDemand,
                                               long version) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("productId", AttributeValue.fromS(productId));
        item.put("basePrice", AttributeValue.fromN("100.00"));
        item.put("currentPrice", AttributeValue.fromN(currentPrice));
        item.put("stock", AttributeValue.fromN(Integer.toString(stock)));
        item.put("baselineDemand", AttributeValue.fromN(Long.toString(baselineDemand)));
        item.put("version", AttributeValue.fromN(Long.toString(version)));
        return item;
    }

    static Map<String, AttributeValue> minuteAt(String minute, long views, long carts, long orders) {
        Map<String, AttributeValue> item = new HashMap<>(minute(views, carts, orders));
        item.put("minute", AttributeValue.fromS(minute));
        return item;
    }

    static Map<String, AttributeValue> minute(long views, long carts, long orders) {
        return Map.of(
                "views", AttributeValue.fromN(Long.toString(views)),
                "carts", AttributeValue.fromN(Long.toString(carts)),
                "orders", AttributeValue.fromN(Long.toString(orders)));
    }
}
