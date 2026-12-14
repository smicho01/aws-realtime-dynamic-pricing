package com.severinu.dynamicpricing.pricingjob;

import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.sdk.trace.IdGenerator;

import java.security.SecureRandom;
import java.time.Instant;

/**
 * Span and trace ids that stay unique with SnapStart.
 *
 * <p>SnapStart starts many execution environments from one snapshot. A random generator seeded
 * before the snapshot would give every one of them the same sequence of ids. The default
 * {@link SecureRandom} on Linux mixes fresh bytes from the operating system into every value, so
 * ids drawn from it differ per environment (AWS lists it as safe for SnapStart).
 *
 * <p>Trace ids follow the X-Ray format: the first 32 bits are the start time in epoch seconds.
 * In practice the trace id comes from Lambda's trace header; a new one is only made when there is
 * none.
 */
final class SnapSafeIdGenerator implements IdGenerator {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public String generateSpanId() {
        long id;
        do {
            id = RANDOM.nextLong();
        } while (id == 0);
        return SpanId.fromLong(id);
    }

    @Override
    public String generateTraceId() {
        long high = (Instant.now().getEpochSecond() << 32) | (RANDOM.nextInt() & 0xFFFFFFFFL);
        return TraceId.fromLongs(high, RANDOM.nextLong());
    }
}
