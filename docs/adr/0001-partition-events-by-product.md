# 0001. Partition the events stream by product id

Status: Accepted, 2026-12-08

## Context

Shopper events (view, cart, order) go to one Kinesis Data Stream. The demand counter and the
pricing job work per product. Kinesis keeps order only within a shard, and the partition key
decides the shard.

## Decision

The partition key is `productId`, for shopper events and for `price_changed` events.

## Consequences

- All events of one product land in one shard, in order. The demand counter never merges counts
  across shards, and the `price_changed` events of one product arrive in the order they happened.
- A viral product makes a hot shard: one shard takes 1,000 records or 1 MB per second. With one
  shard today this changes nothing; with more shards a single product could still not use more
  than one. That is the price of ordering per product and is accepted for a shop with many
  products.
- A random key would spread the load evenly but lose the per-product order.
