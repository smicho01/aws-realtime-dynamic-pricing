# 0006. Exactly-once counting with a DynamoDB transaction

Status: Accepted, 2026-12-09

## Context

Kinesis delivers at least once: a retried batch or a client that resends an event brings
duplicates. Counting a duplicate inflates demand and therefore the price.

## Decision

The client creates `eventId` and keeps it on resend. For every event the demand counter runs one
`TransactWriteItems`: a conditional put of the `eventId` into `processed-events` (only if it does
not exist, TTL 24 h) and `ADD 1` to the product's counter for that minute. A duplicate fails the
condition and is skipped. The event source mapping reports partial batch failures, bisects on
error, retries three times and sends what still fails to an SQS dead-letter queue. Records that
are not valid JSON are logged and skipped, not retried forever.

## Consequences

- Every event counts exactly once, within the 24 hour deduplication window.
- Two writes per event cost twice the write capacity of a plain counter; at this volume that is
  cents.
- A wrong event never blocks the shard, and nothing is lost silently: it is either counted,
  skipped with a log line or kept in the dead-letter queue.
