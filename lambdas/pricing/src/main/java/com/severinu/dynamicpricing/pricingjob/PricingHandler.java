package com.severinu.dynamicpricing.pricingjob;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.severinu.dynamicpricing.pricing.PricingEngine;
import com.severinu.dynamicpricing.pricing.PricingRules;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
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
 * <p>Clients, rules and tracing are created once per execution environment, in the constructor.
 * With SnapStart this happens before the snapshot, so restored environments skip that work. The
 * rules in effect are logged once at that point; in demo mode they differ from the defaults. Each
 * run is one span in X-Ray, with the run counts as attributes and a child span per AWS call.
 * After the summary, the run publishes its fake-demand metrics through {@link PricingMetrics}.
 */
public class PricingHandler implements RequestStreamHandler {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PricingJob job;
    private final Tracing tracing;
    private final PricingMetrics metrics;

    public PricingHandler() {
        this(Tracing.fromEnvironment());
    }

    private PricingHandler(Tracing tracing) {
        this(createJob(tracing), tracing,
                new PricingMetrics(requiredEnv("ENVIRONMENT"), System.out, Clock.systemUTC()));
    }

    PricingHandler(PricingJob job, PricingMetrics metrics) {
        this(job, Tracing.disabled(), metrics);
    }

    PricingHandler(PricingJob job, Tracing tracing, PricingMetrics metrics) {
        this.job = job;
        this.tracing = tracing;
        this.metrics = metrics;
    }

    @Override
    public void handleRequest(InputStream input, OutputStream output, Context context) {
        tracing.invocation(() -> priceCatalogue(output));
    }

    private void priceCatalogue(OutputStream output) {
        PricingRunSummary summary = job.run();
        Span.current().setAllAttributes(Attributes.builder()
                .put("pricing.products", summary.products())
                .put("pricing.raised", summary.raised())
                .put("pricing.lowered", summary.lowered())
                .put("pricing.held_anomalies", summary.heldAnomalies())
                .put("pricing.conflicts", summary.conflicts())
                .put("pricing.errors", summary.errors())
                .build());
        JsonLog.write(summary.failed() ? "ERROR" : "INFO", "Pricing run finished",
                "products", summary.products(),
                "raised", summary.raised(),
                "lowered", summary.lowered(),
                "unchanged", summary.unchanged(),
                "cooldown", summary.cooldown(),
                "notPriced", summary.notPriced(),
                "heldAnomalies", summary.heldAnomalies(),
                "conflicts", summary.conflicts(),
                "unpublished", summary.unpublished(),
                "errors", summary.errors(),
                "scoresUpdated", summary.scoresUpdated(),
                "durationMs", summary.durationMs());
        metrics.publish(summary);

        if (summary.failed()) {
            throw new PricingRunFailedException(summary);
        }
        JSON.writeValue(output, summary);
    }

    private static PricingJob createJob(Tracing tracing) {
        Region region = Region.of(requiredEnv("AWS_REGION"));
        DynamoDbClient dynamoDb = DynamoDbClient.builder()
                .region(region)
                .httpClient(UrlConnectionHttpClient.create())
                .overrideConfiguration(config -> config.addExecutionInterceptor(tracing.awsSdkInterceptor()))
                .build();
        KinesisClient kinesis = KinesisClient.builder()
                .region(region)
                .httpClient(UrlConnectionHttpClient.create())
                .overrideConfiguration(config -> config.addExecutionInterceptor(tracing.awsSdkInterceptor()))
                .build();
        PricingRules rules = EnvironmentPricingRules.read(System::getenv);
        JsonLog.info("Pricing rules loaded",
                "mode", System.getenv().getOrDefault("PRICING_MODE", "standard"),
                "cooldownMinutes", rules.cooldown().toMinutes(),
                "maxStepPercent", percent(rules.maxStepRatio()),
                "floorPercent", percent(rules.floorRatio()),
                "ceilingPercent", percent(rules.ceilingRatio()),
                "anomalyDemandRatio", rules.anomalyDemandRatio().toPlainString(),
                "minOrderSharePercent", percent(rules.minOrderShare()));
        return new PricingJob(
                new ProductCatalog(dynamoDb, requiredEnv("PRODUCTS_TABLE_NAME"),
                        requiredEnv("PRICE_HISTORY_TABLE_NAME")),
                new DemandReader(dynamoDb, requiredEnv("DEMAND_TABLE_NAME")),
                new PricingEngine(rules),
                new PriceChangePublisher(kinesis, requiredEnv("EVENTS_STREAM_NAME")),
                Clock.systemUTC());
    }

    private static String percent(BigDecimal ratio) {
        return ratio.movePointRight(2).stripTrailingZeros().toPlainString();
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set");
        }
        return value;
    }
}