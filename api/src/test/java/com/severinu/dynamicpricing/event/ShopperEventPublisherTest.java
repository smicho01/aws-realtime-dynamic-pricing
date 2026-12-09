package com.severinu.dynamicpricing.event;

import com.severinu.dynamicpricing.config.KinesisProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kinesis.model.PutRecordsRequest;
import software.amazon.awssdk.services.kinesis.model.PutRecordsResponse;
import software.amazon.awssdk.services.kinesis.model.PutRecordsResultEntry;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class ShopperEventPublisherTest {

    private final KinesisClient kinesisClient = mock(KinesisClient.class);
    private final ShopperEventPublisher publisher = new ShopperEventPublisher(
            kinesisClient,
            JsonMapper.builder().build(),
            new KinesisProperties("eu-west-2", "test-stream", 3, Duration.ofMillis(1)));

    @Test
    void writesNewlineDelimitedJsonWithProductIdAsPartitionKey() {
        given(kinesisClient.putRecords(any(PutRecordsRequest.class))).willReturn(accepted(1));

        BatchPublishResult result = publisher.publishAll(List.of(record("p-007")));

        assertThat(result).isEqualTo(new BatchPublishResult(1, 1, 0, 0));
        PutRecordsRequest request = capturedRequests(1).getFirst();
        var entry = request.records().getFirst();
        String data = entry.data().asString(StandardCharsets.UTF_8);
        assertThat(request.streamName()).isEqualTo("test-stream");
        assertThat(entry.partitionKey()).isEqualTo("p-007");
        assertThat(data).endsWith("}\n");
        assertThat(data).contains("\"type\":\"view\"", "\"occurredAt\":\"2026-12-09T16:59:58Z\"");
    }

    @Test
    void retriesOnlyRejectedRecords() {
        given(kinesisClient.putRecords(any(PutRecordsRequest.class)))
                .willReturn(PutRecordsResponse.builder()
                        .failedRecordCount(1)
                        .records(ok(), throttled(), ok())
                        .build())
                .willReturn(accepted(1));

        BatchPublishResult result = publisher.publishAll(List.of(record("p-001"), record("p-002"), record("p-003")));

        assertThat(result).isEqualTo(new BatchPublishResult(3, 3, 0, 1));
        List<PutRecordsRequest> requests = capturedRequests(2);
        assertThat(requests.get(1).records()).singleElement()
                .satisfies(entry -> assertThat(entry.partitionKey()).isEqualTo("p-002"));
    }

    @Test
    void reportsRecordsStillRejectedAfterLastRetry() {
        given(kinesisClient.putRecords(any(PutRecordsRequest.class)))
                .willReturn(PutRecordsResponse.builder().failedRecordCount(1).records(throttled()).build());

        BatchPublishResult result = publisher.publishAll(List.of(record("p-001")));

        assertThat(result).isEqualTo(new BatchPublishResult(1, 0, 1, 3));
        capturedRequests(4);
    }

    private List<PutRecordsRequest> capturedRequests(int expectedCalls) {
        ArgumentCaptor<PutRecordsRequest> captor = ArgumentCaptor.forClass(PutRecordsRequest.class);
        verify(kinesisClient, times(expectedCalls)).putRecords(captor.capture());
        return captor.getAllValues();
    }

    private static ShopperEventRecord record(String productId) {
        return new ShopperEventRecord(1, UUID.randomUUID(), EventType.VIEW, productId, "s-1",
                Instant.parse("2026-12-09T16:59:58Z"), Instant.parse("2026-12-09T17:00:00Z"));
    }

    private static PutRecordsResponse accepted(int count) {
        return PutRecordsResponse.builder()
                .failedRecordCount(0)
                .records(java.util.Collections.nCopies(count, ok()))
                .build();
    }

    private static PutRecordsResultEntry ok() {
        return PutRecordsResultEntry.builder().shardId("shardId-000000000000").sequenceNumber("1").build();
    }

    private static PutRecordsResultEntry throttled() {
        return PutRecordsResultEntry.builder().errorCode("ProvisionedThroughputExceededException").build();
    }
}