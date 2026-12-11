package com.severinu.dynamicpricing.pricingjob;

/** Ends an invocation as a Lambda error when a run could not do all of its work. */
public class PricingRunFailedException extends RuntimeException {

    public PricingRunFailedException(PricingRunSummary summary) {
        super("Pricing run incomplete: %d products failed, %d price changes not published"
                .formatted(summary.errors(), summary.unpublished()));
    }
}