package com.severinu.dynamicpricing.demand;

/**
 * Result of counting one event. A duplicate is an event whose id was already processed,
 * usually because Kinesis delivered a batch again after a retry.
 */
public enum CountOutcome {
    COUNTED,
    DUPLICATE
}