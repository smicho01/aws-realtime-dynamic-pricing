package com.severinu.dynamicpricing.pricingjob;

import tools.jackson.databind.json.JsonMapper;

import java.io.PrintStream;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Publishes the fake-demand metrics of a pricing run in Embedded Metric Format: one JSON log line
 * that CloudWatch Logs turns into metrics, so the function needs no PutMetricData call and no
 * extra permission. The only dimension is the environment. A dimension per product would make
 * one custom metric per product, about 0.30 USD each a month, so the busiest product goes into
 * the same line as a plain field instead.
 *
 * <ul>
 *   <li>{@code DemandAnomaliesHeld}: price rises held by the anomaly guard in this run.</li>
 *   <li>{@code MaxEventsPerProductPerMinute}: the most events counted for one product in the minute
 *       before last, after the once-per-session rule.</li>
 * </ul>
 */
public final class PricingMetrics {

    static final String NAMESPACE = "RealtimeDynamicPricing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String environment;
    private final PrintStream out;
    private final Clock clock;

    public PricingMetrics(String environment, PrintStream out, Clock clock) {
        this.environment = environment;
        this.out = out;
        this.clock = clock;
    }

    public void publish(PricingRunSummary summary) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("_aws", Map.of(
                "Timestamp", clock.millis(),
                "CloudWatchMetrics", List.of(Map.of(
                        "Namespace", NAMESPACE,
                        "Dimensions", List.of(List.of("Environment")),
                        "Metrics", List.of(
                                Map.of("Name", "DemandAnomaliesHeld", "Unit", "Count"),
                                Map.of("Name", "MaxEventsPerProductPerMinute", "Unit", "Count"))))));
        line.put("Environment", environment);
        line.put("level", "INFO");
        line.put("message", "Pricing metrics");
        line.put("DemandAnomaliesHeld", summary.heldAnomalies());
        line.put("MaxEventsPerProductPerMinute", summary.maxEventsPerProductPerMinute());
        line.put("busiestProductId", summary.busiestProductId());
        out.println(JSON.writeValueAsString(line));
    }
}
