package com.severinu.dynamicpricing.probe;

/**
 * What happened to one attempt.
 *
 * @param name       the attempt
 * @param statusCode HTTP status, 0 when no response arrived
 * @param outcome    how the answer counts
 */
public record AttemptResult(String name, int statusCode, Outcome outcome) {

    public enum Outcome {
        /** The API refused it the expected way. */
        BLOCKED,
        /** The request got past access control. This is what the alarm is for. */
        BREACH,
        /** A server error: not a way in, but worth a look. */
        UNEXPECTED,
        /** No answer at all; the health check reports an API that is down. */
        NO_RESPONSE
    }
}
