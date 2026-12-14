package com.severinu.dynamicpricing.event;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The published schema is the contract for every consumer of the stream. This test serializes
 * the record the way ShopperEventPublisher does and fails when the two drift apart.
 */
class ShopperEventRecordSchemaTest {

    private static final Path SCHEMA = Path.of("../docs/api/events/shopper-event.v1.schema.json");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Schema schema = loadSchema();

    @Test
    void streamRecordMatchesTheSchema() {
        String record = JSON.writeValueAsString(cartRecord());

        assertThat(errors(record)).isEmpty();
    }

    @Test
    void recordOfATracedRequestMatchesTheSchema() {
        String record = JSON.writeValueAsString(
                cartRecord().withTraceparent("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"));

        assertThat(errors(record)).isEmpty();
    }

    @Test
    void schemaRejectsAMalformedTraceparent() {
        ObjectNode record = JSON.valueToTree(cartRecord());
        record.put("traceparent", "trace-me-please");

        assertThat(errors(record.toString())).isNotEmpty();
    }

    @Test
    void schemaRejectsAnUnknownEventType() {
        ObjectNode record = JSON.valueToTree(cartRecord());
        record.put("type", "wishlist");

        assertThat(errors(record.toString())).isNotEmpty();
    }

    private List<Error> errors(String json) {
        return schema.validate(json, InputFormat.JSON);
    }

    private static ShopperEventRecord cartRecord() {
        ShopperEvent event = new ShopperEvent(UUID.fromString("7f1c1a52-8f3e-4c55-9a7e-2f0c5b1d6e11"), EventType.CART,
                "p-005", "s-4b9e", Instant.parse("2026-12-12T18:53:05Z"));
        return ShopperEventRecord.from(event, Instant.parse("2026-12-12T18:53:05.412Z"));
    }

    private static Schema loadSchema() {
        try (InputStream input = Files.newInputStream(SCHEMA)) {
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + SCHEMA.toAbsolutePath(), e);
        }
    }
}
