# Scaling

[Polish version](scaling_pl.md) · Related: [deployment.md](../deployment.md),
[web firewall and rate limits](../waf/waf_en.md), [ADRs](../adr/)

The system is sized for a small online shop: tens of thousands of products at most, thousands
of shopper events a minute, price reads from the shop's own backend. Every component was
chosen so that it can grow without a redesign of the data flow; some grow by themselves, some
by changing one parameter, and a few need a structural change. This document lists each
bottleneck, how to recognise that it is near, and what to change.

## Contents

- [The data flow and what scales by itself](#the-data-flow-and-what-scales-by-itself)
- [Bottlenecks, in the order they are reached](#bottlenecks-in-the-order-they-are-reached)
- [Signals that a limit is near](#signals-that-a-limit-is-near)
- [Step 1: parameters only](#step-1-parameters-only)
- [Step 2: structural changes](#step-2-structural-changes)
- [Worked example: 10 million requests a minute](#worked-example-10-million-requests-a-minute)
- [Measure before changing](#measure-before-changing)

## The data flow and what scales by itself

```
shop ─HTTPS─> ALB + WAF ─> API (EC2) ─> Kinesis ─> demand-counter Lambda ─> DynamoDB
                              │                                               ▲
                              └── price reads ────────────────────────────────┤
                                                 pricing Lambda (every minute)┘
```

| Component | Today | Scales by itself? |
|---|---|---|
| Application Load Balancer | one, in all default subnets | Yes, AWS adds capacity with the traffic |
| AWS WAF | runs inside the load balancer | Yes |
| Cognito (tokens) | client credentials, tokens cached for an hour | Yes; clients fetch one token an hour, not one per request |
| API | one EC2 instance (`ApiInstanceType`, default `t3.small`) | **No** |
| Kinesis stream | provisioned, `ShardCount` 1 | **No**, one parameter |
| demand-counter Lambda | 1 concurrent invocation per shard, batches of 100 | Follows the number of shards |
| DynamoDB tables | on-demand | Yes, except a single very hot item (see below) |
| pricing Lambda | once a minute, all products in one run | Up to a point |
| Firehose, S3, Athena | managed | Yes |

## Bottlenecks, in the order they are reached

1. **The API instance.** One instance, one Availability Zone. It is stateless (JWT, no
   sessions) with one exception: the per-client rate limit keeps its token buckets in memory,
   so two instances would each count separately.
2. **Rate limits.** By design they are the first thing a burst meets: 600 requests a minute
   per client (bursts of 100) in the API, 3,000 requests per address in 5 minutes in WAF. A
   shop that sends all events from one backend address reaches the WAF limit at 10 requests a
   second, which is up to 5,000 events a second in batches of 500.
3. **The Kinesis shard.** One shard takes 1,000 records or 1 MB a second. Every event is one
   record, so the stream accepts about 60,000 events a minute. Above it, `PutRecords` returns
   `ProvisionedThroughputExceededException`; the API retries three times and then answers
   `503` for the rejected events, which the shop retries.
4. **demand-counter throughput.** One invocation per shard processes its batch event by event,
   one DynamoDB transaction per event (dedup marker plus counter). Throughput per shard is
   bounded by the transaction latency.
5. **A hot product in DynamoDB.** Demand is counted in one item per product and minute. One
   item lives in one partition, which takes at most 1,000 write units a second; a
   transactional write costs double. A single product therefore tops out around a few hundred
   events a second, no matter how much the table as a whole could take.
6. **The pricing run.** One invocation every minute reads all products (scan), queries each
   one's demand and writes changed prices. Its time grows with the number of products; the
   function has 60 seconds.
7. **Product listing.** `GET /products` reads the whole table. Fine for a catalogue of
   hundreds of products, slow and expensive for hundreds of thousands.

## Signals that a limit is near

All of these are already on the dashboard or in the alarms:

| Signal | Where | Means |
|---|---|---|
| CPU of the API instance, load balancer `TargetResponseTime` | dashboard | the instance is the limit |
| `429` from WAF or the API, `Rate limit exceeded` in the API log | dashboard, [WAF doc](../waf/waf_en.md) | a client hits the rate limits: raise them for that client or split its traffic |
| `ProvisionedThroughputExceeded` retries in the API log, `503` answers | API log | the Kinesis shard is full |
| `IteratorAge` of demand-counter rising (alarm `demand-counter-lag`) | alarm, dashboard | the Lambda cannot keep up with the stream |
| DynamoDB `ThrottledRequests` | CloudWatch, DynamoDB metrics | a hot item or partition |
| pricing run duration close to 60 s | `Pricing run finished` log line | the per-minute run needs splitting |

## Step 1: parameters only

No code change, one deploy each:

| Change | How | Effect |
|---|---|---|
| Bigger API instance | `ApiInstanceType` in `infra/stack.yaml` (add `c7g`/`m7i` sizes to the allowed values) | more requests a second on the same design |
| More shards | `ShardCount` in `infra/environments.json` | +1,000 events a second per shard; demand-counter gets one more concurrent invocation per shard |
| On-demand stream | `StreamMode: ON_DEMAND` instead of `PROVISIONED` | Kinesis follows the traffic without choosing shards |
| Parallel processing per shard | `ParallelizationFactor` (up to 10) on the event source mapping | up to 10 concurrent demand-counter invocations per shard, order kept per product (partition key) |
| Larger batches | `BatchSize`, `MaximumBatchingWindowInSeconds` | fewer invocations for the same events |
| Rate limits | `WafRequestsPerIpPer5Minutes`, `app.rate-limit` | match the agreed peak rate of each shop |

## Step 2: structural changes

When parameters are not enough:

1. **Cache price reads.** Prices change at most once a minute per product (cooldown), so reads
   can be cached for seconds without being wrong for long: an in-process cache in the API
   (a few seconds), or CloudFront in front of `GET /products/*` with a short TTL and the
   `Authorization` header in the cache key policy. In most shops reads are the larger part of
   the traffic, so this removes most of the load from the API and DynamoDB.
2. **Several API instances.** An Auto Scaling group across two Availability Zones behind the
   same target group (or ECS on Fargate), scaling on `RequestCountPerTarget` or CPU. Needed
   with it: the per-client token buckets move to a shared store (DynamoDB conditional updates
   or ElastiCache), the deploy rolls instances instead of restarting one, and the probe
   checks the load balancer instead of the instance address. This also removes the single
   point of failure.
3. **Aggregate before writing.** demand-counter sums the events of a batch per product and
   minute in memory and writes one counter update per product per batch instead of one per
   event; dedup markers stay per event but leave the transaction. This cuts writes to hot
   items by the batch size.
4. **Write sharding for hot products.** Count a product in N items (`p-001#0` .. `p-001#9`,
   chosen at random per write) and let the pricing run add them up. The per-product write
   limit grows N times.
5. **Split the pricing run.** Fan out by category or product range: the scheduled function
   sends one message per slice to SQS (or starts a Step Functions Distributed Map), and
   workers price their slice in parallel. Each slice keeps the same rules.
6. **Product listing.** Paging in the API and a global secondary index by category, so a page
   is a query instead of a scan.
7. **Account limits.** Lambda concurrency (1,000 per Region by default), Kinesis shards per
   account and API rate limits of AWS services are raised by a quota request; plan them
   before a known peak.

## Worked example: 10 million requests a minute

About 167,000 requests a second. The first question is what kind of requests they are:

- **Events.** The API accepts up to 500 events per request. 10 million events a minute from
  shop backends is about 20,000 requests a minute, which one larger instance handles; the
  stream needs about 170 shards (or on-demand mode) and the counter needs aggregation per
  batch (step 2.3) plus write sharding for the top products (2.4).
- **Price reads.** Served from a cache (2.1), almost none reach the API or DynamoDB; the
  rest is spread over an Auto Scaling group (2.2).
- **Edge.** The load balancer and WAF scale by themselves; the per-address WAF limit is set
  per shop, AWS Shield Standard absorbs network floods, and Shield Advanced is added if the
  API is opened to the whole internet.
- **Pricing.** Unchanged per product; for a large catalogue the run is split (2.5).

Nothing in the data flow changes: the same events, the same stream, the same rules. Only the
number of copies of each part and two caches change.

## Measure before changing

Before any of these changes, measure the real limit with a load test against `np` (for
example k6 or Gatling from an EC2 instance in the same Region, with the WAF limit raised for
that address), watch the signals above, and change only the part that saturates first.
