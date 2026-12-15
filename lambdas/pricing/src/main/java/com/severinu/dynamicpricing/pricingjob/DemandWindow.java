package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.DemandCounts;

/**
 * Demand of one product as the pricing run reads it.
 *
 * @param total                  views, carts and orders over the pricing window, for the decision
 * @param eventsInSettledMinute views, carts and orders of the minute before last, for the
 *                              {@code MaxEventsPerProductPerMinute} metric. The current minute is
 *                              still filling up, and the last one may still be counted: the run
 *                              starts at second 0 while the demand-counter can need several
 *                              seconds for a burst, and counts each event into the minute the API
 *                              received it. Read at second 0, the last minute understated bursts
 *                              (45 of 250 events on np), so the metric looks one minute further back.
 */
public record DemandWindow(DemandCounts total, long eventsInSettledMinute) {
}
