# Build Plan: Demand-Based Dynamic Pricing

A step-by-step plan for building the demand-based dynamic pricing shop. Every step is small,
ends with something you can deploy or run, and is verified before the next one starts.

Reference project: [kinesis-orders-pipeline](https://github.com/smicho01/kinesis-orders-pipeline)
(tag `v1.0`), called "the reference" below.

## Contents

- [How to use this plan](#how-to-use-this-plan)
- [Decisions to make before coding](#decisions-to-make-before-coding)
- [Target architecture v1](#target-architecture-v1)
- [Phase A: Foundations](#phase-a-foundations) (steps 1 to 4)
- [Phase B: Catalogue and API](#phase-b-catalogue-and-api) (steps 5 to 7)
- [Phase C: Events and demand](#phase-c-events-and-demand) (steps 8 to 10)
- [Phase D: Pricing](#phase-d-pricing) (steps 11 to 13)
- [Phase E: Shop integration and demo](#phase-e-shop-integration-and-demo) (steps 14 to 16)
- [Phase F: Analytics](#phase-f-analytics) (steps 17 and 18)
- [Phase G: Quality and story](#phase-g-quality-and-story) (steps 19 to 23)
- [Phase H (v1.1): AI anomaly detection on AWS](#phase-h-v11-ai-anomaly-detection-on-aws) (steps 24 to 26)
- [Later upgrades (optional)](#later-upgrades-optional)
- [Costs and cleanup](#costs-and-cleanup)

## How to use this plan

- One step at a time. Each step lists its goal, what to reuse from the reference,
  the AWS resources it adds and how to verify it.
- After each step: run the verification, paste the output, confirm, then update
  `README.md`, `docs/commands.md` and `docs/deployment.md`.
- Deploy to `np` only. `pr` is created once at the end (step 23) to prove the protected flow.
- Run `./scripts/destroy.sh np` at the end of a working session if you will not continue
  for a few days (see [Costs and cleanup](#costs-and-cleanup)).

## Decisions to make before coding

Each decision becomes a short ADR in `docs/adr/`. Recommendations are given, the final
call is yours.

| # | Decision | Recommendation | Why |
|---|---|---|---|
| 1 | Repository name | `realtime-dynamic-pricing` | Matches the project name, says what it does. |
| 2 | Kinesis partition key | `productId` | All events of one product land in one shard, in order. Counters per product need no cross-shard merging. A viral product makes a hot shard, which is exactly the trade-off worth documenting. |
| 3 | Lambda language | Java 21 with SnapStart for the counters and pricing Lambdas | Pricing rules are the core domain; writing them in Java with JUnit plays to your strengths. SnapStart removes most of the cold start. The reference used Python, which is simpler to package; that is the honest alternative. |
| 4 | One Lambda or two | Two: a stream Lambda that only counts demand, and a scheduled Lambda that sets prices | See the note below. |
| 5 | Infrastructure as code | CloudFormation, like the reference | The scripts, change set plan and environment map already work. Switching to CDK or Terraform is a separate learning project. |
| 6 | API hosting | EC2 + SSM, copied from the reference | Already solved. Fargate or Lambda behind API Gateway is a later upgrade. |

**Why prices are set by a scheduled Lambda, not the stream Lambda.** The brief says prices
return to the base price when interest falls. When interest falls, there are no events, and a
stream-triggered Lambda is never invoked, so the price would stay high forever. A pricing job
that runs every minute sees every product, including quiet ones. It also removes a feedback
loop: the stream Lambda would otherwise read its own `price_changed` events. With a 10 minute
cooldown, a one-minute schedule loses nothing.

## Target architecture v1

```
traffic generator (Python) --HTTP--> API (Spring Boot on EC2)
                                       |  GET  /products, /products/{id}, /products/trending
                                       |  POST /events (view / cart / order)
                                       v
                       Kinesis Data Stream (partition key: productId)
                  +--------------------+---------------------+
                  v                                          v
   Lambda demand-counter                        Firehose -> S3 (Hive partitions)
   (idempotent, DLQ on failure)                    -> Glue table -> Athena
                  |                                          ^
                  v                                          |
   DynamoDB demand (productId, minute bucket, TTL)          |
                  ^                                          |
                  | reads last 15 minutes                    |
   Lambda pricing (every minute, scheduled) ----------------+  price_changed events
                  |                                             written to the stream
                  v
   DynamoDB products (basePrice, currentPrice, stock, demandScore, priceUpdatedAt, version)
```

DynamoDB `products` is the system of record for products and prices.

---

## Phase A: Foundations

### Step 1. Repository, structure and business story

**Goal:** an empty but well-organised repository that explains what will be built.

**Reuse:** layout of the reference (`api/`, `infra/`, `scripts/`, `docs/`), `.gitignore`,
the README section order, the Roadmap idea (here it becomes this plan).

**Create:**
- Repository `realtime-dynamic-pricing` (private until the first working end to end flow).
- Folders: `api/`, `lambdas/`, `infra/`, `scripts/lib/`, `traffic/`, `docs/adr/`.
- `README.md`: business story (airline and hotel pricing for a shop), same price for everyone,
  guardrails, architecture sketch, "status: under construction".
- `docs/adr/0000-template.md` and ADRs for decisions 2 to 4 above.

**AWS resources:** none.

**Verify:** `git log` shows the first commit; README renders on GitHub.

### Step 2. Bootstrap stack and scripts

**Goal:** the deploy and destroy tooling works for the new project before any real resource exists.

**Reuse (copy, then adapt):**
- `scripts/lib/common.sh`: change `PROJECT_NAME` to `realtime-dynamic-pricing`. Everything else stays.
- `scripts/deploy.sh`: keep `show_plan`, `deploy_stack`, red alerts, protected environments,
  `--auto-approve`. For now remove the Lambda packaging, jar upload and SSM restart parts;
  they come back in steps 7 and 9.
- `scripts/destroy.sh`: unchanged apart from the bucket output name.
- `infra/bootstrap.yaml`: rename the bucket to `realtime-dynamic-pricing-artifacts-${AWS::AccountId}-${AWS::Region}`.

**AWS resources:** S3 artifacts bucket (bootstrap stack).

**Verify:**
- `bash -n scripts/*.sh` and `shellcheck scripts/*.sh scripts/lib/*.sh` pass.
- Scripts run under macOS bash 3.2 (`/bin/bash --version`).
- `./scripts/deploy.sh np` shows a plan with one green `+ create`, `yes` applies it.

### Step 3. Environment map and an empty environment stack

**Goal:** `np` and `pr` exist as configuration; `np` deploys as a nearly empty stack.

**Reuse:** `infra/environments.json` (np unprotected, pr protected), the `Parameters` block of
`infra/stack.yaml` (`ProjectName`, `Environment` with the `^[a-z]{2,4}$` pattern, `LogRetentionDays`).

**Create:** `infra/stack.yaml` with one cheap placeholder resource (an SSM parameter
`/realtime-dynamic-pricing/np/version`), because a stack needs at least one resource.
Tags `Project` and `Environment` come from `deploy.sh`.

**AWS resources:** SSM parameter.

**Verify:**
- Deploy `np`: plan, `yes`, outputs table.
- Deploy again: "No changes. Stack ... is up to date."
- `./scripts/destroy.sh np`, then deploy again (a full cycle proves the scripts).
- `./scripts/deploy.sh pr --auto-approve` is refused.

### Step 4. ADRs and docs skeleton

**Goal:** documentation structure that every later step only extends.

**Reuse:** `docs/deployment.md` and `docs/commands.md` structure and tone from the reference
(contents list, "Choose the environment first", one section per service).

**Create:** both files with the CloudFormation sections filled in; the rest as headings.

**AWS resources:** none.

**Verify:** links in the contents lists work on GitHub.

---

## Phase B: Catalogue and API

### Step 5. DynamoDB `products` table and seed script

**Goal:** about 30 products with base prices, stock and categories in DynamoDB.

**Reuse:** naming convention `${ProjectName}-${Environment}-<name>`, `DeletionPolicy` thinking
from the reference (data resources).

**Create:**
- `ProductsTable`: partition key `productId` (string), on-demand billing, point-in-time
  recovery, `DeletionProtectionEnabled` driven by a parameter (true for `pr`).
- `infra/seed/products.json` (30 products, 5 categories, realistic base prices).
- `scripts/seed-products.sh <env>`: reads the JSON with `jq`, writes with
  `aws dynamodb batch-write-item` in chunks of 25 (the API limit). Sets
  `currentPrice = basePrice`, `version = 0`.

**AWS resources:** DynamoDB table.

**Verify:**
- `aws dynamodb scan --table-name realtime-dynamic-pricing-np-products --select COUNT` returns 30.
- Running the seed twice does not create duplicates (same keys overwrite).
- `destroy.sh` lists the table in red.

### Step 6. API: read the catalogue

**Goal:** `GET /products` and `GET /products/{id}` return products from DynamoDB, running locally.

**Reuse from `api/`:** `pom.xml` (Spring Boot, Java 21, AWS SDK v2 BOM, Jackson 3, virtual threads),
`StartupInfoLogger` (version from `pom.xml` in the startup log), `*Properties` + `*Config`
pattern, configuration via `APP_ENVIRONMENT`, `application.yml` layout, `http/*.http` files.

**Create:** `ProductController`, `ProductRepository` (DynamoDB Enhanced Client), `Product` record,
`ProductNotFoundException` mapped to 404 with a problem detail body. Prices as `BigDecimal`,
stored as numbers in DynamoDB, never `double`.

**AWS resources:** none new (local API reads `np` with your local credentials).

**Verify:**
- `./mvnw test` passes (unit tests for the controller with a mocked repository).
- `curl localhost:8080/products | jq length` returns 30.
- `curl -i localhost:8080/products/does-not-exist` returns 404.

### Step 7. API on EC2

**Goal:** the API runs in AWS like in the reference.

**Reuse:** `ApiSecurityGroup`, `ApiRole`, `ApiInstanceProfile`, `ApiInstance` with
`CreationPolicy` + `cfn-signal`, systemd unit, SSM instead of SSH, `ApiAllowedCidr` detection,
jar upload and SSM restart blocks from `deploy.sh`.

**Change:** IAM policy now allows `dynamodb:GetItem`, `Query`, `Scan` on the products table only.

**AWS resources:** EC2 instance, security group, IAM role and instance profile.

**Verify:**
- `curl http://<ApiUrl>/actuator/health` returns `UP`.
- `curl http://<ApiUrl>/products | jq length` returns 30.
- A second deploy restarts the API through SSM and reports "API restarted and healthy."

---

## Phase C: Events and demand

### Step 8. Kinesis stream and `POST /events`

**Goal:** shopper events (view, cart, order) go from the API into Kinesis.

**Reuse:** `OrdersStream` resource (renamed `EventsStream`), `OrderEventPublisher` with
PutRecords retries of only the rejected records (exponential backoff + full jitter),
`BatchPublishResult`, `scripts/read-stream.sh`.

**Create:**
- Event schema with `eventId` (UUID, set by the client), `type`, `productId`, `sessionId`,
  `occurredAt`, `schemaVersion`. Validation with Bean Validation.
- `POST /events` accepts a single event or a batch; returns 202.
- Partition key: `productId` (ADR from the decisions table).

**AWS resources:** Kinesis Data Stream (1 shard, provisioned).

**Verify:**
- `POST /events` with a valid event returns 202; an invalid one returns 400.
- `./scripts/read-stream.sh np` shows the decoded events.

### Step 9. `demand` table and the demand-counter Lambda

**Goal:** per-product, per-minute counters of views, carts and orders.

**Reuse:** `ConsumerFunction` + `ConsumerEventSourceMapping` (batch size, batching window,
`BisectBatchOnFunctionError`), structured JSON logging and the poison pill handling idea from
`handler.py`, `aws cloudformation package` step in `deploy.sh`, log group with retention.

**Create:**
- `DemandTable`: partition key `productId`, sort key `minute` (`2026-12-08T14:54`),
  attributes `views`, `carts`, `orders`, TTL `expiresAt` (2 hours).
- `ProcessedEventsTable`: key `eventId`, TTL 24 hours, for idempotency.
- Lambda `demand-counter` (Java 21, SnapStart): for each record, one `TransactWriteItems`
  with a conditional put of `eventId` (fails if it already exists) and an `ADD` on the counter.
  A duplicate delivery fails the condition and is skipped, so nothing is counted twice.
- Event source mapping with a filter that drops `price_changed` events, and
  `FunctionResponseTypes: ReportBatchItemFailures` so only failed records are retried.
- On-failure destination: SQS DLQ. `scripts/replay-dlq.sh <env>` to inspect it.

**AWS resources:** 2 DynamoDB tables, Lambda, event source mapping, SQS queue, log group.

**Verify:**
- Send 10 view events for one product; the current minute shows `views = 10`.
- Send the same 10 events again (same `eventId`); the count stays 10.
- Send a malformed record with `aws kinesis put-record`; it is logged and skipped, the batch continues.
- Logs Insights query from the reference adapted to the new log fields.

### Step 10. Trending products (first version)

**Goal:** `GET /products/trending` shows what is hot, before pricing exists.

**Create:** a temporary implementation in the API that queries the last 15 minute buckets for
each product (30 queries, fine at this scale) and sorts by demand score. It gets replaced in
step 13 by the score that the pricing job stores.

**Verify:** send many events for one product; it moves to the top within seconds.

---

## Phase D: Pricing

### Step 11. Pricing rules as plain Java, with unit tests

**Goal:** the pricing logic is correct before it touches AWS.

**Create:** module `pricing-core` (no AWS dependencies):
- `DemandScore`: `views + 3 x carts + 10 x orders` over 15 minutes.
- `PriceCalculator`: compares the score with the product's baseline, returns a target multiplier.
- `Guardrails`: floor 90 %, ceiling 130 % of base price, max step 5 % per change,
  cooldown 10 minutes, rounding to 2 decimals (`RoundingMode.HALF_UP`).
- Optional: low stock + high demand pushes the target higher (fare classes).
- Every decision returns a `PricingDecision` with the inputs and a human readable reason,
  so the audit trail can explain it.

**Verify:** JUnit 5 + AssertJ, parameterised tests for each guardrail, edge cases (zero
baseline, exactly at the ceiling, cooldown boundary). Aim for full branch coverage of this module.

### Step 12. Scheduled pricing Lambda

**Goal:** prices follow demand in AWS.

**Create:**
- Lambda `pricing` (Java 21, SnapStart) using `pricing-core`.
- Trigger: a schedule every minute (`AWS::Scheduler::Schedule` or an `AWS::Events::Rule` with
  `rate(1 minute)`). This is only a timer, not the EventBridge event bus upgrade listed later.
- For each product: read the last 15 buckets, compute the decision, and if the price changes,
  `UpdateItem` with a condition on `version` (optimistic locking), so two runs never overwrite
  each other.
- After a successful update, put a `price_changed` event (old price, new price, score, reason)
  onto the stream with `productId` as partition key.
- Baseline v1: a `baselineDemand` attribute per product from the seed file.

**Honest trade-off:** the DynamoDB update and the Kinesis put are two separate writes. If the put
fails after the update, the audit trail misses one change. v1 retries the put and logs loudly;
a correct fix is an outbox via DynamoDB Streams (listed under later upgrades).

**AWS resources:** Lambda, schedule, IAM role, log group.

**Verify:**
- Send a burst for one product: its price rises by at most 5 % per run and at most once per 10 minutes.
- Stop the burst: the price steps back towards the base price.
- `read-stream.sh` shows `price_changed` events.

### Step 13. Trending from the pricing job

**Goal:** trending and pricing use the same signal.

**Change:** the pricing Lambda writes `demandScore` and `scoreUpdatedAt` onto each product
(only when the score changed, without touching `version`). `GET /products/trending?limit=10`
scans the 30 products, leaves out those without demand and sorts by score. Step 10 was
skipped, so there are no older queries to remove.

**Verify:** trending order matches the scores in DynamoDB.

**13b. Demo mode.** Stack parameter `PricingMode` (`standard` or `demo`, set per environment in
`environments.json`, `PRICING_MODE` overrides it for one deploy). Demo sets the Lambda variables
`PRICING_COOLDOWN_MINUTES=1` and `PRICING_MAX_STEP_PERCENT=10`; standard keeps 10 and 5. A
CloudFormation rule refuses demo in `pr`.
Verify: a burst raises the price by 10 % per minute up to the ceiling; `PRICING_MODE=standard`
deploy brings back 5 % and 10 minutes.

**13c. Demand chart data.** `GET /products/{id}/demand?minutes=60` (1 to 120, the TTL of the
demand table) returns views, carts, orders and score per minute, quiet minutes as zeros, 404 for
an unknown product. The API role gets `Query` on the demand table.
Verify: after a burst, the current minute shows the burst and the score matches the pricing.

**13d. Price history.** Table `price-history` (productId, changedAt with three decimals, 7 days
TTL), written by the pricing Lambda in the same `TransactWriteItems` as the price, and
`GET /products/{id}/price-history?hours=24` (1 to 168) with base price, current price and the
changes oldest first.
Verify: after a burst, the table, the API and the `price_changed` events show the same changes.

---

## Phase E: Shop integration and demo

### Step 14. Shop integration contract

**Goal:** a real shop can plug in. The demo parts (seed data, traffic generator, demo UI) stay in
`np`; `pr` gets the shop's own products and events.

**14a. OpenAPI contract.** springdoc builds the OpenAPI document from the controllers
(`/v3/api-docs`, Swagger UI at `/swagger-ui.html`). The document is committed as
`docs/api/openapi.yaml` and a test fails when the code and the file differ, so a contract change
is always a visible diff in a pull request. Contract version `1.0`, separate from the
application version.
Verify: the test passes, changing a description makes it fail; `/v3/api-docs.yaml` and Swagger
UI work on `np`.

**14b. Integration guide.** `docs/integration.md`: events in (ids, retries, batching), prices
out (when to read, which price to charge), the `price_changed` event as a JSON Schema, and the
versioning rules (`schemaVersion`, additive changes only within a major version).

**14c. CORS per environment.** Allowed origins in `api/src/main/resources/environments/<env>.yml`
(`np`: the local demo UI, `pr`: the shop's domain), imported by `APP_ENVIRONMENT`, overridable
with `CORS_ALLOWED_ORIGINS`. Not a stack parameter: the EC2 user data runs only on the first
boot, so a changed parameter would not reach a running instance. Only `GET /products/**` and
`POST /events` are open to other origins.
Verify: a preflight from `http://localhost:5173` gets `Access-Control-Allow-Origin`, another
origin gets `403`.

**14d. Product import in `pr`.** A product import script instead of the seed in `pr`, running as
an `admin` app client with the `products.write` scope (the API key planned here first is replaced
by the Cognito tokens of step 19). Done right before step 23, the first deploy of `pr`.

### Step 15. Traffic generator

**Goal:** realistic shopper traffic from the outside, like browsers.

**Create:** `traffic/generate.py` (Python 3.9+, standard library only, no AWS SDK), with unit
tests in `traffic/test_generate.py` run by `scripts/check.sh`:
- Sessions with a Zipf-like product popularity, funnel drop-off (for example view 100 %,
  cart 8 %, order 2 %), related products in the same category.
- Options: `--api-url`, `--sessions-per-minute`, `--duration`, `--hot-product <id>`,
  `--hot-share`, `--seed`, `--dry-run`.
- Events in batches every 5 seconds; `503` and network errors retried with the same event ids.
- Prints a summary per minute (events sent, errors, top products).

**Verify:** run with `--hot-product p-007` for 20 minutes and watch its price and trending
position with a `watch` + `curl | jq` command from `docs/commands.md`.

### Step 16. Demo shop UI

**Goal:** show the system to people in a browser.

**Create:** `ui/` with React, Vite and TypeScript: product grid with live prices, view, cart and
buy buttons that send events, price and demand charts from the step 13 endpoints, trending list.
Runs locally against `np`; S3 and CloudFront hosting is optional.

**Verify:** clicking "buy" on one product many times raises its price on screen within a minute.

---

## Phase F: Analytics

### Step 17. Firehose to S3, Glue and Athena

**Goal:** every event, including `price_changed`, lands in the data lake.

**Reuse:** `DataBucket`, `FirehoseRole`, `OrdersFirehose` (now `EventsFirehose`), Glue database
(no dashes in the name), Glue table with partition projection, Athena workgroup, the lesson
about appending `\n` so files are newline-delimited JSON.

**Change:** one hourly partition `events/dt=yyyy-MM-dd-HH/` instead of `year/month/day`, with
date-type partition projection whose range follows the retention (`EventsRetentionDays`), so a
query without a `dt` filter checks hundreds of folders, not tens of thousands. One Glue table
for all events with nullable fields per type. Gzip files, a 1 GB scan limit per query in the
workgroup, encrypted query results, HTTPS-only bucket. The pricing function now also ends each
`price_changed` record with `\n`. Bundled security fixes: IMDSv2 only on the API instance and
encryption at rest of the events stream (AWS managed key). See
[ADR 0010](adr/0010-one-events-table-with-hourly-partitions.md).

**AWS resources:** S3 bucket, Firehose, IAM role, Glue database and table, Athena workgroup.

**Verify:** after a minute of traffic, `aws s3 ls --recursive` shows files and
`./scripts/athena-query.sh np "SELECT type, count(*) FROM events GROUP BY type"` returns all
four types.

### Step 18. Saved Athena queries

**Goal:** answers to business questions, saved in the workgroup.

**Reuse:** the `AWS::Athena::NamedQuery` pattern.

**Create:** funnel per product (view, cart, order conversion), price history of one product,
"why did the price change at 14:32" (joins the `price_changed` reason with demand at that time),
top trending products per hour, revenue at dynamic price versus base price.

**Verify:** each query runs in the console and scans only the partitions it needs (check
"Data scanned").

---

## Phase G: Quality and story

### Step 19. API authentication (Cognito JWT)

**Goal:** only known callers reach the API, each with only the rights it needs, and no secret or
token ever reaches a browser. ADR 0012.

**Create:**
- **19a.** Cognito user pool (Lite, no users) in the environment stack, token domain, resource
  server `dynamic-pricing-api` with scopes `products.read`, `events.write`, `products.write`, app
  clients `traffic-generator` and `demo-ui` (client credentials, 60 minute tokens), issuer in SSM.
  `scripts/check-auth.sh` checks the tokens.
- **19b.** The API as an OAuth2 resource server (Spring Security): scopes per endpoint group,
  everything else denied, issuer read from SSM on the first request, `token_use = access`
  checked, 401/403 as problem details, contract 2.0, Swagger off in `pr`.
- **19c.** Traffic generator, `send-events.sh` and the IntelliJ HTTP requests fetch one token
  and reuse it for its hour.
- **19d.** The demo UI calls a proxy in the Vite dev server, which adds the token; the browser
  holds neither secret nor token.

**Verify:** `./scripts/check-auth.sh np` (no token 401, forged token 401, real token 200),
`./scripts/generate-traffic.sh np` ends with `Access tokens fetched: 1`, the demo UI works and
its bundle contains no secret.

### Step 20. Integration tests

**Goal:** the AWS wiring is tested without AWS.

**Create:** Testcontainers + LocalStack (DynamoDB, Kinesis, SQS):
- API: `POST /events` ends up in the stream; `GET /products` reads seeded data.
- Demand counter: duplicate events are counted once; a poison record goes to the DLQ path.
  Done as 20b: the handler runs against real DynamoDB transactions. Redelivered batches and
  repeated events count once, invalid records are skipped, and a record DynamoDB rejects is
  reported as the batch item failure, which is what sends the batch to the DLQ after the retries.
  The event source mapping itself is AWS configuration, checked on np.
- Pricing: a full run against seeded tables produces the expected price and version.
  Done as 20c: one run over four products (raised, lowered, cooldown, out of stock) checks prices,
  versions, scores, price history and the `price_changed` events against their schema; the next
  run respects the cooldown; a product changed during the run is not overwritten and gets no
  history entry.

**Security regression tests (20a):** the API integration tests also attack the token check with
real signed tokens: no token, wrong scope, expired, other issuer, ID token, forged signature,
unknown key, `alg: none`, HS256 keyed with the public key, a scope added after signing, a token
in the query string, and endpoints outside the allowlist. A pr-settings test checks that Swagger
is off and the demo UI origin is refused.

**Split:** 20a API, 20b demand counter, 20c pricing.

**Verify:** `./mvnw verify` passes locally with Docker running.

### Step 21. Observability, tracing and a live security probe

**Goal:** failures and security regressions are noticed without looking, and one request can
be followed from the API through the stream to the Lambdas. Everything stays inside free tiers.

Done in small sub-steps, each deployed and verified on `np` before the next. Decisions in
ADR 0014. **Done.**

- **21a. Alerts and alarms.** SNS topic `realtime-dynamic-pricing-alerts` in the bootstrap stack
  (email from `ALERT_EMAIL` or `BUDGET_ALERT_EMAIL`, confirmed once). Alarms for demand-counter
  and pricing errors, dead-letter queue messages > 0 and demand-counter `IteratorAge`.
  *Verified:* `scripts/test-alerts.sh np` put a test message in the DLQ, the alarm fired after
  2.5 minutes and the email arrived.
- **21b. API health.** Lambda `api-probe` (module `lambdas/api-probe`) inside the default VPC
  calls the API health endpoint every 5 minutes over the private network (the API port stays
  closed to the internet) and publishes `ApiHealthy` in Embedded Metric Format; alarms when the
  API is down and when the probe fails. Runbook for every alarm in `docs/deployment.md`.
  *Verified:* API stopped through SSM, the alarm fired after 7 minutes, API started again.
- **21c. Live security probe.** The same Lambda, every 6 hours, tries what an outsider without
  credentials could: no token, garbage token, `alg: none`, forged signature, foreign issuer,
  expired self-made token, token in the query string, methods and paths outside the allow list,
  a foreign origin. Any attempt that gets through raises a metric, an alarm and an email. Attacks
  that need real credentials (wrong scope, ID token) stay in the build tests of step 20.
  *Verified:* `scripts/probe-api.sh np security`, all 16 attempts blocked.
- **21d. Dashboard.** One CloudWatch dashboard: traffic, demand-counter lag, pricing runs and
  errors, API health, probe breaches, alarms. *Verified* on np.
- **21e. Tracing in the Lambdas.** OpenTelemetry SDK in demand-counter and pricing, Lambda active
  tracing, spans over UDP to X-Ray, a span per AWS SDK call. *Verified:* Trace Map shows both
  functions with DynamoDB and Kinesis.
- **21f. Tracing in the API.** Spring Boot OpenTelemetry starter, spans over OTLP to the
  CloudWatch agent on the instance; 20 % of requests in np, 5 % in pr; trace headers of callers
  ignored. *Verified:* Trace Map shows `np-api` with Kinesis behind it.
- **21g. One trace across the stream.** The W3C `traceparent` of a traced request travels in each
  Kinesis record, the demand-counter continues that trace. *Verified:* Trace Map shows
  `np-api -> demand-counter`. A Trace Map snapshot with descriptions (after 21f) is in
  `docs/tracing/tracing_001/`.
- **21h. Docs.** ADR 0014, `docs/security.md`, architecture diagram (monitoring row, Cognito).

### Step 22. Demand-inflation protection

**Goal:** a bot or a script cannot push a price up with fake views or carts.

**Why:** every view adds to the demand score, so a loop sending views for one product drives
its price to the ceiling within an hour. The guardrails of step 11 limit how far (130 %) and
how fast (5 % per change, 10 minute cooldown) a price moves, not whether the demand is real.

**Create:**
- **Count once per session.** A `view` or `cart` counts at most once per `sessionId`, product and
  15-minute window. Same mechanism as the `eventId` dedup of step 9: the demand-counter
  transaction gets one more conditional put, of `session#<sessionId>#<productId>#<window>` in
  `processed-events` (TTL 30 minutes). If the marker exists, the transaction is cancelled, the
  `CancellationReasons` show which condition failed, and the event is logged as
  `repeat_session_signal` and skipped, not retried. `sessionId` is already in every stream record
  (`ShopperEventRecord` in the counter only needs the field). An `order` always counts: each one
  is a purchase and is already deduplicated by `eventId`.
- **Orders weigh most.** The score already weighs an order 10 times a view and a cart 3 times
  (`DemandCounts`). Keep it, and state it in the ADR as the main defence: views are cheap to
  fake, orders cost the attacker money.
- **Anomaly guard in the pricing engine.** In `pricing-core`: when the score is far above the
  baseline (for example 5 times) and the window has no orders, or a conversion far below normal,
  the decision is `HELD_ANOMALY`: no price rise, decreases still allowed, and the reason is in
  the `PricingDecision`. Thresholds in `PricingRules`, parameterised tests, coverage stays 100 %.
  A bot can rotate session ids, which is why this guard exists next to the session dedup.
- **Metric and alarms.** The pricing job already reads every product each minute, so it
  publishes in Embedded Metric Format `MaxEventsPerProductPerMinute` and `DemandAnomaliesHeld`,
  with no product dimension (one custom metric per product would cost about 0.30 USD each per
  month); the product id goes into the log line. Two alarms to the existing alerts topic, with
  a runbook entry in `docs/deployment.md`. Keep the total number of alarms within the free 10.
- **Traffic generator bot mode.** `--bot-product <id>` with `--bot-rate` and
  `--bot-rotate-sessions`: views only, no carts or orders.
- An ADR for the choices (dedup by session, guard in the engine, no product dimension).

Rate limiting per client (a Spring filter keyed by the token's client id, free, or an AWS WAF
rate-based rule, about 5 to 6 USD per month) stays in the security backlog of step 23.

Done in small sub-steps, each deployed and verified on `np` before the next. Decisions in
ADR 0015. Docs are updated with each sub-step. **Done.**

- **22a. Count once per session.** Done. The marker key also holds the event type
  (`session#<sessionId>#<productId>#<type>#<window>`): without it, a real shopper's add-to-cart
  after a view of the same product would be dropped (found by the integration test). Repeats
  show as `repeatSessionSignals` in the batch log and on the dashboard. `send-events.sh` gives
  every event its own session; `same-session` acts like a bot. *Verified:* 30 views from one
  session added 1 view, 30 views from 30 sessions added 30.
- **22b. Anomaly guard.** Done. `HELD_ANOMALY` when demand is at least 2 times the baseline and
  less than 5 % of the score comes from orders (`anomalyDemandRatio`, `minOrderShare` in
  `PricingRules`). 2 times instead of the 5 times first planned: with elasticity 0.10 the target
  reaches the ceiling at 4 times, so a guard from 5 times would never act. *Verified:* 5 times
  the baseline in views held the rise (target 83.20, price kept at 61.54), orders on top raised
  the price to 74.45.
- **22c. Metrics and alarms.** Done. One `Pricing metrics` line per run in Embedded Metric
  Format: `DemandAnomaliesHeld` (held rises of the run) and `MaxEventsPerProductPerMinute` (most
  events counted for one product in the minute before last), dimension `Environment` only, the
  busiest product id as a plain field. Alarms `demand-anomalies-held` (3 or more in 5 minutes)
  and `demand-spike` (above 200 a minute in 2 of 5 minutes): 9 alarms, within the free 10.
  First version (22c) read the last minute at second 0 while the demand-counter was still
  counting a burst: 45 of 250 events, and the spike alarm stayed OK. Fixed in 22c2 by reading
  the minute before last and giving the alarm 5 periods for late log data.
  Runbook in `docs/deployment.md`, two dashboard widgets. *Verified:* 3 bursts of 250 views from
  250 sessions each: both alarms in ALARM 2.5 minutes after the last burst, emails arrived, the
  price held.
- **22d. Bot mode.** Done. `--bot-product`, `--bot-rate` (views a minute, default 300) and
  `--bot-rotate-sessions` in the traffic generator, next to normal shoppers; the minute line shows
  the bot views and the bot product's price.

**Verify:**
- Bot mode with one session: the views count once per window, the price does not move.
- Bot mode with rotating sessions: the guard holds the price, `HELD_ANOMALY` is in the logs,
  the alarm email arrives.
- A normal `--hot-product` run with carts and orders still raises the price.

### Step 23. README, ADRs, `pr` environment, tag v1.0

**Goal:** a portfolio-ready repository.

**Create:** final README (story, diagram, how to run, trade-offs, what production would need),
complete ADRs, deploy `pr` once to show the protected flow, then destroy it. Tag `v1.0`.

**Security backlog before `pr`:** TLS in front of the API, and rate limiting per client (a
Spring filter keyed by the token's client id, free, or an AWS WAF rate-based rule, about 5 to
6 USD per month).

**Verify:** a fresh clone, following only `docs/deployment.md`, gets to a working `np`.

**Decision (2026-12-15):** the API must be ready for a real shop, not only a demo, so TLS is
terminated by AWS with a certificate whose private key never leaves AWS Certificate Manager,
on a hostname under a domain the owner controls. A self-signed certificate on the instance was
rejected (the key would sit on EC2, and every shop would have to pin it).

Sub-steps:

- **23a Domain and DNS zone.** Route 53 public hosted zone for a subdomain of the owner's
  domain in the bootstrap stack (`DNS_ZONE_NAME`), NS delegation at the registrar,
  `scripts/check-dns.sh`. **Done.** Verified 2026-12-15: zone created by deploy, four NS
  records at the registrar, `check-dns.sh` reports the delegation from a public resolver.
- **23b TLS in front of the API.** ACM certificate per environment (DNS validated in the
  zone), load balancer with HTTPS only, the instance reachable only from it, alias record
  `api.<env>.<zone>`, every client switched to `https://`. ADR 0016. Built: certificate,
  load balancer with the recommended TLS 1.3/1.2 policy and no port 80, instance open only to
  the load balancer and the probe, alias record, `ApiUrl` output now `https://`, traffic
  generator and UI proxy refuse plain `http://` except for localhost, API trusts forwarded
  headers from private addresses only. **Done.** Verified on `np` 2026-12-15: ACM certificate
  served, TLS 1.1 refused, 1.2 accepted, 1.3 negotiated by default, no answer on port 80 or on
  the instance's 8080, `check-auth.sh` and all 16 security probe attempts blocked. Follow-up
  23b2: `scripts/check-tls.sh`, `docs/how-to.md` (recipes for common jobs) and "Opening the API
  to a shop" in `docs/deployment.md`. 23b3: the animated walk-through
  (`docs/demo-animation/`) matches the code (scoring happens in pricing, HTTPS through the load
  balancer), gains a bot attack scenario, keyboard control and reduced motion, and is served by
  GitHub Pages from `docs/` (`docs/.nojekyll`: files served as they are). `docs/index.html` is the landing page of the site. 23b6: Postman collection (`api/postman/`, a Cognito token folder and API folders sharing the token through the environment) and `scripts/postman-env.sh`.
- **23c Rate limiting.** Per IP at the edge (AWS WAF rate-based rule and AWS managed rules)
  and per client in the API (keyed by the token's client id, `429` with `Retry-After`).
  ADR 0017. Built: web ACL on the load balancer (3,000 requests per address in 5 minutes,
  answered with `429` and `Retry-After: 60`; IP reputation, known bad inputs and the common
  rule set, body size rule in count mode), token bucket per `client_id` in the API (600 a
  minute, bursts of 100), OpenAPI contract 2.1 with `429` on every operation, traffic generator
  waits for `Retry-After`, two dashboard widgets, `check-tls.sh` checks the web ACL. No new
  alarm (9 of 10 free alarms used). Verified on np: web ACL attached, 300 fast calls as one
  client gave 123 × `200` and 177 × `429`, `200` again after `Retry-After`. 23c2: WAF explained
  in English and Polish (`docs/waf/`), `scripts/check-rate-limits.sh` (managed rules, per-client
  limit, optional per-address limit). 23c3: `destroy.sh` removes the ACM validation CNAME that
  CloudFormation leaves in the zone (seen after `destroy.sh np`), `--bootstrap` removes any left
  before deleting the zone.
- **23d `pr` once.** Deploy `pr`, show the protected flow (TLS, auth, limits, alarms),
  destroy. Built: `PROTECT_DATA=false ./scripts/deploy.sh pr` turns deletion protection off for
  the last deploy, `destroy.sh` refuses a stack with `ProtectData=true` before touching
  anything (it used to empty the bucket first and then fail on the tables), how-to sequence.
  Done on 2026-12-17: `pr` deployed and seeded by hand; HTTPS, auth, firewall rules and
  per-client limit checks passed, the security probe blocked all 17 attempts (API docs `404`),
  10 minutes of traffic with no retries; `destroy.sh pr` refused while protected, then removed
  everything after `PROTECT_DATA=false`.
- **23e Fresh clone and final docs.** Follow `docs/deployment.md` from a clean clone, final
  README, ADR review, diagram. Added before it: `docs/scaling/` (EN, PL), the bottlenecks,
  their signals and the parameter and structural changes that remove them. Final docs: README
  status v1.0, operations section (alarms, dashboard, tracing, probe, scaling), WAF in the
  architecture sketch and the draw.io diagram, the outdated target diagram removed, ADR 0012
  note, security.md "Known limits" with the way to close each.
- **23f Tag `v1.0`** and a GitHub release.

---

## Phase H (v1.1): AI anomaly detection on AWS

**Goal:** learn the AWS machine learning services on a real problem: telling bought demand from
fake demand. Starts after the `v1.0` tag; v1.0 works without any of it. The rule stays the same
as for v1: secure and cheap. No always-on ML endpoint, every job runs on demand or on a
schedule that is off by default, and machine learning only advises: the guardrails and the
anomaly guard of step 22 still decide the price.

Amazon Lookout for Metrics, the managed service built for this, reached end of support in
October 2025, so this phase builds the same idea from parts that are still supported.

### Step 24. CloudWatch Anomaly Detection on demand metrics

**Goal:** an alarm that learns the normal daily shape of demand instead of a fixed threshold.

**Create:** anomaly detection alarms (band of 2 standard deviations) on
`MaxEventsPerProductPerMinute` and total events per minute from step 22. The model needs history,
and `np` does not run for weeks, so `scripts/backfill-demand-metrics.sh` writes 14 days of
synthetic per-minute values with a daily pattern (`PutMetricData` accepts timestamps up to two
weeks old; about 20 calls). Compare in the docs when the band fires and the static alarm of
step 22 does not, and the other way round.

**Cost:** an anomaly detection alarm is billed like three standard alarms (about 0.30 USD per
month), so check the alarm count against the free 10 and remove the static alarm it replaces.

**Verify:** after the backfill the band shows in the console; a bot run outside the band fires
the alarm and the email arrives.

### Step 25. SageMaker Random Cut Forest on the data lake

**Goal:** an unsupervised model scores each product-minute for how unusual its traffic looks.

**Create:**
- An Athena query (saved like the ones in step 18) building one row per product per minute:
  views, carts, orders, distinct sessions, views per session, conversion. `UNLOAD` to CSV in
  the artifacts bucket under `ml/training/`.
- Training job with the SageMaker built-in Random Cut Forest algorithm on a small instance,
  a few minutes, started by `scripts/train-anomaly-model.sh`. Training data from normal
  traffic generator runs plus a few bot runs, to see the scores separate.
- Scoring with **batch transform, not a real-time endpoint**: a real-time endpoint on the
  smallest general instance costs roughly 80 USD or more per month because it runs 24/7. An
  EventBridge Scheduler schedule (disabled by default, switched on by a script for a demo)
  starts a batch transform over the last window; the results land in S3.
- A small Lambda on the S3 result writes the latest score per product to DynamoDB (TTL). The
  pricing Lambda reads it and holds a price rise when the score is above the threshold
  (mean + 3 standard deviations of the training scores). Scores older than two runs are ignored,
  so a stopped pipeline never freezes prices.
- Security: a SageMaker execution role limited to the `ml/` prefixes, no endpoint and nothing
  public, the model artifact in the encrypted artifacts bucket.
- Stretch: compare with the open-source Random Cut Forest Java library from AWS running inside
  the pricing Lambda (streaming scores every minute, no SageMaker cost).

**Cost:** each training and batch transform run is billed per instance second, cents per run.
Check the SageMaker pricing page for the instance in `eu-west-2` before the first run.

**Verify:** a bot run gets a score above the threshold within one scoring run and the pricing
log shows the rise held because of the score; a normal run stays below.

### Step 26. Bedrock explains the anomaly in the alert email

**Goal:** the alert email says in plain language what looks wrong, not only that an alarm fired.

**Create:** an EventBridge rule on the alarm state changes of steps 22 and 24 starts a Lambda
that collects the context (last 30 minutes of counts, distinct sessions, orders, the Random
Cut Forest score, recent pricing decisions) and asks a small, cheap model through the Bedrock
Converse API for a short explanation and the likely cause. The Lambda publishes it to the
existing alerts topic.
- Security: the prompt holds only aggregate numbers and product ids, never tokens, ids of
  sessions or anything personal; the IAM policy allows `bedrock:InvokeModel` on that one model
  only; the model has no tools and changes nothing, it only writes text; output length capped.
- Cost: at most one explanation per product per hour, so an alert storm cannot run up the
  bill; a few thousand tokens per alert is a fraction of a cent.
- Model access is enabled once in the Bedrock console; check which models `eu-west-2` offers
  (or a cross-region inference profile) when building.

**Verify:** a bot run fires the alarm and the email explains it, naming the product, the views
without orders and the held price.

Tag `v1.1` when steps 24 to 26 are done.

---

## Later upgrades (optional)

Not part of v1 or v1.1. v1 stays on Glue + Hive partitions + JSON.

| Upgrade | What it changes | Why later |
|---|---|---|
| GitHub Actions with OIDC | Build, test and deploy `np` on push; no stored AWS keys. | Needs the tests from step 20 first. |
| Parquet in the data lake | Firehose record format conversion using the Glue table. | Cheaper Athena scans; JSON is easier to debug first. |
| Apache Iceberg / S3 Tables | Data lake tables with ACID, schema evolution, compaction. | Valuable once the schema is stable and data volume grows. |
| EventBridge event bus | `price_changed` published to a bus, other systems subscribe by rule. | Only useful when there are consumers outside the stream. |
| AWS AppConfig | Guardrails (floor, ceiling, step, cooldown) as live configuration with validation and rollback. | v1 uses Lambda environment variables, which is enough to learn. |
| Amazon Managed Service for Apache Flink | Sliding windows over the stream replace the per-minute DynamoDB counters. | Strong portfolio item, but costs money per hour even when idle. |
| Outbox via DynamoDB Streams | `price_changed` events produced from table changes, never lost. | Fixes the trade-off in step 12. |
| Fargate or API Gateway + Lambda for the API | No single instance, zero-downtime deploys, TLS. | EC2 is already solved and cheap for a demo. |

## Costs and cleanup

Rough figures for `eu-west-2`, check the pricing pages before relying on them:

- Kinesis provisioned, 1 shard: charged per hour, roughly 11 USD per month if left running.
- EC2 `t3.small`: roughly 15 to 20 USD per month if left running.
- DynamoDB on-demand, Lambda, Firehose, S3, Athena: cents at demo traffic.
- A scheduled Lambda every minute: about 43,000 invocations per month, inside the free tier.
- v1.1: SageMaker training and batch transform are billed per instance second while a job runs
  (cents per run, nothing when idle); a real-time endpoint is avoided because it bills 24/7.
  Bedrock is billed per token, a fraction of a cent per alert email.

`./scripts/destroy.sh np` removes everything except the bootstrap bucket. Destroy at the end of
a session, redeploy (about 5 minutes) when you continue.
