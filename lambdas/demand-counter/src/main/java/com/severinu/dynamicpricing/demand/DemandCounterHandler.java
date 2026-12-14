package com.severinu.dynamicpricing.demand;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.KinesisEvent;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Entry point of the demand-counter Lambda, invoked by the Kinesis event source mapping with
 * a batch of records from one shard, in stream order.
 *
 * <p>Error handling, record by record:
 * <ul>
 *   <li>A record that is not a valid shopper event (a poison pill) is logged and skipped.
 *       Retrying it would fail forever and block the shard.</li>
 *   <li>A {@code price_changed} event, written to the same stream by the pricing function, is
 *       ignored: prices are not demand. Counting it would also feed the pricing back into itself.</li>
 *   <li>A duplicate event is skipped; the transaction in {@link DemandCounter} detects it.</li>
 *   <li>A repeat view or cart of the same session, product and 15-minute window is skipped too,
 *       and counted as a repeat session signal in the batch summary. It is not an error, so it is
 *       not retried.</li>
 *   <li>A DynamoDB failure (throttling, outage) stops the batch and reports the sequence number
 *       of the failed record. Lambda then retries from that record, so earlier records are not
 *       sent again. After the retries run out, the event source mapping sends the batch
 *       details to the dead-letter queue.</li>
 * </ul>
 *
 * <p>Clients and tracing are created once per execution environment, in the constructor. With
 * SnapStart this happens before the snapshot, so restored environments skip that work. Each batch
 * is one span in X-Ray, with its counts as attributes and a child span per DynamoDB call. An event
 * from a traced API request is counted inside a span of that request's trace instead.
 */
public class DemandCounterHandler implements RequestHandler<KinesisEvent, StreamsEventResponse> {

    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final String PRICE_CHANGED = "price_changed";

    private final DemandCounter demandCounter;
    private final Tracing tracing;

    public DemandCounterHandler() {
        this(Tracing.fromEnvironment());
    }

    private DemandCounterHandler(Tracing tracing) {
        this(new DemandCounter(
                DynamoDbClient.builder()
                        .region(Region.of(requiredEnv("AWS_REGION")))
                        .httpClient(UrlConnectionHttpClient.create())
                        .overrideConfiguration(config -> config.addExecutionInterceptor(tracing.awsSdkInterceptor()))
                        .build(),
                requiredEnv("DEMAND_TABLE_NAME"),
                requiredEnv("PROCESSED_EVENTS_TABLE_NAME"),
                Clock.systemUTC()),
                tracing);
    }

    DemandCounterHandler(DemandCounter demandCounter) {
        this(demandCounter, Tracing.disabled());
    }

    DemandCounterHandler(DemandCounter demandCounter, Tracing tracing) {
        this.demandCounter = demandCounter;
        this.tracing = tracing;
    }

    @Override
    public StreamsEventResponse handleRequest(KinesisEvent event, Context context) {
        return tracing.invocation(() -> countBatch(event));
    }

    private StreamsEventResponse countBatch(KinesisEvent event) {
        int counted = 0;
        int duplicates = 0;
        int repeatSessionSignals = 0;
        int skipped = 0;
        int ignored = 0;

        for (KinesisEvent.KinesisEventRecord record : event.getRecords()) {
            String sequenceNumber = record.getKinesis().getSequenceNumber();
            String data = StandardCharsets.UTF_8.decode(record.getKinesis().getData().duplicate()).toString();
            Optional<JsonNode> json = readJson(record, data);
            if (json.isEmpty()) {
                skipped++;
                continue;
            }
            if (PRICE_CHANGED.equals(json.get().path("type").asString(""))) {
                ignored++;
                continue;
            }
            Optional<ShopperEventRecord> shopperEvent = toShopperEvent(record, json.get(), data);
            if (shopperEvent.isEmpty()) {
                skipped++;
                continue;
            }

            try {
                ShopperEventRecord countable = shopperEvent.get();
                switch (tracing.eventFromRequest(countable.traceparent(), () -> demandCounter.count(countable))) {
                    case COUNTED -> counted++;
                    case DUPLICATE -> duplicates++;
                    case REPEAT_SESSION_SIGNAL -> repeatSessionSignals++;
                }
            } catch (SdkException e) {
                JsonLog.error("Counting failed, the batch is retried from this record",
                        "sequenceNumber", sequenceNumber,
                        "eventId", shopperEvent.get().eventId(),
                        "error", e.getClass().getSimpleName(),
                        "reason", e.getMessage());
                logSummary(event, new BatchCounts(counted, duplicates, repeatSessionSignals, skipped, ignored, 1));
                return failedFrom(sequenceNumber);
            }
        }

        logSummary(event, new BatchCounts(counted, duplicates, repeatSessionSignals, skipped, ignored, 0));
        return new StreamsEventResponse();
    }

    private static Optional<JsonNode> readJson(KinesisEvent.KinesisEventRecord record, String data) {
        try {
            return Optional.of(JSON.readTree(data));
        } catch (JacksonException e) {
            logPoisonPill(record, e.getOriginalMessage(), data);
            return Optional.empty();
        }
    }

    private static Optional<ShopperEventRecord> toShopperEvent(
            KinesisEvent.KinesisEventRecord record, JsonNode json, String data) {
        try {
            ShopperEventRecord shopperEvent = JSON.treeToValue(json, ShopperEventRecord.class);
            if (shopperEvent != null && shopperEvent.isComplete()) {
                return Optional.of(shopperEvent);
            }
            logPoisonPill(record, "missing required fields", data);
        } catch (JacksonException e) {
            logPoisonPill(record, e.getOriginalMessage(), data);
        }
        return Optional.empty();
    }

    private static void logPoisonPill(KinesisEvent.KinesisEventRecord record, String reason, String data) {
        JsonLog.warn("Skipping invalid record",
                "sequenceNumber", record.getKinesis().getSequenceNumber(),
                "partitionKey", record.getKinesis().getPartitionKey(),
                "reason", reason,
                "data", data.length() > 500 ? data.substring(0, 500) : data);
    }

    private record BatchCounts(int counted, int duplicates, int repeatSessionSignals, int skipped, int ignored,
                               int failed) {
    }

    private static void logSummary(KinesisEvent event, BatchCounts counts) {
        Span.current().setAllAttributes(Attributes.builder()
                .put("batch.records", event.getRecords().size())
                .put("batch.counted", counts.counted())
                .put("batch.duplicates", counts.duplicates())
                .put("batch.repeat_session_signals", counts.repeatSessionSignals())
                .put("batch.skipped", counts.skipped())
                .put("batch.failed", counts.failed())
                .build());
        JsonLog.info("Batch processed",
                "records", event.getRecords().size(),
                "counted", counts.counted(),
                "duplicates", counts.duplicates(),
                "repeatSessionSignals", counts.repeatSessionSignals(),
                "skipped", counts.skipped(),
                "ignored", counts.ignored(),
                "failed", counts.failed());
    }

    private static StreamsEventResponse failedFrom(String sequenceNumber) {
        return new StreamsEventResponse(List.of(new StreamsEventResponse.BatchItemFailure(sequenceNumber)));
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set");
        }
        return value;
    }
}