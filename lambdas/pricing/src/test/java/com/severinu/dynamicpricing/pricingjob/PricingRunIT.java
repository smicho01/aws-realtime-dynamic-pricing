package com.severinu.dynamicpricing.pricingjob;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.severinu.dynamicpricing.pricing.DemandCounts;
import com.severinu.dynamicpricing.pricing.PricingDecision;
import com.severinu.dynamicpricing.pricing.PricingEngine;
import com.severinu.dynamicpricing.pricing.PricingRules;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.kinesis.model.Record;
import software.amazon.awssdk.services.kinesis.model.ShardIteratorType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full pricing runs against real DynamoDB tables and a real Kinesis stream: products seeded the
 * way scripts/seed-products.sh writes them, demand the way the demand-counter writes it, and the
 * default rules (5 % steps, 10 minutes cooldown).
 *
 * <p>Each test gets its own tables, because a run prices the whole catalogue, and its own product
 * ids, because the stream is shared.
 */
class PricingRunIT {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:30Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path SCHEMA = Path.of("../../docs/api/events/price-changed.v1.schema.json");

    private final String run = UUID.randomUUID().toString().substring(0, 8);
    private final String productsTable = "it-products-" + run;
    private final String demandTable = "it-demand-" + run;
    private final String historyTable = "it-price-history-" + run;

    private final String hot = "p-hot-" + run;
    private final String quiet = "p-quiet-" + run;
    private final String cooling = "p-cooling-" + run;
    private final String soldOut = "p-sold-out-" + run;

    PricingRunIT() {
        LocalAws.createTable(productsTable, "productId", null);
        LocalAws.createTable(demandTable, "productId", "minute");
        LocalAws.createTable(historyTable, "productId", "changedAt");

        seedProduct(hot, "100", "100", 50, 60, 0, null);
        seedProduct(quiet, "50", "50", 50, 60, 0, null);
        seedProduct(cooling, "80", "84", 50, 60, 3, "2026-12-13T11:57:30Z");
        seedProduct(soldOut, "40", "40", 0, 60, 0, null);

        seedDemand(hot, "2026-12-13T11:58", 80, 0, 0);
        seedDemand(hot, "2026-12-13T12:00", 0, 10, 1);
        seedDemand(quiet, "2026-12-13T12:00", 30, 0, 0);
        seedDemand(quiet, "2026-12-13T11:40", 1000, 0, 0);
        seedDemand(cooling, "2026-12-13T11:59", 100, 0, 2);
    }

    @Test
    void aRunPricesEveryProductAndRecordsEachChange() {
        PricingRunSummary summary = runAt(NOW);

        assertThat(summary).usingRecursiveComparison().ignoringFields("durationMs")
                .isEqualTo(new PricingRunSummary(4, 1, 1, 0, 1, 1, 0, 0, 0, 0, 4, 0, 80, hot));

        assertThat(price(hot)).isEqualByComparingTo("105.00");
        assertThat(product(hot).get("version").n()).isEqualTo("1");
        assertThat(product(hot).get("demandScore").n()).isEqualTo("120");
        assertThat(product(hot).get("lastPriceChangeAt").s()).isEqualTo("2026-12-13T12:00:30Z");

        assertThat(price(quiet)).as("the minute outside the 15 minute window is not counted").isEqualByComparingTo("47.50");
        assertThat(product(quiet).get("demandScore").n()).isEqualTo("30");

        assertThat(price(cooling)).isEqualByComparingTo("84.00");
        assertThat(product(cooling).get("version").n()).as("a score write leaves the version alone").isEqualTo("3");
        assertThat(product(cooling).get("demandScore").n()).isEqualTo("120");

        assertThat(price(soldOut)).isEqualByComparingTo("40.00");

        List<Map<String, AttributeValue>> hotHistory = history(hot);
        assertThat(hotHistory).hasSize(1);
        assertThat(hotHistory.getFirst().get("changedAt").s()).isEqualTo("2026-12-13T12:00:30.000Z");
        assertThat(new BigDecimal(hotHistory.getFirst().get("newPrice").n())).isEqualByComparingTo("105.00");
        assertThat(hotHistory.getFirst().get("outcome").s()).isEqualTo("PRICE_RAISED");
        assertThat(history(quiet)).hasSize(1);
        assertThat(history(cooling)).isEmpty();

        List<Record> events = priceChangedEvents();
        assertThat(events).extracting(Record::partitionKey).containsExactlyInAnyOrder(hot, quiet);
        Schema schema = loadSchema();
        for (Record record : events) {
            String line = record.data().asUtf8String();
            assertThat(line).endsWith("\n");
            assertThat(schema.validate(line.strip(), InputFormat.JSON)).isEmpty();
        }
        JsonNode hotEvent = JSON.readTree(events.stream()
                .filter(record -> record.partitionKey().equals(hot)).findFirst().orElseThrow().data().asUtf8String());
        assertThat(hotEvent.path("productVersion").asLong()).isEqualTo(1);
        assertThat(hotEvent.path("newPrice").decimalValue()).isEqualByComparingTo("105.00");
        assertThat(hotEvent.path("eventId").asString()).isEqualTo(
                UUID.nameUUIDFromBytes(("price_changed:" + hot + ":1").getBytes(StandardCharsets.UTF_8)).toString());
    }

    @Test
    void theNextRunAMinuteLaterRespectsTheCooldownAndWritesNoNewChanges() {
        runAt(NOW);

        PricingRunSummary second = runAt(NOW.plus(Duration.ofMinutes(1)));

        assertThat(second.raised()).isZero();
        assertThat(second.lowered()).isZero();
        assertThat(second.cooldown()).as("hot and cooling still want to move").isEqualTo(2);
        assertThat(second.unchanged()).as("quiet already sits at its target").isEqualTo(1);
        assertThat(price(hot)).isEqualByComparingTo("105.00");
        assertThat(history(hot)).hasSize(1);
        assertThat(priceChangedEvents()).hasSize(2);
    }

