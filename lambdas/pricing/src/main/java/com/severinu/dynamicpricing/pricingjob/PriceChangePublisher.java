package com.severinu.dynamicpricing.pricingjob;

import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kinesis.model.PutRecordRequest;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes price changes to the events stream, with the product id as partition key, so the
 * changes of one product stay in order next to its shopper events.
 *
 * <p>Each record is a JSON object followed by a newline, like the shopper events of the API.
 * Firehose writes records to the data lake exactly as received, and Athena needs one JSON
 * object per line.
 *
 * <p>The price update in DynamoDB and this put are two separate writes. The SDK already retries
 * a failed put (throttling, network errors) with backoff; when it still fails, the price has
 * changed but the audit trail misses the event. That is reported, not hidden: the caller logs
 * it as an error and the run fails. An outbox through DynamoDB Streams would close the gap and
 * is listed as a later upgrade.
 */
public class PriceChangePublisher {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final KinesisClient kinesis;
    private final String streamName;

    public PriceChangePublisher(KinesisClient kinesis, String streamName) {
        this.kinesis = kinesis;
        this.streamName = streamName;
    }

    /** @return false when the event could not be written to the stream */
    public boolean publish(PriceChangedEvent event) {
        try {
            kinesis.putRecord(PutRecordRequest.builder()
                    .streamName(streamName)
                    .partitionKey(event.productId())
                    .data(SdkBytes.fromUtf8String(JSON.writeValueAsString(event) + "\n"))
                    .build());
            return true;
        } catch (SdkException e) {
            JsonLog.error("Price change not published, the audit trail misses it",
                    "productId", event.productId(),
                    "eventId", event.eventId(),
                    "previousPrice", event.previousPrice(),
                    "newPrice", event.newPrice(),
                    "error", e.getClass().getSimpleName(),
                    "reason", e.getMessage());
            return false;
        }
    }
}
