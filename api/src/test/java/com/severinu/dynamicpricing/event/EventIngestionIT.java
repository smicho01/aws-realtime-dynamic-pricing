package com.severinu.dynamicpricing.event;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.severinu.dynamicpricing.support.ApiIntegrationTest;
import com.severinu.dynamicpricing.support.LocalAws;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.kinesis.model.Record;
import software.amazon.awssdk.services.kinesis.model.ShardIteratorType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.severinu.dynamicpricing.support.TestTokenIssuer.EVENTS_WRITE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Behaviour in: events sent to the API end up in a real Kinesis stream, one JSON line per event,
 * partitioned by product and valid against the published schema that every consumer relies on.
 */
class EventIngestionIT extends ApiIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path SCHEMA = Path.of("../docs/api/events/shopper-event.v1.schema.json");

    @Test
    void acceptedEventsAreInTheStreamPartitionedByProduct() {
        UUID viewId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String batch = "[" + event(viewId, "view", "p-001") + "," + event(orderId, "order", "p-002") + "]";

        HttpResponse<String> response = post("/events", TOKENS.accessToken(EVENTS_WRITE), batch);

        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(JSON.readTree(response.body()).path("succeeded").asInt()).isEqualTo(2);

        List<Record> records = awaitRecords(Set.of(viewId, orderId));
        assertThat(records).extracting(Record::partitionKey).containsExactlyInAnyOrder("p-001", "p-002");

        Schema schema = loadSchema();
        for (Record record : records) {
            String line = record.data().asUtf8String();
            assertThat(line).endsWith("\n");
            assertThat(schema.validate(line.strip(), InputFormat.JSON)).isEmpty();
            JsonNode stored = JSON.readTree(line);
            assertThat(stored.path("schemaVersion").asInt()).isEqualTo(1);
            assertThat(stored.path("receivedAt").asString()).isNotBlank();
        }
    }

    @Test
    void sendingTheSameEventAgainKeepsItsId() {
        UUID eventId = UUID.randomUUID();
        String batch = "[" + event(eventId, "cart", "p-003") + "]";

        assertThat(post("/events", TOKENS.accessToken(EVENTS_WRITE), batch).statusCode()).isEqualTo(202);
        assertThat(post("/events", TOKENS.accessToken(EVENTS_WRITE), batch).statusCode()).isEqualTo(202);

        assertThat(awaitRecords(Set.of(eventId), 2)).as("both copies carry the id the consumer deduplicates on")
                .hasSize(2);
    }

    @Test
    void anInvalidBatchPublishesNothing() {
        UUID validId = UUID.randomUUID();
        String batch = "[" + event(validId, "view", "p-001") + "," + event(UUID.randomUUID(), "view", "") + "]";

        HttpResponse<String> response = post("/events", TOKENS.accessToken(EVENTS_WRITE), batch);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(readRecordsWithIds(Set.of(validId))).isEmpty();
    }

    private static String event(UUID eventId, String type, String productId) {
        return """
                {"eventId":"%s","type":"%s","productId":"%s","sessionId":"s-it","occurredAt":"%s"}"""
                .formatted(eventId, type, productId, Instant.now());
    }

    private static List<Record> awaitRecords(Set<UUID> eventIds) {
        return awaitRecords(eventIds, eventIds.size());
    }

    private static List<Record> awaitRecords(Set<UUID> eventIds, int expectedCount) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        List<Record> found = readRecordsWithIds(eventIds);
        while (found.size() < expectedCount && System.nanoTime() < deadline) {
            sleep();
            found = readRecordsWithIds(eventIds);
        }
        return found;
    }

    /** Reads the whole single shard from the start and keeps the records of the given events. */
    private static List<Record> readRecordsWithIds(Set<UUID> eventIds) {
        var kinesis = LocalAws.kinesis();
        String shardId = kinesis.listShards(request -> request.streamName(LocalAws.EVENTS_STREAM))
                .shards().getFirst().shardId();
        String iterator = kinesis.getShardIterator(request -> request.streamName(LocalAws.EVENTS_STREAM)
                .shardId(shardId).shardIteratorType(ShardIteratorType.TRIM_HORIZON)).shardIterator();

        List<Record> matching = new ArrayList<>();
        while (iterator != null) {
            String current = iterator;
            var page = kinesis.getRecords(request -> request.shardIterator(current).limit(1000));
            for (Record record : page.records()) {
                UUID eventId = UUID.fromString(JSON.readTree(record.data().asUtf8String()).path("eventId").asString());
                if (eventIds.contains(eventId)) {
                    matching.add(record);
                }
            }
            iterator = page.millisBehindLatest() == 0 ? null : page.nextShardIterator();
        }
        return matching;
    }

    private static Schema loadSchema() {
        try (InputStream input = Files.newInputStream(SCHEMA)) {
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(input);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(Duration.ofMillis(250));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
