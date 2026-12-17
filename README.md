# Realtime Dynamic Pricing

An online shop where prices react to how many people want a product, like plane tickets or
taxi fares at rush hour.

## What it does, in plain words

1. **Shoppers view, add to cart and buy.** Every action is an event. The API sends it to a
   Kinesis stream.
2. **A Lambda counts the events** per product and minute in DynamoDB. Every event counts
   exactly once, even when it arrives twice, and a view or add-to-cart counts once per shopper
   session and product every 15 minutes, so a script repeating itself adds nothing.
3. **Every minute, another Lambda looks at the last 15 minutes** and compares the demand with
   what is normal for that product. An order weighs 10, an add-to-cart 3, a view 1.
4. **High demand raises the price, no demand lowers it**, always inside guardrails: at most 5 %
   per change, at most once per 10 minutes, always between 90 % and 130 % of the base price.
   A surge of views without orders behind it does not raise the price: it looks like a bot.
5. **Trending uses the same signal.** The pricing Lambda stores each product's demand score,
   and `GET /products/trending` lists the products with the highest score.
6. **Every price change is recorded** as a `price_changed` event with a one-sentence reason.
   Later all events land in a data lake (S3 + Athena), so you can ask "why did the price jump
   at 14:32?".

In one line: **shopper events → demand counts → a price decision every minute, with guardrails
→ an audit trail of every change.**

![Architecture of v1.0](docs/diagrams/architecture-current.png)

*Architecture of v1.0, source in
[docs/diagrams/architecture-current.drawio](docs/diagrams/architecture-current.drawio).*

