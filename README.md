# Realtime Dynamic Pricing

An online shop that adjusts product prices to current demand, the way airlines and hotels do.
When a product suddenly becomes popular, its price rises within safe limits. When interest
fades, the price returns towards its base price. The same demand signal powers a
"trending products" list.

> **Status:** under construction. The build follows [docs/plan.md](docs/plan.md), one small step at a time.

## The business story

Shops usually set prices by hand, once a day at best. Demand does not wait that long: a product
mentioned by an influencer can sell out in an hour at a price that was set for a quiet Tuesday.

This project reacts within a minute. Every page view, add-to-cart and order is streamed as an
event. A demand score per product is computed over the last 15 minutes and compared with the
product's normal level. The price follows the score, but only inside guardrails:

| Rule | Value |
|---|---|
| Demand score | views + 3 x add-to-carts + 10 x orders, over 15 minutes |
| Price floor | 90 % of the base price |
| Price ceiling | 130 % of the base price |
| Maximum step | 5 % per change |
| Cooldown | 10 minutes per product |

**Every customer sees the same price.** Prices depend on demand for a product, never on who is
looking at it. There is no per-user personalisation.

**Every price change is explainable.** Each change is stored as an event with its inputs and
reason, so a SQL query can answer "why did this product cost 12 % more at 14:32?".

## Architecture

```
  traffic generator (Python, behaves like shoppers' browsers)
                 |
                 |  GET /products, /products/{id}, /products/trending
                 |  POST /events  (view / cart / order)
                 v
     +-----------------------+   PutRecords (key=productId)   +--------------------------+
     |   Spring Boot API     | -----------------------------> |   Kinesis Data Stream    |
     |   (EC2 or local)      |                                +------------+-------------+
     +-----------+-----------+                                             |
                 | reads prices                      +---------------------+--------------------+
                 v                                   v                                          v
     +-----------------------+         +---------------------------+              +---------------------------+
     |  DynamoDB products    |         |  Lambda demand-counter    |              |  Firehose                 |
     |  (system of record)   |         |  idempotent, DLQ on fail  |              |  S3 (Hive partitions)     |
     +-----------^-----------+         +-------------+-------------+              +-------------+-------------+
                 |                                   v                                          v
                 |                      DynamoDB demand (per minute, TTL)              Glue table -> Athena
                 |                                   |
     +-----------+-----------+                       |
     |  Lambda pricing       | <---------------------+
     |  every minute         | --- price_changed events back to the stream (audit trail)
     +-----------------------+
```

Pricing runs on a schedule rather than on the stream: when interest falls there are no events,
and a stream-triggered function would never run to bring the price back down.

## Tech stack

- Java 21, Spring Boot, AWS SDK for Java v2 (API and Lambdas)
- Python 3 (traffic generator)
- AWS: Kinesis Data Streams, Lambda, DynamoDB, SQS, Amazon Data Firehose, S3, Glue, Athena, EC2, SSM
- CloudFormation, deployed with bash scripts that show a Terraform-style plan before applying
- JUnit 5, Testcontainers, LocalStack

## Repository layout

```
api/            Spring Boot API: catalogue, events, trending
pricing-core/   Pricing rules and guardrails, plain Java, no AWS dependencies
lambdas/        Lambda functions: demand-counter, pricing
traffic/        Traffic generator simulating shoppers
infra/          CloudFormation templates, environment map, seed data
scripts/        Deploy, destroy and helper scripts (bash 3.2 compatible)
docs/           Build plan, deployment guide, command reference, ADRs
```

## Quick start

```bash
export BUDGET_ALERT_EMAIL=you@example.com   # monthly cost alert, kept out of the repository
./scripts/deploy.sh np                      # plan, approve with "yes", apply
./scripts/destroy.sh np                     # remove the environment when you stop working
```

Details in [docs/deployment.md](docs/deployment.md).

## Documentation

- [docs/plan.md](docs/plan.md): step-by-step build plan
- [docs/deployment.md](docs/deployment.md): environments, deploy, destroy, costs
- [docs/commands.md](docs/commands.md): command reference
- [docs/adr/](docs/adr/): architecture decision records

## Origins

The deployment tooling (bootstrap stack, environment map, deploy and destroy scripts with plan
and approval) comes from an earlier learning project,
[kinesis-orders-pipeline](https://github.com/smicho01/kinesis-orders-pipeline), and is reused here
deliberately.
