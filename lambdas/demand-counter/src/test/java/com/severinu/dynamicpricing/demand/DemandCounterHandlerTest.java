package com.severinu.dynamicpricing.demand;

import com.amazonaws.services.lambda.runtime.events.KinesisEvent;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughputExceededException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class DemandCounterHandlerTest {

    private static final Instant NOW = Instant.parse("2026-12-09T17:30:00Z");

    private final DynamoDbClient dynamoDb = mock(DynamoDbClient.class);
    private final DemandCounterHandler handler = new DemandCounterHandler(
            new DemandCounter(dynamoDb, "demand", "processed-events", Clock.fixed(NOW, ZoneOffset.UTC)));

    @Test
    void theBatchSpanCarriesTheCounts() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        DemandCounterHandler traced = new DemandCounterHandler(
                new DemandCounter(dynamoDb, "demand", "processed-events", Clock.fixed(NOW, ZoneOffset.UTC)),
                Tracing.exportingTo(spans, "np-demand-counter"));

        traced.handleRequest(batch(
                record("1", event("view", "p-001", "2026-12-09T17:29:41Z")),
                record("2", "not json")), null);

        var attributes = spans.getFinishedSpanItems().getFirst().getAttributes();
        assertThat(attributes.get(AttributeKey.longKey("batch.records"))).isEqualTo(2);
        assertThat(attributes.get(AttributeKey.longKey("batch.counted"))).isEqualTo(1);
        assertThat(attributes.get(AttributeKey.longKey("batch.skipped"))).isEqualTo(1);
    }

    @Test
    void anEventFromATracedRequestIsCountedInThatRequestsTrace() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        DemandCounterHandler traced = new DemandCounterHandler(
                new DemandCounter(dynamoDb, "demand", "processed-events", Clock.fixed(NOW, ZoneOffset.UTC)),
                Tracing.exportingTo(spans, "np-demand-counter"));
        String fromTracedRequest = event("view", "p-001", "2026-12-09T17:29:41Z")
                .replace("}", ",\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-03\"}");

        traced.handleRequest(batch(
                record("1", fromTracedRequest),
                record("2", event("view", "p-002", "2026-12-09T17:29:41Z"))), null);

        var finished = spans.getFinishedSpanItems();
        assertThat(finished).extracting(span -> span.getName()).containsExactly("np-demand-counter", "np-demand-counter");
        var countEvent = finished.getFirst();
        assertThat(countEvent.getKind()).isEqualTo(SpanKind.CONSUMER);
        assertThat(countEvent.getTraceId()).isEqualTo("0af7651916cd43dd8448eb211c80319c");
        assertThat(countEvent.getParentSpanId()).isEqualTo("b7ad6b7169203331");
        assertThat(countEvent.getLinks()).singleElement()
                .satisfies(link -> assertThat(link.getSpanContext().getSpanId()).isEqualTo(finished.get(1).getSpanId()));
    }

    @Test
    void countsEventInTheMinuteItWasReceived() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());

        StreamsEventResponse response = handler.handleRequest(
                batch(record("1", event("cart", "p-007", "2026-12-09T17:29:41.5Z"))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        var transaction = capturedTransactions(1)[0].transactItems();
        assertThat(transaction).hasSize(3);
        var put = transaction.get(0).put();
        var update = transaction.get(2).update();

        assertThat(put.tableName()).isEqualTo("processed-events");
        assertThat(put.conditionExpression()).isEqualTo("attribute_not_exists(eventId)");
        assertThat(put.item().get("expiresAt").n())
                .isEqualTo(Long.toString(NOW.plus(DemandCounter.PROCESSED_EVENT_RETENTION).getEpochSecond()));

        assertThat(update.tableName()).isEqualTo("demand");
        assertThat(update.key().get("productId").s()).isEqualTo("p-007");
        assertThat(update.key().get("minute").s()).isEqualTo("2026-12-09T17:29");
        assertThat(update.expressionAttributeNames()).containsEntry("#counter", "carts");
        assertThat(update.expressionAttributeValues().get(":expiresAt").n())
                .isEqualTo(Long.toString(Instant.parse("2026-12-09T19:29:00Z").getEpochSecond()));
    }

    @Test
    void aViewOrCartAlsoPutsASessionMarkerForItsWindow() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());

        handler.handleRequest(batch(record("1", event("view", "p-007", "2026-12-09T17:29:41.5Z"))), null);

        var marker = capturedTransactions(1)[0].transactItems().get(1).put();
        assertThat(marker.tableName()).isEqualTo("processed-events");
        assertThat(marker.conditionExpression()).isEqualTo("attribute_not_exists(eventId)");
        assertThat(marker.item().get("eventId").s()).isEqualTo("session#s-1#p-007#views#2026-12-09T17:15");
        assertThat(marker.item().get("productId").s()).isEqualTo("p-007");
        assertThat(marker.item().get("expiresAt").n())
                .isEqualTo(Long.toString(Instant.parse("2026-12-09T17:45:00Z").getEpochSecond()));
    }

    @ParameterizedTest
    @CsvSource({
            "2026-12-09T17:00:00Z, 2026-12-09T17:00",
            "2026-12-09T17:14:59.999Z, 2026-12-09T17:00",
            "2026-12-09T17:15:00Z, 2026-12-09T17:15",
            "2026-12-09T23:59:59Z, 2026-12-09T23:45"})
    void sessionWindowsStartEveryQuarterHour(String receivedAt, String window) {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());

        handler.handleRequest(batch(record("1", event("cart", "p-001", receivedAt))), null);

        assertThat(capturedTransactions(1)[0].transactItems().get(1).put().item().get("eventId").s())
                .isEqualTo("session#s-1#p-001#carts#" + window);
    }

    @Test
    void anOrderAlwaysCountsSoItHasNoSessionMarker() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());

        handler.handleRequest(batch(record("1", event("order", "p-001", "2026-12-09T17:29:00Z"))), null);

        var transaction = capturedTransactions(1)[0].transactItems();
        assertThat(transaction).hasSize(2);
        assertThat(transaction.get(0).put().item().get("eventId").s()).doesNotStartWith("session#");
        assertThat(transaction.get(1).update().expressionAttributeNames()).containsEntry("#counter", "orders");
    }

    @Test
    void aRepeatSessionSignalIsSkippedAndCountedInTheBatchSpan() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build())
                .willThrow(TransactionCanceledException.builder()
                        .cancellationReasons(
                                CancellationReason.builder().code("None").build(),
                                CancellationReason.builder().code("ConditionalCheckFailed").build(),
                                CancellationReason.builder().code("None").build())
                        .build());
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        DemandCounterHandler traced = new DemandCounterHandler(
                new DemandCounter(dynamoDb, "demand", "processed-events", Clock.fixed(NOW, ZoneOffset.UTC)),
                Tracing.exportingTo(spans, "np-demand-counter"));

        StreamsEventResponse response = traced.handleRequest(batch(
                record("1", event("view", "p-001", "2026-12-09T17:29:00Z")),
                record("2", event("view", "p-001", "2026-12-09T17:29:30Z"))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        var attributes = spans.getFinishedSpanItems().getFirst().getAttributes();
        assertThat(attributes.get(AttributeKey.longKey("batch.counted"))).isEqualTo(1);
        assertThat(attributes.get(AttributeKey.longKey("batch.repeat_session_signals"))).isEqualTo(1);
        assertThat(attributes.get(AttributeKey.longKey("batch.failed"))).isZero();
    }

    @Test
    void aCancellationForAnotherReasonFailsTheBatchFromThatRecord() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willThrow(TransactionCanceledException.builder()
                        .cancellationReasons(
                                CancellationReason.builder().code("None").build(),
                                CancellationReason.builder().code("TransactionConflict").build(),
                                CancellationReason.builder().code("None").build())
                        .build());

        StreamsEventResponse response = handler.handleRequest(
                batch(record("7", event("view", "p-001", "2026-12-09T17:29:00Z"))), null);

        assertThat(response.getBatchItemFailures())
                .singleElement()
                .satisfies(failure -> assertThat(failure.getItemIdentifier()).isEqualTo("7"));
    }

    @Test
    void anOrderWhoseOnlyOtherConditionFailsIsNotTakenForARepeat() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willThrow(TransactionCanceledException.builder()
                        .cancellationReasons(
                                CancellationReason.builder().code("None").build(),
                                CancellationReason.builder().code("ConditionalCheckFailed").build())
                        .build());

        StreamsEventResponse response = handler.handleRequest(
                batch(record("3", event("order", "p-001", "2026-12-09T17:29:00Z"))), null);

        assertThat(response.getBatchItemFailures())
                .singleElement()
                .satisfies(failure -> assertThat(failure.getItemIdentifier()).isEqualTo("3"));
    }

    @Test
    void anEventWithoutASessionIsSkippedAsInvalid() {
        StreamsEventResponse response = handler.handleRequest(batch(record("1", """
                {"schemaVersion":1,"eventId":"%s","type":"view","productId":"p-001",\
                "occurredAt":"2026-12-09T17:28:59Z","receivedAt":"2026-12-09T17:29:00Z"}
                """.formatted(UUID.randomUUID()))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        verify(dynamoDb, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void skipsDuplicateEventWithoutFailingTheBatch() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willThrow(TransactionCanceledException.builder()
                        .cancellationReasons(
                                CancellationReason.builder().code("ConditionalCheckFailed").build(),
                                CancellationReason.builder().code("None").build())
                        .build());

        StreamsEventResponse response = handler.handleRequest(
                batch(record("1", event("view", "p-001", "2026-12-09T17:29:00Z"))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
    }

    @Test
    void skipsPoisonPillsAndCountsTheRest() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", "not json at all"),
                record("5", "42"),
                record("2", event("wishlist", "p-001", "2026-12-09T17:29:00Z")),
                record("3", "{\"type\": \"view\", \"productId\": \"p-001\"}"),
                record("4", event("order", "p-001", "2026-12-09T17:29:00Z"))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        var transactions = capturedTransactions(1);
        assertThat(transactions[0].transactItems().getLast().update().expressionAttributeNames())
                .containsEntry("#counter", "orders");
    }

    @Test
    void ignoresPriceChangedEventsOfThePricingFunction() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build());

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", """
                        {"schemaVersion":1,"eventId":"%s","type":"price_changed","productId":"p-001",\
                        "previousPrice":199.99,"newPrice":209.99,"decidedAt":"2026-12-09T17:29:00Z"}
                        """.formatted(UUID.randomUUID())),
                record("2", event("view", "p-001", "2026-12-09T17:29:00Z"))), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        assertThat(capturedTransactions(1)[0].transactItems().getLast().update().expressionAttributeNames())
                .containsEntry("#counter", "views");
    }

    @Test
    void reportsFailedRecordAndStopsTheBatch() {
        given(dynamoDb.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .willReturn(TransactWriteItemsResponse.builder().build())
                .willThrow(ProvisionedThroughputExceededException.builder().message("slow down").build());

        StreamsEventResponse response = handler.handleRequest(batch(
                record("1", event("view", "p-001", "2026-12-09T17:29:00Z")),
                record("2", event("view", "p-002", "2026-12-09T17:29:00Z")),
                record("3", event("view", "p-003", "2026-12-09T17:29:00Z"))), null);

        assertThat(response.getBatchItemFailures())
                .singleElement()
                .satisfies(failure -> assertThat(failure.getItemIdentifier()).isEqualTo("2"));
        verify(dynamoDb, times(2)).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void emptyBatchDoesNothing() {
        StreamsEventResponse response = handler.handleRequest(batch(), null);

        assertThat(response.getBatchItemFailures()).isNullOrEmpty();
        verify(dynamoDb, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    private TransactWriteItemsRequest[] capturedTransactions(int expectedCalls) {
        ArgumentCaptor<TransactWriteItemsRequest> captor = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDb, times(expectedCalls)).transactWriteItems(captor.capture());
        return captor.getAllValues().toArray(TransactWriteItemsRequest[]::new);
    }

    private static String event(String type, String productId, String receivedAt) {
        return """
                {"schemaVersion":1,"eventId":"%s","type":"%s","productId":"%s","sessionId":"s-1",\
                "occurredAt":"2026-12-09T17:28:59Z","receivedAt":"%s"}
                """.formatted(UUID.randomUUID(), type, productId, receivedAt);
    }

    private static KinesisEvent.KinesisEventRecord record(String sequenceNumber, String data) {
        KinesisEvent.Record kinesis = new KinesisEvent.Record();
        kinesis.setSequenceNumber(sequenceNumber);
        kinesis.setPartitionKey("p-001");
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