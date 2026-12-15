package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.DecisionOutcome;
import com.severinu.dynamicpricing.pricing.DemandCounts;
import com.severinu.dynamicpricing.pricing.PricingDecision;
import com.severinu.dynamicpricing.pricing.PricingEngine;
import software.amazon.awssdk.core.exception.SdkException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * One pricing run: every product, one decision each.
 *
 * <p>For each product: read the demand of the window, let {@link PricingEngine} decide, and when
 * the price changes, write it with optimistic locking and publish a {@code price_changed} event.
 * The event is published only after the write succeeded, so the stream never shows a change
 * that did not happen. When the price stays, only the demand score is stored, and only if it
 * changed since the last run.
 *
 * <p>The decision time is cut to milliseconds: enough to order the changes, and easier to read
 * in events and logs than the nanoseconds of the system clock.
 *
 * <p>A rise held by the anomaly guard is logged as a warning with the product id and its counts,
 * so a suspected bot attack can be found in the logs; the demand score is still stored.
 *
 * <p>A failure on one product is logged and the run moves on to the next one: one throttled
 * read must not freeze the prices of the whole catalogue. The next run, a minute later, tries
 * again with fresh data.
 */
public class PricingJob {

    private final ProductCatalog catalog;
    private final DemandReader demandReader;
    private final PricingEngine engine;
    private final PriceChangePublisher publisher;
    private final Clock clock;

    public PricingJob(ProductCatalog catalog, DemandReader demandReader, PricingEngine engine,
                      PriceChangePublisher publisher, Clock clock) {
        this.catalog = catalog;
        this.demandReader = demandReader;
        this.engine = engine;
        this.publisher = publisher;
        this.clock = clock;
    }

    public PricingRunSummary run() {
        Instant startedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var counts = new Counts();

        for (PricedProduct product : catalog.loadAll()) {
            counts.products++;
            try {
                price(product, startedAt, counts);
            } catch (SdkException e) {
                counts.errors++;
                JsonLog.error("Pricing failed for product, it is priced again in the next run",
                        "productId", product.productId(),
                        "error", e.getClass().getSimpleName(),
                        "reason", e.getMessage());
            }
        }

        return new PricingRunSummary(counts.products, counts.raised, counts.lowered, counts.unchanged,
                counts.cooldown, counts.notPriced, counts.heldAnomalies, counts.conflicts, counts.unpublished, counts.errors,
                counts.scoresUpdated, Duration.between(startedAt, clock.instant()).toMillis(),
                counts.maxEventsPerMinute, counts.busiestProductId);
    }

    private void price(PricedProduct product, Instant now, Counts counts) {
        DemandWindow window = demandReader.windowFor(product.productId(), now);
        if (window.eventsInSettledMinute() > counts.maxEventsPerMinute) {
            counts.maxEventsPerMinute = window.eventsInSettledMinute();
            counts.busiestProductId = product.productId();
        }
        DemandCounts demand = window.total();
        PricingDecision decision = engine.decide(product.state(), demand, now);

        switch (decision.outcome()) {
            case NO_CHANGE -> counts.unchanged++;
            case COOLDOWN -> counts.cooldown++;
            case OUT_OF_STOCK, NO_BASELINE -> counts.notPriced++;
            case HELD_ANOMALY -> {
                counts.heldAnomalies++;
                JsonLog.warn("Price rise held, demand not backed by orders",
                        "productId", decision.productId(),
                        "views", demand.views(),
                        "carts", demand.carts(),
                        "orders", demand.orders(),
                        "demandScore", decision.demandScore(),
                        "baselineScore", decision.baselineScore(),
                        "price", decision.previousPrice(),
                        "targetPrice", decision.targetPrice(),
                        "reason", decision.reason());
            }
            case PRICE_RAISED, PRICE_LOWERED -> {
                applyChange(product, decision, counts);
                return;
            }
        }
        storeScore(product, decision, counts);
    }

    private void storeScore(PricedProduct product, PricingDecision decision, Counts counts) {
        if (product.scoreChanged(decision.demandScore()) && catalog.updateScore(product, decision)) {
            counts.scoresUpdated++;
        }
    }

    private void applyChange(PricedProduct product, PricingDecision decision, Counts counts) {
        if (!catalog.updatePrice(product, decision)) {
            counts.conflicts++;
            JsonLog.warn("Product changed during the run, price not written",
                    "productId", product.productId(),
                    "expectedVersion", product.version());
            return;
        }

        counts.scoresUpdated++;
        if (decision.outcome() == DecisionOutcome.PRICE_RAISED) {
            counts.raised++;
        } else {
            counts.lowered++;
        }
        JsonLog.info("Price changed",
                "productId", decision.productId(),
                "outcome", decision.outcome(),
                "previousPrice", decision.previousPrice(),
                "newPrice", decision.newPrice(),
                "targetPrice", decision.targetPrice(),
                "demandScore", decision.demandScore(),
                "baselineScore", decision.baselineScore(),
                "reason", decision.reason());

        if (!publisher.publish(PriceChangedEvent.from(decision, product.version() + 1))) {
            counts.unpublished++;
        }
    }

    private static final class Counts {
        int products;
        int raised;
        int lowered;
        int unchanged;
        int cooldown;
        int notPriced;
        int heldAnomalies;
        int conflicts;
        int unpublished;
        int errors;
        int scoresUpdated;
        long maxEventsPerMinute;
        String busiestProductId;
    }
}