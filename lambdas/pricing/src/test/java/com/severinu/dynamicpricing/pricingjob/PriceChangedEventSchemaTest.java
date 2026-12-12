package com.severinu.dynamicpricing.pricingjob;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.severinu.dynamicpricing.pricing.DecisionOutcome;
import com.severinu.dynamicpricing.pricing.PricingDecision;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The published schema is the contract for every consumer of price_changed. This test serializes
 * the event the way PriceChangePublisher does and fails when the two drift apart.
 */
class PriceChangedEventSchemaTest {

    private static final Path SCHEMA = Path.of("../../docs/api/events/price-changed.v1.schema.json");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Schema schema = loadSchema();

    @Test
    void publishedEventMatchesTheSchema() {
        String event = JSON.writeValueAsString(priceRaised());

        assertThat(errors(event)).isEmpty();
    }

    @Test
    void schemaRejectsAnEventWithoutTheNewPrice() {
        ObjectNode event = JSON.valueToTree(priceRaised());
        event.remove("newPrice");

        assertThat(errors(event.toString())).isNotEmpty();
    }

    private List<Error> errors(String json) {
        return schema.validate(json, InputFormat.JSON);
    }

    private static PriceChangedEvent priceRaised() {
        PricingDecision decision = new PricingDecision("p-005", new BigDecimal("107.10"), new BigDecimal("117.81"),
                new BigDecimal("140.00"), 200, 25, new BigDecimal("8.0000"), DecisionOutcome.PRICE_RAISED,
                "Demand 8.00x baseline: price raised.", Instant.parse("2026-12-12T18:54:05.233Z"));
        return PriceChangedEvent.from(decision, 12);
    }

    private static Schema loadSchema() {
        try (InputStream input = Files.newInputStream(SCHEMA)) {
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + SCHEMA.toAbsolutePath(), e);
        }
    }
}
