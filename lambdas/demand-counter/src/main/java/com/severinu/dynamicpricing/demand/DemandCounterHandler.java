package com.severinu.dynamicpricing.demand;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.KinesisEvent;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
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
 *   <li>A duplicate event is skipped; the transaction in {@link DemandCounter} detects it.</li>
 *   <li>A DynamoDB failure (throttling, outage) stops the batch and reports the sequence number
 *       of the failed record. Lambda then retries from that record, so earlier records are not
 *       sent again. After the retries run out, the event source mapping sends the batch
 *       details to the dead-letter queue.</li>
 * </ul>
 *
 * <p>Clients are created once per execution environment, in the constructor. With SnapStart
 * this happens before the snapshot, so restored environments skip that work.
 */
public class DemandCounterHandler implements RequestHandler<KinesisEvent, StreamsEventResponse> {

    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final DemandCounter demandCounter;

    public DemandCounterHandler() {
        this(new DemandCounter(
                DynamoDbClient.builder()
                        .region(Region.of(requiredEnv("AWS_REGION")))
                        .httpClient(UrlConnectionHttpClient.create())
                        .build(),
                requiredEnv("DEMAND_TABLE_NAME"),
                requiredEnv("PROCESSED_EVENTS_TABLE_NAME"),
                Clock.systemUTC()));
    }

    DemandCounterHandler(DemandCounter demandCounter) {
        this.demandCounter = demandCounter;
    }

    @Override
    public StreamsEventResponse handleRequest(KinesisEvent event, Context context) {
        int counted = 0;
        int duplicates = 0;
        int skipped = 0;

        for (KinesisEvent.KinesisEventRecord record : event.getRecords()) {
            String sequenceNumber = record.getKinesis().getSequenceNumber();
            Optional<ShopperEventRecord> shopperEvent = parse(record);
            if (shopperEvent.isEmpty()) {
                skipped++;
                continue;
            }

            try {
                switch (demandCounter.count(shopperEvent.get())) {
                    case COUNTED -> counted++;
                    case DUPLICATE -> duplicates++;
                }
            } catch (SdkException e) {
                JsonLog.error("Counting failed, the batch is retried from this record",
                        "sequenceNumber", sequenceNumber,
                        "eventId", shopperEvent.get().eventId(),
                        "error", e.getClass().getSimpleName(),
                        "reason", e.getMessage());
                logSummary(event, counted, duplicates, skipped, 1);
                return failedFrom(sequenceNumber);
            }
        }

        logSummary(event, counted, duplicates, skipped, 0);
        return new StreamsEventResponse();
    }

    private static Optional<ShopperEventRecord> parse(KinesisEvent.KinesisEventRecord record) {
        String data = StandardCharsets.UTF_8.decode(record.getKinesis().getData().duplicate()).toString();
        try {
            ShopperEventRecord shopperEvent = JSON.readValue(data, ShopperEventRecord.class);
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

    private static void logSummary(KinesisEvent event, int counted, int duplicates, int skipped, int failed) {
        JsonLog.info("Batch processed",
                "records", event.getRecords().size(),
                "counted", counted,
                "duplicates", duplicates,
                "skipped", skipped,
                "failed", failed);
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