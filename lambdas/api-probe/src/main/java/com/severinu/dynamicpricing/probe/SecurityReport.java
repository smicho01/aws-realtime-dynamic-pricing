package com.severinu.dynamicpricing.probe;

import java.util.List;

/** Results of one security run, in the order the attempts were made. */
public record SecurityReport(List<AttemptResult> attempts) {

    public long breaches() {
        return count(AttemptResult.Outcome.BREACH);
    }

    public long blocked() {
        return count(AttemptResult.Outcome.BLOCKED);
    }

    private long count(AttemptResult.Outcome outcome) {
        return attempts.stream().filter(result -> result.outcome() == outcome).count();
    }
}
