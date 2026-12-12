package com.severinu.dynamicpricing.pricingjob;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.severinu.dynamicpricing.pricing.PricingEngine;
import com.severinu.dynamicpricing.pricing.PricingRules;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.Clock;

/**
 * Entry point of the pricing Lambda, invoked every minute by EventBridge Scheduler.
 *
 * <p>The schedule sends a fixed, empty payload, so the input is not read. The result is the run
 * summary as JSON, which is what a manual {@code aws lambda invoke} prints.
 *
 * <p>A run that could not price every product or lost an audit event ends with an exception.
 * Lambda then counts the invocation as an error, which shows in the Errors metric and can raise
 * an alarm later. The run is not retried: the next one starts a minute later anyway.
 *
 * <p>Clients are created once per execution environment, in the constructor. With SnapStart
 * this happens before the snapshot, so restored environments skip that work.
 */
public class PricingHandler implements RequestStreamHandler {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PricingJob job;

    public PricingHandler() {
        this(createJob());
    }

    PricingHandler(PricingJob job) {
        this.job = job;
    }

    @Override
    public void handleRequest(InputStream input, OutputStream output, Context context) {
        PricingRunSummary summary = job.run();
        JsonLog.write(summary.failed() ? "ERROR" : "INFO", "Pricing run finished",
                "products", summary.products(),
                "raised", summary.raised(),
                "lowered", summary.lowered(),
                "unchanged", summary.unchanged(),
                "cooldown", summary.cooldown(),
                "notPriced", summary.notPriced(),
                "conflicts", summary.conflicts(),
                "unpublished", summary.unpublished(),
                "errors", summary.errors(),
                "scoresUpdated", summary.scoresUpdated(),
                "durationMs", summary.durationMs());

        if (summary.failed()) {
            throw new PricingRunFailedException(summary);
        }
        JSON.writeValue(output, summary);
    }

    private static PricingJob createJob() {
        Region region = Region.of(requiredEnv("AWS_REGION"));
        DynamoDbClient dynamoDb = DynamoDbClient.builder()
                .region(region)
                .httpClient(UrlConnectionHttpClient.create())
                .build();
        KinesisClient kinesis = KinesisClient.builder()
                .region(region)
                .httpClient(UrlConnectionHttpClient.create())
                .build();
        return new PricingJob(
                new ProductCatalog(dynamoDb, requiredEnv("PRODUCTS_TABLE_NAME")),
                new DemandReader(dynamoDb, requiredEnv("DEMAND_TABLE_NAME")),
                new PricingEngine(PricingRules.defaults()),
                new PriceChangePublisher(kinesis, requiredEnv("EVENTS_STREAM_NAME")),
                Clock.systemUTC());
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set");
        }
        return value;
    }
}