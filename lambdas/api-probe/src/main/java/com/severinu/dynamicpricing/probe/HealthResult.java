package com.severinu.dynamicpricing.probe;

/**
 * Outcome of one health check.
 *
 * @param healthy    the API answered 200 with status UP
 * @param statusCode HTTP status, 0 when no response arrived
 * @param latencyMs  time until the response, or until the attempt gave up
 * @param problem    why the API counts as unhealthy, null when healthy
 */
public record HealthResult(boolean healthy, int statusCode, long latencyMs, String problem) {
}