**Animated walk-through:** [how demand shapes prices](https://smicho01.github.io/aws-realtime-dynamic-pricing/demo-animation/pricing-demo-animation.html),
step by step through the real flow: an order surge, a bot attack that moves nothing, a quiet
period that brings the price back, and the analytics path. A single HTML file with no
dependencies, in [docs/demo-animation/](docs/demo-animation/pricing-demo-animation.html).

> **Status:** v1.0. Built step by step along [docs/plan.md](docs/plan.md); the next planned
> phase (v1.1) adds ML-based anomaly detection on the demand metrics.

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
| Repeat views and carts | count once per session, product and 15 minutes |
| Anomaly guard | from 2 x the normal demand, a rise needs at least 5 % of the score from orders |

These are the production rules, used in `pr`. `np` runs a faster mode (`PricingMode: demo`):
1 minute cooldown and 10 % steps, so a change in demand shows on the price within minutes when
testing. Floor, ceiling and the demand score stay the same.

**Every customer sees the same price.** Prices depend on demand for a product, never on who is
looking at it. There is no per-user personalisation.

**Fake demand does not move prices.** Views and add-to-carts cost nothing to send, so a bot
could push a price to the ceiling. Two defences stop it: repeats from one session are counted
once, and a big surge must be backed by orders, which cost real money. A held rise is logged
with its reason, and two alarms email: `demand-spike` when one product gets unusually many
events (bot or real hit), `demand-anomalies-held` when the surge has no orders behind it (a bot).
See [docs/security.md](docs/security.md#fake-demand) and ADR 0015.

**Every price change is explainable.** Each change is stored as an event with its inputs and
reason, so a SQL query can answer "why did this product cost 12 % more at 14:32?".

## Architecture

```
  traffic generator (Python, behaves like shoppers' browsers)       Cognito user pool
                 |  ----- client credentials: one access token per hour ---->  (OAuth2, scopes)
                 |  every call: Authorization: Bearer <JWT>
                 |  GET /products, /products/{id}, /products/trending,
                 |      /products/{id}/demand, /products/{id}/price-history
                 |  POST /events  (view / cart / order)
                 v
     https://api.<env>.<zone>   Route 53 -> Application Load Balancer (TLS, ACM certificate)
                 |                          + AWS WAF (rate limit per address, managed rules)
                 |  HTTP inside the VPC, port 8080 open only to the load balancer
                 v
     +-----------------------+   PutRecords (key=productId)   +--------------------------+
     |   Spring Boot API     | -----------------------------> |   Kinesis Data Stream    |
     |   (EC2 or local)      |                                +------------+-------------+
     +-----------+-----------+                                             |
                 | reads prices                      +---------------------+--------------------+
                 v                                   v                                          v
     +-----------------------+         +---------------------------+              +---------------------------+
     |  DynamoDB products    |         |  Lambda demand-counter    |              |  Firehose                 |
     |  (system of record)   |         |  idempotent, DLQ on fail  |              |  S3 (hourly partitions)   |
     +-----------^-----------+         +-------------+-------------+              +-------------+-------------+
                 |                                   v                                          v
                 |                      DynamoDB demand (per minute, TTL)              Glue table -> Athena
                 |                                   |
     +-----------+-----------+                       |
     |  Lambda pricing       | <---------------------+
     |  every minute         | --- price_changed events back to the stream (audit trail)
     +-----------------------+
```

Every call to the API carries a short-lived JWT access token of the caller's own Cognito app
client (OAuth2 client credentials), with scopes per endpoint group; no secret or token ever
reaches a browser ([ADR 0012](docs/adr/0012-api-authentication-with-cognito-client-credentials.md)).
The API is served only over HTTPS on the project's own domain; the TLS private key is held by
AWS Certificate Manager and never touches a machine we run
([ADR 0016](docs/adr/0016-https-with-acm-and-a-load-balancer.md)). AWS WAF in front of it limits
every address and blocks common attacks, and the API limits every client by its token
([ADR 0017](docs/adr/0017-rate-limits-at-the-edge-and-per-client.md)).

Pricing runs on a schedule rather than on the stream: when interest falls there are no events,
and a stream-triggered function would never run to bring the price back down.

## Operations

- **Alarms by email** (SNS): Lambda errors, dead-letter queue, stream lag, API health, a
  security breach found by the probe, demand spikes and held rises. What to do for each:
  [deployment.md, runbook](docs/deployment.md#alarms-and-alerts).
- **Dashboard** per environment: traffic, prices, demand, Lambda health, firewall blocks.
- **Tracing** with OpenTelemetry and AWS X-Ray, from the API through Kinesis to the Lambdas
  ([snapshots](docs/tracing/)).
- **Security probe**: a Lambda inside the VPC attacks the API every 6 hours (no token, forged
  and expired tokens, `alg: none`, foreign origin, ...) and raises an alarm if anything gets
  through ([ADR 0014](docs/adr/0014-observability-in-free-tiers-with-opentelemetry-and-a-live-probe.md)).
- **Scaling**: what grows by itself, the bottlenecks in the order they are reached and how to
  remove each ([docs/scaling/](docs/scaling/scaling_en.md)).

## Tech stack

- Java 21, Spring Boot, AWS SDK for Java v2 (API and Lambdas)
- Python 3 (traffic generator)
- AWS: Kinesis Data Streams, Lambda, DynamoDB, SQS, Amazon Data Firehose, S3, Glue, Athena, EC2, SSM, Cognito, Elastic Load Balancing, Certificate Manager, Route 53, WAF, CloudWatch, SNS, EventBridge Scheduler, X-Ray
- OpenTelemetry (API and Lambdas)
- Spring Security OAuth2 resource server (JWT), React + Vite demo UI
- CloudFormation, deployed with bash scripts that show a Terraform-style plan before applying
- JUnit 5, Testcontainers, LocalStack

## Repository layout

```
api/            Spring Boot API: catalogue, events, trending; Postman collection in api/postman/
pricing-core/   Pricing rules and guardrails, plain Java, no AWS dependencies
lambdas/        Lambda functions: demand-counter, pricing, api-probe
traffic/        Traffic generator simulating shoppers
ui/             Demo shop UI (React, Vite) with a token-adding dev proxy
infra/          CloudFormation templates, environment map, seed data
scripts/        Deploy, destroy and helper scripts (bash 3.2 compatible)
docs/           Build plan, how-to recipes, deployment guide, command reference, ADRs
```

## Quick start

```bash
export BUDGET_ALERT_EMAIL=you@example.com   # monthly cost alert, kept out of the repository
export DNS_ZONE_NAME=pricing.example.com    # DNS zone for the API hostname (docs/deployment.md)
./scripts/check.sh                          # build, all tests and lint before a push
./scripts/deploy.sh np                      # plan, approve with "yes", apply
./scripts/check-dns.sh                      # once: NS records to add at your registrar
./scripts/check-auth.sh np                  # tokens and API authentication end to end
./scripts/check-tls.sh np                   # HTTPS, certificate, TLS versions, web firewall
./scripts/check-rate-limits.sh np           # firewall rules and per-client limit
./scripts/generate-traffic.sh np --hot-product p-007   # simulated shoppers
./scripts/generate-traffic.sh np --bot-product p-019 --bot-rotate-sessions   # a bot: price held, alarm email
./scripts/run-ui.sh np                      # demo UI on http://localhost:5173
./scripts/athena-query.sh np "SELECT type, count(*) FROM events GROUP BY type"   # data lake
./scripts/athena-saved-query.sh np                    # saved business queries (funnel, revenue, ...)
./scripts/destroy.sh np                     # remove the environment when you stop working
```

Details in [docs/deployment.md](docs/deployment.md).

## Documentation

- [docs/plan.md](docs/plan.md): step-by-step build plan
- [docs/how-to.md](docs/how-to.md): recipes for common jobs (set up, working session, checks, demo, connect a shop, remove everything)
- [docs/deployment.md](docs/deployment.md): environments, deploy, destroy, costs
- [docs/commands.md](docs/commands.md): command reference
- [api/postman/](api/postman/dynamic-pricing.postman_collection.json): Postman collection (token from Cognito, then the API), environment from `scripts/postman-env.sh`
- [docs/api/openapi.yaml](docs/api/openapi.yaml): API contract (OpenAPI 3.1), also served at `/v3/api-docs` and `/swagger-ui.html` (not in pr)
- [docs/adr/](docs/adr/): architecture decision records
- [docs/integration.md](docs/integration.md): how a real shop plugs in (events, prices, price_changed)
- [docs/security.md](docs/security.md): how the API is secured (Cognito JWT, scopes, secrets), other controls, known limits
- [docs/tracing/](docs/tracing/): X-Ray Trace Map snapshots, each element explained (EN, PL)
- [docs/waf/](docs/waf/waf_en.md): web firewall and rate limits, what each rule stops and how to test it (EN, [PL](docs/waf/waf_pl.md))
- [docs/scaling/](docs/scaling/scaling_en.md): bottlenecks in the order they are reached, how to spot them and what to change (EN, [PL](docs/scaling/scaling_pl.md))

## Origins

The deployment tooling (bootstrap stack, environment map, deploy and destroy scripts with plan
and approval) comes from an earlier learning project,
[kinesis-orders-pipeline](https://github.com/smicho01/kinesis-orders-pipeline), and is reused here
deliberately.
