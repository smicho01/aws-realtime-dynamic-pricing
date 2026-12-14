# 0015. Fake demand: count once per session, hold rises not backed by orders

Status: Accepted, 2026-12-14

## Context

Prices follow a demand score of views, add-to-carts and orders. Views and carts cost nothing to
send, so a script with a valid client could push any price to the ceiling within an hour. The
guardrails of the pricing engine limit how far and how fast a price moves, not whether the demand
behind it is real. Authentication does not help either: a real client can be scripted.

## Decision

- **Count once per session in the demand-counter.** A view or cart counts at most once per
  session, product, type and 15-minute window. The counting transaction of ADR 0006 gets one more
  conditional put, a session marker in `processed-events` (30 minutes TTL). The cancellation
  reasons tell a repeat from a duplicate. Same table, same transaction: no new resource, and it
  holds under Kinesis retries. Orders have no marker: each one is a purchase, already deduplicated
  by its event id.
- **Anomaly guard in the pricing engine.** A bot can rotate session ids, so dedup alone is not
  enough. From 2 times the baseline, a rise needs at least 5 % of the score from orders;
  otherwise the decision is `HELD_ANOMALY`: price kept, decreases allowed, reason logged. Orders
  weigh 10 times a view and are the one signal that costs the attacker money. The guard lives in
  `pricing-core`, a pure function with 100 % test coverage, not in the Lambda.
- **Thresholds:** 2 times, because with elasticity 0.10 the target reaches the ceiling at 4 times
  and below 2 times it is at most +10 %. 5 %, because normal shoppers bring 10 to 15 % of the
  score from orders.
- **Observability without a product dimension** (step 22c): one custom metric per product would
  cost about 0.30 USD each per month, so metrics are account-wide and the product id is in the
  log line.

## Consequences

- A bot from one session adds at most one view per product every 15 minutes. A bot that rotates
  sessions can raise demand, but not the price, unless it also buys.
- Small products can be held on a real but order-less surge; the next orders release the rise.
- Bursts of views alone no longer raise prices in the demo; the demo uses orders.
- The demand score, and so trending, still counts views from rotated sessions. Per-client rate
  limiting (step 23) is the next layer.
- The session id is trusted as sent by the client. It is anonymous, never a person.
