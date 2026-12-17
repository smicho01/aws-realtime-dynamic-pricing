# 0017. Rate limits in two layers: per address at the edge, per client in the API

Status: Accepted, 2026-12-16

## Context

Authentication (ADR 0012) decides who may call the API, not how much. A client with a valid
token, or anyone hammering the endpoint without one, could still drive cost (Kinesis, Lambda,
DynamoDB) and crowd out other callers. Fake demand cannot move prices (ADR 0015), but it still
costs money. Once a shop is admitted with a wide address range, or the whole internet, the
API also faces common web attacks.

Two different keys matter:

- **The address** sees everything, with or without a token, but a shop's backend sends all of
  its traffic from a few addresses, and several callers may share one.
- **The client** (the `client_id` of a verified token) is exactly one caller, but it is known
  only after the token check, which a firewall in front of the load balancer cannot do.

## Decision

- **AWS WAF on the load balancer** (ADR 0016), per environment:
  - a rate-based rule per address over any 5 minutes (`WafRequestsPerIpPer5Minutes`, 3,000 by
    default), answering `429` with `Retry-After: 60`,
  - AWS managed rule groups: Amazon IP reputation list, known bad inputs (Log4Shell and similar
    patterns), and the common rule set, with its 8 KB body rule only counting because a batch
    of events can be larger (the API limits and validates batches itself).
- **A token bucket per client in the API**, right after the token check and keyed by the
  token's `client_id`: `burst` requests at once, refilled at `requests-per-minute` (100 and 600
  by default, `app.rate-limit` in the jar's settings). Above it: `429` with `Retry-After` and a
  problem detail. One warning per client and minute in the log.
- Both layers answer `429` with `Retry-After`, so a client needs one retry rule. The contract
  documents `429` on every operation (version 2.1, an additive change). The traffic generator
  waits for `Retry-After` and sends the same batch again.

Rejected: an API Gateway usage plan (would replace the load balancer path of ADR 0016) and a
shared store for the buckets (Redis or DynamoDB: more cost and latency for one instance).

## Consequences

- Floods without a token stop at the edge and never reach the instance; a single client cannot
  starve the others.
- The web ACL costs about 5 USD a month plus 1 USD per rule (four rules), prorated by the hour
  and only while the environment exists, plus 0.60 USD per million requests. Request logging is
  off (it costs per GB); CloudWatch metrics and sampled requests are free and on the dashboard.
- The buckets live in the memory of one instance: a restart resets them, and a second instance
  would double every client's share. Moving to several instances means moving the buckets to a
  shared store.
- A managed rule can in rare cases block a legitimate request. Sampled requests in the WAF
  console show which rule matched; that rule can then be set to count only.
