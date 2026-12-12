# 0003. Count demand on the stream, set prices on a schedule

Status: Accepted, 2026-12-08

## Context

Prices must rise with demand and fall back when interest fades. A single Lambda on the stream
could count events and reprice in one place.

## Decision

Two functions:
- `demand-counter`, triggered by the stream, only counts events per product and minute.
- `pricing`, triggered by EventBridge Scheduler every minute, reads the last 15 minutes of
  demand for every product and decides the price.

## Consequences

- When interest falls there are no events, so a stream-triggered function would never run and
  prices would stay high. The scheduled job sees quiet products too and lowers them.
- No feedback loop: the pricing job writes `price_changed` to the stream, and the counter
  ignores it instead of reacting to its own output.
- A price reacts within a minute, not instantly. With a cooldown of 1 to 10 minutes per product
  nothing is lost.
- The schedule fires with a few milliseconds of jitter, so the cooldown is counted from the
  minute of the last change, not the exact millisecond.
