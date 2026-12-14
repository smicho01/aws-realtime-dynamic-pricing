package com.severinu.dynamicpricing.demand;

import com.amazonaws.services.lambda.runtime.events.KinesisEvent;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The handler against real DynamoDB transactions: what the conditional puts and the counter
 * update really do, which the unit tests can only assume with a mocked client.
 *
 * <p>Every test uses its own product id, so the tests share the tables without seeing each
 * other's counters. The dead-letter queue is not in this test: after the retries, the event
 * source mapping sends a batch there when the handler keeps reporting it as failed, and these
 * tests check that report.
 */
class DemandCountingIT {

    private static final Instant RECEIVED_AT = Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(17);
    private static final String MINUTE = RECEIVED_AT.toString().substring(0, 16);

    private final DemandCounterHandler handler = new DemandCounterHandler(new DemandCounter(
            LocalDynamoDb.client(), LocalDynamoDb.DEMAND_TABLE, LocalDynamoDb.PROCESSED_EVENTS_TABLE, Clock.systemUTC()));

    @Test
    void countsEveryTypeInTheMinuteTheApiReceivedIt() {
        String productId = newProductId();

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "view", productId)),
                record("2", event(UUID.randomUUID(), "view", productId)),
                record("3", event(UUID.randomUUID(), "cart", productId)),
                record("4", event(UUID.randomUUID(), "order", productId))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        Map<String, AttributeValue> counters = demandItem(productId);
        assertThat(counters.get("views").n()).isEqualTo("2");
        assertThat(counters.get("carts").n()).isEqualTo("1");
        assertThat(counters.get("orders").n()).isEqualTo("1");
        assertThat(Long.parseLong(counters.get("expiresAt").n())).isEqualTo(
                RECEIVED_AT.truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofHours(2)).getEpochSecond());
    }

    @Test
    void viewsAndCartsOfOneSessionCountOncePerProductAndWindow() {
        String productId = newProductId();
        String otherProductId = newProductId();

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "view", productId, "s-bot", RECEIVED_AT)),
                record("2", event(UUID.randomUUID(), "view", productId, "s-bot", RECEIVED_AT)),
                record("3", event(UUID.randomUUID(), "view", productId, "s-bot", RECEIVED_AT.plusSeconds(30))),
                record("4", event(UUID.randomUUID(), "cart", productId, "s-bot", RECEIVED_AT)),
                record("5", event(UUID.randomUUID(), "cart", productId, "s-bot", RECEIVED_AT)),
                record("6", event(UUID.randomUUID(), "view", otherProductId, "s-bot", RECEIVED_AT))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        assertThat(demandItem(productId).get("views").n()).isEqualTo("1");
        assertThat(demandItem(productId).get("carts").n()).isEqualTo("1");
        assertThat(demandItem(otherProductId).get("views").n()).isEqualTo("1");
    }

    @Test
    void differentSessionsEachCount() {
        String productId = newProductId();

        handler.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "view", productId, "s-a", RECEIVED_AT)),
                record("2", event(UUID.randomUUID(), "view", productId, "s-b", RECEIVED_AT)),
                record("3", event(UUID.randomUUID(), "view", productId, "s-c", RECEIVED_AT))), null);

        assertThat(demandItem(productId).get("views").n()).isEqualTo("3");
    }

    @Test
    void everyOrderOfOneSessionCounts() {
        String productId = newProductId();

        handler.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "order", productId, "s-buyer", RECEIVED_AT)),
                record("2", event(UUID.randomUUID(), "order", productId, "s-buyer", RECEIVED_AT))), null);

        assertThat(demandItem(productId).get("orders").n()).isEqualTo("2");
    }

    @Test
    void theSameSessionCountsAgainInTheNextWindow() {
        String productId = newProductId();
        Instant nextWindow = RECEIVED_AT.plus(DemandCounter.SESSION_WINDOW);

        handler.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "view", productId, "s-back", RECEIVED_AT)),
                record("2", event(UUID.randomUUID(), "view", productId, "s-back", nextWindow))), null);

        assertThat(demandItem(productId).get("views").n()).isEqualTo("1");
        assertThat(demandItem(productId, nextWindow.toString().substring(0, 16)).get("views").n()).isEqualTo("1");
    }

    @Test
    void theSessionMarkerExpiresThirtyMinutesAfterItsWindowStarts() {
        String productId = newProductId();
        ShopperEventRecord view = new ShopperEventRecord(
                UUID.randomUUID(), EventType.VIEW, productId, "s-ttl", RECEIVED_AT, null);

        handler.handleRequest(batch(record("1", event(view.eventId(), "view", productId, "s-ttl", RECEIVED_AT))), null);

        Map<String, AttributeValue> marker = LocalDynamoDb.client().getItem(request -> request
                .tableName(LocalDynamoDb.PROCESSED_EVENTS_TABLE)
                .key(Map.of("eventId", AttributeValue.fromS(DemandCounter.sessionMarker(view))))
                .consistentRead(true)).item();
        assertThat(Long.parseLong(marker.get("expiresAt").n())).isEqualTo(
                DemandCounter.windowStart(RECEIVED_AT).plus(Duration.ofMinutes(30)).getEpochSecond());
    }

    @Test
    void aRedeliveredBatchIsCountedOnce() {
        String productId = newProductId();
        KinesisEvent batch = batch(
                record("1", event(UUID.randomUUID(), "view", productId)),
                record("2", event(UUID.randomUUID(), "cart", productId)));

        handler.handleRequest(batch, null);
        StreamsEventResponse redelivery = handler.handleRequest(batch, null);

        assertThat(redelivery.getBatchItemFailures()).isNullOrEmpty();
        assertThat(demandItem(productId).get("views").n()).isEqualTo("1");
        assertThat(demandItem(productId).get("carts").n()).isEqualTo("1");
    }

    @Test
    void theSameEventTwiceInOneBatchIsCountedOnce() {
        String productId = newProductId();
        String sameEvent = event(UUID.randomUUID(), "order", productId);

        handler.handleRequest(batch(record("1", sameEvent), record("2", sameEvent)), null);

        assertThat(demandItem(productId).get("orders").n()).isEqualTo("1");
    }

    @Test
    void invalidRecordsAreSkippedSoTheShardKeepsMoving() {
        String productId = newProductId();

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", "not json at all"),
                record("2", "{\"eventId\":\"" + UUID.randomUUID() + "\",\"type\":\"view\"}"),
                record("3", event(UUID.randomUUID(), "wishlist", productId)),
                record("4", "{\"type\":\"price_changed\",\"productId\":\"" + productId + "\"}"),
                record("5", event(UUID.randomUUID(), "view", productId))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        Map<String, AttributeValue> counters = demandItem(productId);
        assertThat(counters.get("views").n()).isEqualTo("1");
        assertThat(counters).doesNotContainKeys("carts", "orders");
    }

    @Test
    void aRecordDynamoDbRejectsIsReportedSoOnlyItAndLaterRecordsAreRetried() {
        String productId = newProductId();
        String keyTooLargeForDynamoDb = "p-" + "x".repeat(3000);

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "view", productId)),
                record("2", event(UUID.randomUUID(), "view", keyTooLargeForDynamoDb)),
                record("3", event(UUID.randomUUID(), "view", productId))), null);

        assertThat(response.getBatchItemFailures())
                .extracting(StreamsEventResponse.BatchItemFailure::getItemIdentifier)
                .containsExactly("2");
        assertThat(demandItem(productId).get("views").n())
                .as("the record before the failure is counted, the one after waits for the retry")
                .isEqualTo("1");
    }

    @Test
    void anUnavailableTableFailsTheBatchFromTheFirstRecord() {
        DemandCounterHandler handlerWithMissingTable = new DemandCounterHandler(new DemandCounter(
                LocalDynamoDb.client(), "missing-demand-table", LocalDynamoDb.PROCESSED_EVENTS_TABLE, Clock.systemUTC()));

        StreamsEventResponse response = handlerWithMissingTable.handleRequest(batch(
                record("1", event(UUID.randomUUID(), "view", newProductId())),
                record("2", event(UUID.randomUUID(), "view", newProductId()))), null);

        assertThat(response.getBatchItemFailures())
                .extracting(StreamsEventResponse.BatchItemFailure::getItemIdentifier)
                .containsExactly("1");
    }

    private static Map<String, AttributeValue> demandItem(String productId) {
        return demandItem(productId, MINUTE);
    }

    private static Map<String, AttributeValue> demandItem(String productId, String minute) {
        return LocalDynamoDb.client().getItem(request -> request
                .tableName(LocalDynamoDb.DEMAND_TABLE)
                .key(Map.of("productId", AttributeValue.fromS(productId), "minute", AttributeValue.fromS(minute)))
                .consistentRead(true)).item();
    }

    private static String newProductId() {
        return "p-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** An event from its own new session, so the once-per-session rule does not apply. */
    private static String event(UUID eventId, String type, String productId) {
        return event(eventId, type, productId, "s-it-" + UUID.randomUUID(), RECEIVED_AT);
    }

    private static String event(UUID eventId, String type, String productId, String sessionId, Instant receivedAt) {
        return """
                {"schemaVersion":1,"eventId":"%s","type":"%s","productId":"%s","sessionId":"%s",\
                "occurredAt":"%s","receivedAt":"%s"}
                """.formatted(eventId, type, productId, sessionId, receivedAt.minusSeconds(1), receivedAt);
    }

    private static KinesisEvent.KinesisEventRecord record(String sequenceNumber, String data) {
        KinesisEvent.Record kinesis = new KinesisEvent.Record();
        kinesis.setSequenceNumber(sequenceNumber);
        kinesis.setPartitionKey("p-it");
        kinesis.setData(ByteBuffer.wrap(data.getBytes(StandardCharsets.UTF_8)));
        KinesisEvent.KinesisEventRecord record = new KinesisEvent.KinesisEventRecord();
        record.setKinesis(kinesis);
        return record;
    }

    private static KinesisEvent batch(KinesisEvent.KinesisEventRecord... records) {
        KinesisEvent event = new KinesisEvent();
        event.setRecords(Arrays.asList(records));
        return event;
    }
}
