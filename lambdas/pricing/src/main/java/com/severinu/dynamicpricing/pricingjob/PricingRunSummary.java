package com.severinu.dynamicpricing.pricingjob;

/**
 * What one pricing run did, logged as one line and returned as the result of the invocation.
 *
 * @param products      products in the catalogue
 * @param raised        prices raised
 * @param lowered       prices lowered
 * @param unchanged     prices already at their target
 * @param cooldown      prices that would change but changed less than the cooldown ago
 * @param notPriced     products out of stock or without a baseline
 * @param heldAnomalies price rises held because the demand was not backed by orders
 * @param conflicts     price changes not written because the product changed during the run
 * @param unpublished   price changes written but missing in the stream
 * @param errors        products that could not be priced because of an AWS error
 * @param scoresUpdated products whose demand score was written, because it changed
 * @param durationMs    duration of the run
 */
public record PricingRunSummary(
        int products,
        int raised,
        int lowered,
        int unchanged,
        int cooldown,
        int notPriced,
        int heldAnomalies,
        int conflicts,
        int unpublished,
        int errors,
        int scoresUpdated,
        long durationMs
) {

    /** A run that lost an audit event or could not price a product is a failed run. */
    public boolean failed() {
        return unpublished > 0 || errors > 0;
    }
}