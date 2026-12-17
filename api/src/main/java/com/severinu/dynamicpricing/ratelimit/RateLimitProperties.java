package com.severinu.dynamicpricing.ratelimit;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Request limit per API client, bound from {@code app.rate-limit}.
 *
 * <p>Each Cognito app client (one per caller: a shop, the traffic generator, the demo UI) gets a
 * token bucket: {@code burst} requests at once, refilled at {@code requestsPerMinute}. The web
 * firewall in front of the load balancer limits per address; this limits per caller, which
 * the firewall cannot see because it does not read tokens.
 *
 * @param enabled           false switches the limit off, for local load tests
 * @param requestsPerMinute sustained rate per client
 * @param burst             requests a client may send at once after being idle
 */
@Validated
@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(boolean enabled, @Min(1) int requestsPerMinute, @Min(1) int burst) {
}
