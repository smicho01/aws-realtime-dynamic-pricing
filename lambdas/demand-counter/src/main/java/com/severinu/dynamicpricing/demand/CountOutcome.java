package com.severinu.dynamicpricing.demand;

/**
 * Result of counting one event. A duplicate is an event whose id was already processed,
 * usually because Kinesis delivered a batch again after a retry. A repeat session signal is a
 * new view or cart from a session that already sent one for the same product in the same
 * window: real, but not more demand.
 */
public enum CountOutcome {
    COUNTED,
    DUPLICATE,
    REPEAT_SESSION_SIGNAL
}
