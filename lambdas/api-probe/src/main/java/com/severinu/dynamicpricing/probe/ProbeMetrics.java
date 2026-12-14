package com.severinu.dynamicpricing.probe;

import tools.jackson.databind.json.JsonMapper;

import java.io.PrintStream;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Publishes probe results as CloudWatch metrics in Embedded Metric Format: one JSON log line that
 * CloudWatch Logs turns into a metric. No PutMetricData call, so the function needs no AWS
 * endpoint and no permission beyond writing its logs, which matters inside a VPC without internet
 * access. The same line is a readable log entry for Logs Insights.
 */
public final class ProbeMetrics {

    static final String NAMESPACE = "RealtimeDynamicPricing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String environment;
    private final PrintStream out;
    private final Clock clock;

    public ProbeMetrics(String environment, PrintStream out, Clock clock) {
        this.environment = environment;
        this.out = out;
        this.clock = clock;
    }

    public void apiHealth(HealthResult result) {
        Map<String, Object> line = metricLine("ApiHealthy");
        line.put("level", result.healthy() ? "INFO" : "WARN");
        line.put("message", result.healthy() ? "API healthy" : "API unhealthy");
        line.put("ApiHealthy", result.healthy() ? 1 : 0);
        line.put("statusCode", result.statusCode());
        line.put("latencyMs", result.latencyMs());
        if (result.problem() != null) {
            line.put("problem", result.problem());
        }
        out.println(JSON.writeValueAsString(line));
    }

    /**
     * One line per attempt, then the run summary with the metric {@code SecurityProbeBreaches}:
     * the number of attempts that got past access control, 0 on a good day.
     */
    public void securityRun(SecurityReport report) {
        for (AttemptResult attempt : report.attempts()) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("level", attempt.outcome() == AttemptResult.Outcome.BLOCKED ? "INFO" : "WARN");
            line.put("message", "Security probe attempt");
            line.put("attempt", attempt.name());
            line.put("statusCode", attempt.statusCode());
            line.put("outcome", attempt.outcome().name());
            out.println(JSON.writeValueAsString(line));
        }
        Map<String, Object> summary = metricLine("SecurityProbeBreaches");
        long breaches = report.breaches();
        summary.put("level", breaches == 0 ? "INFO" : "ERROR");
        summary.put("message", breaches == 0 ? "Security probe finished" : "Security probe breach");
        summary.put("SecurityProbeBreaches", breaches);
        summary.put("attempts", report.attempts().size());
        summary.put("blocked", report.blocked());
        out.println(JSON.writeValueAsString(summary));
    }

    private Map<String, Object> metricLine(String metricName) {
        Map<String, Object> metadata = Map.of(
                "Timestamp", clock.millis(),
                "CloudWatchMetrics", List.of(Map.of(
                        "Namespace", NAMESPACE,
                        "Dimensions", List.of(List.of("Environment")),
                        "Metrics", List.of(Map.of("Name", metricName, "Unit", "None")))));
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("_aws", metadata);
        line.put("Environment", environment);
        return line;
    }
}
