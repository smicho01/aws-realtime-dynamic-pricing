package com.severinu.dynamicpricing.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ClientRateLimiterTest {

    private final MutableClock clock = new MutableClock();
    private final ClientRateLimiter limiter = new ClientRateLimiter(new RateLimitProperties(true, 60, 3), clock);

    @Test
    void allowsTheBurstAtOnceThenRefuses() {
        for (int request = 0; request < 3; request++) {
            assertThat(limiter.tryAcquire("shop").allowed()).isTrue();
        }

        ClientRateLimiter.Decision refused = limiter.tryAcquire("shop");

        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfterSeconds()).as("60 a minute refills one per second").isEqualTo(1);
    }

    @Test
    void refillsAtTheSustainedRate() {
        for (int request = 0; request < 3; request++) {
            limiter.tryAcquire("shop");
        }

        clock.advance(Duration.ofSeconds(2));

        assertThat(limiter.tryAcquire("shop").allowed()).isTrue();
        assertThat(limiter.tryAcquire("shop").allowed()).isTrue();
        assertThat(limiter.tryAcquire("shop").allowed()).isFalse();
    }

    @Test
    void neverStoresMoreThanTheBurst() {
        clock.advance(Duration.ofHours(1));

        for (int request = 0; request < 3; request++) {
            assertThat(limiter.tryAcquire("shop").allowed()).isTrue();
        }
        assertThat(limiter.tryAcquire("shop").allowed()).isFalse();
    }

    @Test
    void eachClientHasItsOwnBucket() {
        for (int request = 0; request < 3; request++) {
            limiter.tryAcquire("bot");
        }

        assertThat(limiter.tryAcquire("bot").allowed()).isFalse();
        assertThat(limiter.tryAcquire("shop").allowed()).isTrue();
    }

    @Test
    void retryAfterGrowsWithASlowerRate() {
        ClientRateLimiter slow = new ClientRateLimiter(new RateLimitProperties(true, 6, 1), clock);
        slow.tryAcquire("shop");

        assertThat(slow.tryAcquire("shop").retryAfterSeconds()).as("6 a minute: one every 10 seconds").isEqualTo(10);
    }

    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-12-16T12:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
