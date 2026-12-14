package com.severinu.dynamicpricing.event;

import com.severinu.dynamicpricing.config.KinesisProperties;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kinesis.model.PutRecordsRequest;
import software.amazon.awssdk.services.kinesis.model.PutRecordsRequestEntry;
import software.amazon.awssdk.services.kinesis.model.PutRecordsResponse;
import software.amazon.awssdk.services.kinesis.model.PutRecordsResultEntry;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Publishes shopper events to the Kinesis Data Stream. Adapted from the order publisher
 * of kinesis-orders-pipeline.
 *
 * <p>Key decisions:
 * <ul>
 *   <li>The product id is the partition key, so all events of one product land in the same
 *       shard, in order, and per-product demand counters never merge data across shards.
 *       The cost: a viral product makes one shard hot.</li>
 *   <li>Each record is a JSON object followed by a newline. Firehose writes records to S3
 *       exactly as received, and Athena needs one JSON object per line.</li>
 *   <li>Batches are split into chunks of 500 records, the PutRecords limit per call.</li>
 *   <li>Records rejected inside a PutRecords call (typically throttling) are retried with
 *       exponential backoff and full jitter. Only the rejected records are resent, so
 *       accepted records are never duplicated by this class.</li>
 *   <li>Publishing is a producer span. When the request is traced, every record carries that
 *       span's W3C trace context, so the demand-counter can continue the same trace.</li>
 * </ul>
 */
@Service
public class ShopperEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ShopperEventPublisher.class);
    private static final int MAX_RECORDS_PER_PUT = 500;
    private static final Duration MAX_RETRY_DELAY = Duration.ofSeconds(5);

    private record ChunkOutcome(int failed, int retried) {
    }

    private final KinesisClient kinesisClient;
    private final JsonMapper jsonMapper;
    private final String streamName;
    private final int maxRetries;
    private final Duration retryBaseDelay;
    private final Tracer tracer;

    public ShopperEventPublisher(KinesisClient kinesisClient, JsonMapper jsonMapper, KinesisProperties properties,
                                 OpenTelemetry openTelemetry) {
        this.kinesisClient = kinesisClient;
        this.tracer = openTelemetry.getTracer("com.severinu.dynamicpricing");
        this.jsonMapper = jsonMapper;
        this.streamName = properties.streamName();
        this.maxRetries = properties.maxRetries();
        this.retryBaseDelay = properties.retryBaseDelay();
    }

    public BatchPublishResult publishAll(List<ShopperEventRecord> records) {
        Span span = tracer.spanBuilder(streamName + " publish").setSpanKind(SpanKind.PRODUCER).startSpan();
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("messaging.system", "aws_kinesis");
            span.setAttribute("messaging.batch.message_count", records.size());
            return publishInChunks(withTraceContext(records, span));
        } finally {
            span.end();
        }
    }

    private static List<ShopperEventRecord> withTraceContext(List<ShopperEventRecord> records, Span span) {
        if (!span.getSpanContext().isSampled()) {
            return records;
        }
        var carrier = new HashMap<String, String>();
        W3CTraceContextPropagator.getInstance().inject(Context.current(), carrier, HashMap::put);
        String traceparent = carrier.get("traceparent");
        return records.stream().map(record -> record.withTraceparent(traceparent)).toList();
    }

    private BatchPublishResult publishInChunks(List<ShopperEventRecord> records) {
        int failed = 0;
        int retried = 0;
        for (int start = 0; start < records.size(); start += MAX_RECORDS_PER_PUT) {
            int end = Math.min(start + MAX_RECORDS_PER_PUT, records.size());
            ChunkOutcome outcome = putChunkWithRetries(records.subList(start, end));
            failed += outcome.failed();
            retried += outcome.retried();
        }
        int succeeded = records.size() - failed;
        log.info("Events published: {} requested, {} succeeded, {} failed, {} retried",
                records.size(), succeeded, failed, retried);
        return new BatchPublishResult(records.size(), succeeded, failed, retried);
    }

    private ChunkOutcome putChunkWithRetries(List<ShopperEventRecord> chunk) {
        List<PutRecordsRequestEntry> pending = chunk.stream()
                .map(this::toRequestEntry)
                .toList();
        int retried = 0;

        for (int attempt = 0; ; attempt++) {
            PutRecordsResponse response = kinesisClient.putRecords(PutRecordsRequest.builder()
                    .streamName(streamName)
                    .records(pending)
                    .build());

            if (response.failedRecordCount() == null || response.failedRecordCount() == 0) {
                return new ChunkOutcome(0, retried);
            }

            List<PutRecordsRequestEntry> rejected = rejectedEntries(pending, response.records());

            if (attempt >= maxRetries) {
                log.error("{} records still rejected after {} retries: {}",
                        rejected.size(), maxRetries, errorSummary(response.records()));
                return new ChunkOutcome(rejected.size(), retried);
            }

            Duration delay = backoffDelay(attempt);
            log.warn("{} of {} records rejected on attempt {}, retrying in {} ms: {}",
                    rejected.size(), pending.size(), attempt + 1, delay.toMillis(), errorSummary(response.records()));
            sleep(delay);

            retried += rejected.size();
            pending = rejected;
        }
    }

    /**
     * Results are returned in the same order as the request entries,
     * so a result with an error code at index i means entry i was rejected.
     */
    private List<PutRecordsRequestEntry> rejectedEntries(List<PutRecordsRequestEntry> sent,
                                                         List<PutRecordsResultEntry> results) {
        return IntStream.range(0, sent.size())
                .filter(i -> results.get(i).errorCode() != null)
                .mapToObj(sent::get)
                .toList();
    }

    /**
     * Exponential backoff with full jitter: a random delay between zero and
     * baseDelay * 2^attempt, capped at {@link #MAX_RETRY_DELAY}. The randomness
     * spreads out concurrent producers that were throttled at the same moment.
     */
    private Duration backoffDelay(int attempt) {
        long exponentialMillis = retryBaseDelay.toMillis() * (1L << Math.min(attempt, 20));
        long cappedMillis = Math.min(exponentialMillis, MAX_RETRY_DELAY.toMillis());
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(cappedMillis + 1));
    }

    private void sleep(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry Kinesis records", e);
        }
    }

    private Map<String, Long> errorSummary(List<PutRecordsResultEntry> results) {
        return results.stream()
                .map(PutRecordsResultEntry::errorCode)
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }

    private PutRecordsRequestEntry toRequestEntry(ShopperEventRecord record) {
        return PutRecordsRequestEntry.builder()
                .partitionKey(record.productId())
                .data(toRecordData(record))
                .build();
    }

    private SdkBytes toRecordData(ShopperEventRecord record) {
        String jsonLine = jsonMapper.writeValueAsString(record) + "\n";
        return SdkBytes.fromString(jsonLine, StandardCharsets.UTF_8);
    }
}