    @Test
    void aProductChangedDuringTheRunIsNotOverwritten() {
        ProductCatalog catalog = new ProductCatalog(LocalAws.dynamoDb(), productsTable, historyTable);
        PricedProduct staleRead = catalog.loadAll().stream()
                .filter(product -> product.productId().equals(hot)).findFirst().orElseThrow();
        PricingDecision decision = new PricingEngine(PricingRules.defaults())
                .decide(staleRead.state(), new DemandCounts(120, 0, 0), NOW);
        LocalAws.dynamoDb().updateItem(request -> request.tableName(productsTable)
                .key(Map.of("productId", AttributeValue.fromS(hot)))
                .updateExpression("SET stock = :stock, version = version + :one")
                .expressionAttributeValues(Map.of(":stock", AttributeValue.fromN("7"), ":one", AttributeValue.fromN("1"))));

        boolean written = catalog.updatePrice(staleRead, decision);

        assertThat(written).isFalse();
        assertThat(price(hot)).isEqualByComparingTo("100.00");
        assertThat(product(hot).get("stock").n()).isEqualTo("7");
        assertThat(history(hot)).as("the history entry is in the same transaction, so it is not written either").isEmpty();
    }

    private PricingRunSummary runAt(Instant now) {
        PricingJob job = new PricingJob(
                new ProductCatalog(LocalAws.dynamoDb(), productsTable, historyTable),
                new DemandReader(LocalAws.dynamoDb(), demandTable),
                new PricingEngine(PricingRules.defaults()),
                new PriceChangePublisher(LocalAws.kinesis(), LocalAws.EVENTS_STREAM),
                Clock.fixed(now, ZoneOffset.UTC));
        var output = new ByteArrayOutputStream();
        new PricingHandler(job, new PricingMetrics("it", System.out, Clock.fixed(now, ZoneOffset.UTC))).handleRequest(new ByteArrayInputStream("{}".getBytes()), output, null);
        return JSON.readValue(output.toByteArray(), PricingRunSummary.class);
    }

    private void seedProduct(String productId, String basePrice, String currentPrice, int stock, int baselineDemand,
                             int version, String lastPriceChangeAt) {
        Map<String, AttributeValue> item = new HashMap<>(Map.of(
                "productId", AttributeValue.fromS(productId),
                "name", AttributeValue.fromS("Test product"),
                "category", AttributeValue.fromS("test"),
                "basePrice", AttributeValue.fromN(basePrice),
                "currentPrice", AttributeValue.fromN(currentPrice),
                "stock", AttributeValue.fromN(Integer.toString(stock)),
                "baselineDemand", AttributeValue.fromN(Integer.toString(baselineDemand)),
                "version", AttributeValue.fromN(Integer.toString(version)),
                "priceUpdatedAt", AttributeValue.fromS("2026-12-13T08:00:00Z")));
        if (lastPriceChangeAt != null) {
            item.put("lastPriceChangeAt", AttributeValue.fromS(lastPriceChangeAt));
        }
        LocalAws.dynamoDb().putItem(request -> request.tableName(productsTable).item(item));
    }

    private void seedDemand(String productId, String minute, int views, int carts, int orders) {
        Map<String, AttributeValue> item = new HashMap<>(Map.of(
                "productId", AttributeValue.fromS(productId),
                "minute", AttributeValue.fromS(minute)));
        if (views > 0) {
            item.put("views", AttributeValue.fromN(Integer.toString(views)));
        }
        if (carts > 0) {
            item.put("carts", AttributeValue.fromN(Integer.toString(carts)));
        }
        if (orders > 0) {
            item.put("orders", AttributeValue.fromN(Integer.toString(orders)));
        }
        LocalAws.dynamoDb().putItem(request -> request.tableName(demandTable).item(item));
    }

    private Map<String, AttributeValue> product(String productId) {
        return LocalAws.dynamoDb().getItem(request -> request.tableName(productsTable)
                .key(Map.of("productId", AttributeValue.fromS(productId))).consistentRead(true)).item();
    }

    private BigDecimal price(String productId) {
        return new BigDecimal(product(productId).get("currentPrice").n());
    }

    private List<Map<String, AttributeValue>> history(String productId) {
        return LocalAws.dynamoDb().query(request -> request.tableName(historyTable)
                .keyConditionExpression("productId = :productId")
                .expressionAttributeValues(Map.of(":productId", AttributeValue.fromS(productId)))
                .consistentRead(true)).items();
    }

    /** Every price_changed record of this test's products, read from the start of the single shard. */
    private List<Record> priceChangedEvents() {
        var kinesis = LocalAws.kinesis();
        String shardId = kinesis.listShards(request -> request.streamName(LocalAws.EVENTS_STREAM))
                .shards().getFirst().shardId();
        String iterator = kinesis.getShardIterator(request -> request.streamName(LocalAws.EVENTS_STREAM)
                .shardId(shardId).shardIteratorType(ShardIteratorType.TRIM_HORIZON)).shardIterator();
        List<String> ownProducts = List.of(hot, quiet, cooling, soldOut);

        List<Record> matching = new ArrayList<>();
        while (iterator != null) {
            String current = iterator;
            var page = kinesis.getRecords(request -> request.shardIterator(current).limit(1000));
            page.records().stream().filter(record -> ownProducts.contains(record.partitionKey())).forEach(matching::add);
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
}
