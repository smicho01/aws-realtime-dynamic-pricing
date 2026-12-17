package com.severinu.dynamicpricing.ratelimit;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Token buckets per API client, in memory.
 *
 * <p>In memory is enough for one API instance; with several instances each would allow the
 * full rate, and the buckets would move to a shared store. The map only grows with clients
 * that passed the token check, and an environment has a handful of app clients, so it needs no
 * eviction.
 */
public class ClientRateLimiter {

    private final Clock clock;
    private final double tokensPerMilli;
    private final int burst;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public ClientRateLimiter(RateLimitProperties properties, Clock clock) {
        this.clock = clock;
        this.tokensPerMilli = properties.requestsPerMinute() / 60_000.0;
        this.burst = properties.burst();
    }

    /** Takes one request from the client's bucket. */
    public Decision tryAcquire(String clientId) {
        return buckets.computeIfAbsent(clientId, id -> new Bucket(burst, clock.millis())).take(clock.millis());
    }

    /**
     * @param allowed           whether the request may go on
     * @param retryAfterSeconds when the next request will be allowed, 0 if allowed now
     */
    public record Decision(boolean allowed, long retryAfterSeconds) {
    }

    private final class Bucket {

        private double tokens;
        private long updatedAt;

        private Bucket(double tokens, long updatedAt) {
            this.tokens = tokens;
            this.updatedAt = updatedAt;
        }

        private synchronized Decision take(long now) {
            tokens = Math.min(burst, tokens + Math.max(0, now - updatedAt) * tokensPerMilli);
            updatedAt = now;
            if (tokens >= 1) {
                tokens -= 1;
                return new Decision(true, 0);
            }
            long millisToNextToken = (long) Math.ceil((1 - tokens) / tokensPerMilli);
            return new Decision(false, Math.max(1, (millisToNextToken + 999) / 1000));
        }
    }
}
