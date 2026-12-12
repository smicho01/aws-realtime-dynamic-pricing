# 0007. Optimistic locking, price history in the same transaction

Status: Accepted, 2026-12-12

## Context

The pricing job reads all products, decides and writes. A slow run, a retry or a manual change
could overwrite a newer price. The shop UI needs the history of prices for a chart.

## Decision

Each product item carries a `version`. The price update is conditional on the version read at the
start of the run and increments it. The same `TransactWriteItems` puts a row in the
`price-history` table (product id and change time to the millisecond, TTL 7 days). A canceled
transaction whose reason is `ConditionalCheckFailed` counts as a conflict and the product is
priced again in the next run. After the write, a `price_changed` event with a deterministic id
(product id and version) goes to the stream.

## Consequences

- No lost updates, and the history can never disagree with the price.
- The event is published after the write, not in the same transaction. If publishing fails, the
  price and history are right but the audit trail misses that change; this is logged as an
  error. An outbox through DynamoDB Streams would close the gap and is listed as a later upgrade.
- The history table answers chart queries for 7 days; longer history comes from the data lake.
