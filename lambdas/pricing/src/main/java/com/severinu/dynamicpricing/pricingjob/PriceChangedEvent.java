package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.PricingDecision;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * A price change as written to the events stream, the audit trail of pricing. It carries every
 * input of the decision, so "why did the price change at 14:32" can be answered from the event
 * alone.
 *
 * <p>The event id is derived from the product and its new item version. Publishing the same
 * change twice gives the same id, so consumers can drop duplicates the same way the
 * demand-counter does.
 */
public record PriceChangedEvent(
        int schemaVersion,
        UUID eventId,
        String type,
        String productId,
        BigDecimal previousPrice,
        BigDecimal newPrice,
        BigDecimal targetPrice,
        long demandScore,
        long baselineScore,
        BigDecimal demandRatio,
        String outcome,
        String reason,
        long productVersion,
        Instant decidedAt
) {

    static final int CURRENT_SCHEMA_VERSION = 1;
    static final String TYPE = "price_changed";

    static PriceChangedEvent from(PricingDecision decision, long productVersion) {
        UUID eventId = UUID.nameUUIDFromBytes(
                (TYPE + ":" + decision.productId() + ":" + productVersion).getBytes(StandardCharsets.UTF_8));
        return new PriceChangedEvent(
                CURRENT_SCHEMA_VERSION,
                eventId,
                TYPE,
                decision.productId(),
                decision.previousPrice(),
                decision.newPrice(),
                decision.targetPrice(),
                decision.demandScore(),
                decision.baselineScore(),
                decision.demandRatio(),
                decision.outcome().name(),
                decision.reason(),
                productVersion,
                decision.decidedAt());
    }
}