# Deployment

How to deploy, update and remove the Realtime Dynamic Pricing environments.
All infrastructure is CloudFormation, deployed by `scripts/deploy.sh` and removed by
`scripts/destroy.sh`. Both work like `terraform apply` and `terraform destroy`: they show a plan
and change nothing until you approve it.

## Contents

- [Prerequisites](#prerequisites)
  - [Domain and DNS zone](#domain-and-dns-zone)
- [Environments](#environments)
- [What gets deployed](#what-gets-deployed)
- [Deploy](#deploy)
- [Seed the product catalogue](#seed-the-product-catalogue)
- [API on EC2](#api-on-ec2)
- [Web firewall and rate limits](#web-firewall-and-rate-limits)
- [Opening the API to a shop](#opening-the-api-to-a-shop)
- [Demand counter Lambda](#demand-counter-lambda)
- [Pricing Lambda](#pricing-lambda)
- [Data lake](#data-lake)
- [API probe](#api-probe)
- [Alarms and alerts](#alarms-and-alerts)
- [Dashboard](#dashboard)
- [Tracing (X-Ray)](#tracing-x-ray)
- [Destroy](#destroy)
- [Working session routine](#working-session-routine)
- [Costs](#costs)

## Prerequisites

- AWS CLI v2 with credentials for the target account (`aws sts get-caller-identity` works).
- `jq`.
- Java 21 (the deploy builds the API and the Lambdas with the Maven wrapper in the repository root).
- Region: `eu-west-2` by default. `AWS_REGION` overrides it.
- `BUDGET_ALERT_EMAIL` exported in your shell. The bootstrap stack creates a monthly cost
  budget that emails this address. It is read from the environment so it never lands in the
  repository. Add it to `~/.zshrc`:

  ```bash
  export BUDGET_ALERT_EMAIL=you@example.com
  ```

  The same address receives the CloudWatch alarms. `ALERT_EMAIL` sends them to another
  address instead.
- `DNS_ZONE_NAME` exported in your shell: the public DNS zone for the API hostnames, see
  [Domain and DNS zone](#domain-and-dns-zone).
- `dig` (preinstalled on macOS) for `scripts/check-dns.sh`.

### Domain and DNS zone

The API is reached through a hostname under a domain you own, with a TLS certificate from AWS
Certificate Manager. The bootstrap stack creates a Route 53 public hosted zone for a subdomain
of your domain (0.50 USD a month), and your registrar delegates only that subdomain to it.
The rest of the domain, its website and email stay where they are.

1. Pick the zone name, a subdomain of your domain, and export it:

   ```bash
   export DNS_ZONE_NAME=pricing.example.com
   ```

2. Deploy once (`./scripts/deploy.sh np`): the bootstrap stack creates the zone. Answer `no`
   at the environment stack the first time: its certificate is validated through the zone, so
   it can only be issued after step 5.
3. `./scripts/check-dns.sh` prints the zone's four name servers.
4. At your registrar add four `NS` records with the host set to the subdomain part (`pricing`
   for `pricing.example.com`), one per name server. In GoDaddy: Domain, DNS, Add new record,
   type `NS`.
5. Run `./scripts/check-dns.sh` again until it reports `OK`. Usually minutes, at most a few
   hours.

This is done once. The zone lives in the bootstrap stack because its name servers must stay
the same; environment stacks only add and remove their own records in it.

## Environments

Environments are defined in [`infra/environments.json`](../infra/environments.json).

| Code | Meaning | Protected |
|---|---|---|
| `np` | non-prod, used for daily work | no |
| `pr` | prod, deployed only to demonstrate the protected flow | yes |

A protected environment:
- requires typing its name (`pr`) instead of `yes` to approve,
- refuses `--auto-approve`.

### Pricing mode

`PricingMode` in `environments.json` sets the speed of the pricing rules:

| Mode | Cooldown | Max step | Used in |
|---|---|---|---|
| `standard` | 10 minutes | 5 % | `pr`, like a real shop |
| `demo` | 1 minute | 10 % | `np`, fast enough to watch a price react |

Floor (90 %), ceiling (130 %) and the demand score are the same in both modes. For one deploy,
`PRICING_MODE` overrides the file, for example to check the real rules in np:

```bash
PRICING_MODE=standard ./scripts/deploy.sh np
```

The stack refuses `demo` for `pr` (a CloudFormation rule, checked before anything changes).
Switching the mode publishes a new version of the pricing function, because a Lambda version
freezes its environment variables.

Every resource name contains the environment code, for example
`realtime-dynamic-pricing-np`. Every stack is tagged with `Project` and `Environment`.

## What gets deployed

| Stack | Template | Contents |
|---|---|---|
| `realtime-dynamic-pricing-bootstrap` | `infra/bootstrap.yaml` | Artifacts bucket (Lambda code, API jar), monthly cost budget with email alerts, SNS topic `realtime-dynamic-pricing-alerts` with your email subscribed, used by the alarms of every environment. Shared by all environments. |
| `realtime-dynamic-pricing-<env>` | `infra/stack.yaml` | Everything the environment runs: SSM parameter marking the environment, DynamoDB `products`, `demand`, `processed-events` and `price-history` tables, Kinesis `events` stream, API on EC2 with its security group and role, `demand-counter` Lambda with its event source mapping and dead-letter queue, `pricing` Lambda with its schedule, data lake (S3 bucket, Firehose, Glue database with `events` and `products` tables, Athena workgroup with saved queries), Cognito user pool with its token domain, resource server, app clients `traffic-generator` and `demo-ui`, the SSM parameter with the token issuer, the `api-probe` Lambda with its security group and schedules, CloudWatch alarms and a dashboard. It grows step by step. |

## Deploy

```bash
./scripts/deploy.sh np
```

The script runs these stages in order:
1. bootstrap stack (plan, approve, apply),
2. builds every module from the repository root (`./mvnw package`), uploads the API jar to
   `s3://<artifacts bucket>/api/<env>/dynamic-pricing-api.jar` and each Lambda jar to
   `lambdas/<name>/<checksum>.jar` when that key is not there yet,
3. detects your public IP, the only address allowed to call the API (`API_ALLOWED_CIDR` overrides it),
4. environment stack (plan, approve, apply); its template is uploaded to
   `s3://<artifacts bucket>/templates/` first, because CloudFormation takes at most 51,200 bytes
   inline,
5. seeds an empty products table (unprotected environments only) and writes the catalogue
   snapshot for Athena (`scripts/export-catalog.sh`),
6. restarts the API through SSM when the instance already existed, so it loads the new jar.

For each stack the plan works the same way:
1. creates a CloudFormation change set,
2. prints the plan: green `+ create`, yellow `~ update`, red `- DELETE` and `-/+ REPLACE`,
3. shows a red alert when anything would be deleted or replaced,
4. asks for approval (`yes`, or the environment name for protected environments),
5. executes the change set and waits until the stack is ready.

A stack without changes is skipped with "No changes. Stack ... is up to date."

Non-interactive (not allowed for protected environments):

```bash
./scripts/deploy.sh np --auto-approve
```

## Seed the product catalogue

The `products` table is the system of record for the catalogue and current prices.
[`infra/seed/products.json`](../infra/seed/products.json) holds 30 products in 5 categories.

`deploy.sh` loads them automatically for unprotected environments when the table is empty,
so a fresh `np` is usable at once and a redeploy never resets prices.

To reset every price to its base price, or to load changes made to the seed file:

```bash
./scripts/seed-products.sh np
```

Protected environments are never seeded automatically; `./scripts/seed-products.sh pr` asks
you to type `pr`.

The `ProtectData` parameter in `infra/environments.json` turns on deletion protection and
point-in-time recovery for the tables and deletion protection for the Cognito user pool. It is
`true` for `pr`, so `destroy.sh pr` refuses to start (before it touches anything) until
protection is turned off by a deploy. That is deliberate: removing production takes two
separate, typed approvals.

```bash
PROTECT_DATA=false ./scripts/deploy.sh pr   # type "pr": deletion protection OFF, nothing else changes
./scripts/destroy.sh pr                     # type "pr"
```

`PROTECT_DATA` overrides the file for one deploy only; the next plain `deploy.sh pr` turns
protection back on.

## API on EC2

Every environment runs the API on its own EC2 instance:

- **Image**: latest Amazon Linux 2023, resolved at deploy time from the public SSM parameter
  `/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64`. When AWS publishes
  a new image, the next plan shows `REPLACE ApiInstance`; the instance holds no data, so
  replacing it is safe.
- **Network**: default VPC. The instance keeps a public IP for its own outbound calls (AWS
  APIs, packages) but accepts nothing from the internet: its security group opens TCP 8080 only
  to the load balancer and the probe. No port 22.
- **HTTPS**: clients call `https://api.<environment>.<zone>` (stack output `ApiUrl`). An
  Application Load Balancer terminates TLS with an ACM certificate and forwards to the instance
  on 8080; its security group accepts 443 only from the detected address (`API_ALLOWED_CIDR`
  overrides it). Port 80 is closed. The certificate is validated through a record in the DNS
  zone, so a first deploy waits a minute or two for it. Target health:
  `aws elbv2 describe-target-health` with the target group of the stack. See ADR 0016.
- **Instance metadata**: IMDSv2 only (`HttpTokens: required`, hop limit 1). The role
  credentials can be read only with a session token from a PUT request, so a bug that makes
  the API fetch a URL cannot leak them. Changing it does not restart the instance.
- **Access**: AWS Systems Manager. `aws ssm start-session` opens a shell through the AWS API,
  controlled by IAM and logged in CloudTrail. No SSH keys exist.
- **Role**: read-only access to this environment's products table, `Query` on its demand and
  price-history tables (for the charts), publishing to this
  environment's events stream, read access to this environment's jar and its token issuer
  parameter, SSM, writing traces to X-Ray. The AWS SDK in the API uses these credentials
  automatically.
- **Startup**: user data runs once on first boot. It installs Java 21 (Amazon Corretto), the
  CloudWatch agent (receives the API's traces, see [Tracing](#tracing-x-ray)) and the systemd
  service `dynamic-pricing-api`, which runs as the unprivileged user `pricingapi` with
  `APP_ENVIRONMENT`, `AWS_REGION`, `PRODUCTS_TABLE_NAME` and `TRACING_EXPORT_ENABLED` set, and
  downloads the current jar from S3 before every start.
- **Readiness**: a `CreationPolicy` makes CloudFormation wait up to 10 minutes for `cfn-signal`
  from the instance, sent only after the API answers its health check. A successful deploy
  therefore means a working API; a failed start rolls the stack back.
- **Configuration**: the API derives the table and stream names from `APP_ENVIRONMENT` and the
  naming convention. User data runs only on first boot, so a new setting added to the systemd
  unit would reach only new instances; derived names avoid that.
- **Code updates**: user data does not run again, so `deploy.sh` restarts the service through
  SSM Run Command after uploading a new jar. The restart causes a few seconds of downtime;
  zero-downtime deployments would need several instances behind a load balancer.
- **Your IP changed** (other network, router restart): calls end in a timeout. Run
  `./scripts/deploy.sh np` again; the plan shows `~ update LoadBalancerSecurityGroup` with the
  new address.

- **Authentication**: every call except health needs a Cognito access token (ADR 0012). The
  pool is part of the environment stack, so a recreated environment has new app clients and
  secrets; the scripts read them from the stack and Cognito each time, nothing needs updating.
  `./scripts/check-auth.sh np` checks tokens and the API after a deploy.

Commands for calling the API, opening a shell and reading logs:
[commands reference](commands.md#api-on-ec2).

`./scripts/check-tls.sh np` checks the exposure after a deploy: health over HTTPS, the ACM
certificate, TLS versions, no plain HTTP on the hostname or the instance, and the address range
the load balancer admits.

## Web firewall and rate limits

Two layers keep any caller from flooding the API (ADR 0017):

- **AWS WAF on the load balancer** (web ACL `realtime-dynamic-pricing-<env>-api`): every
  address may send 3,000 requests in any 5 minutes (stack parameter
  `WafRequestsPerIpPer5Minutes`); above it the address gets `429` with `Retry-After: 60` until
  its rate drops. Three AWS managed rule groups block requests from addresses on Amazon's threat
  list, known bad inputs and common web exploits. The common rule set's body size rule only
  counts, because an event batch can be bigger than its 8 KB.
- **Per client in the API**: each app client (token `client_id`) has a bucket of 100 requests at
  once, refilled at 600 a minute (`app.rate-limit` in `application.yml`). Above it: `429` with
  `Retry-After`, and one `Rate limit exceeded clientId=...` warning a minute in the API log.

What was blocked and why: the dashboard widgets "Web firewall" and "API through the load
balancer", and sampled requests in the WAF console (web ACL, Sampled requests: rule, address,
path). Commands: [commands reference](commands.md#web-firewall). Full explanation, protections,
limits and tests: [docs/waf/waf_en.md](waf/waf_en.md) ([PL](waf/waf_pl.md)). No alarm: the account's ten
free alarms are in use, and a block is the firewall doing its job.

## Opening the API to a shop

Two independent gates decide who can use the API:

1. **Network**: the load balancer's security group admits port 443 from one address range,
   `ApiAllowedCidr`. Anyone else gets a timeout before TLS starts.
2. **Identity**: every call needs an access token of a Cognito app client with the right scope
   (see [security.md](security.md)).

By default `deploy.sh` admits only the public address of the machine that deploys (`/32`).
To admit a shop, set `API_ALLOWED_CIDR` on the deploy command. It is read from the shell, not
from a file, so a shop's addresses never land in the public repository:

```bash
API_ALLOWED_CIDR=203.0.113.0/24 ./scripts/deploy.sh pr
```

The plan shows `~ update LoadBalancerSecurityGroup`, an in-place change without downtime. Run
the same command with the same value on every later deploy of that environment: a deploy
without it falls back to your own address and locks the shop out.

- **Which range**: the outbound addresses of the shop's backend servers (its NAT gateway or
  egress IPs), as narrow as the shop can give. Browsers never call the API directly (see
  [integration.md](integration.md)), so shoppers' addresses do not matter.
- **The whole internet** (`0.0.0.0/0`): only when the shop cannot give fixed addresses. The web
  firewall (rate limit per address, AWS managed rules) and the per-client limit then carry the
  load; authentication still applies to every call. See
  [Web firewall and rate limits](#web-firewall-and-rate-limits).
- **One range only** today: the parameter holds a single CIDR block. A shop with several
  ranges needs either a wider block that covers them or a change to the template.
- **Check who is admitted**: `./scripts/check-tls.sh pr` prints the admitted range in its last
  section; run it from an admitted address.
- **Take access away**: deploy again without `API_ALLOWED_CIDR` (back to your own address), or
  delete the shop's app client so its tokens stop being issued.

Step by step, from a shop's request to its first call: [how-to.md](how-to.md#connect-a-shop).

## Demand counter Lambda

`demand-counter` reads the events stream and counts views, carts and orders per product and
minute in the `demand` table. The pricing function reads the last 15 minutes from there.

- **Runtime**: Java 21 on arm64 (Graviton), 512 MB. The jar is built from `lambdas/demand-counter`
  by the root build (`./mvnw package`).
- **SnapStart**: Lambda initialises the function once when a version is published and stores a
  snapshot; cold starts restore the snapshot instead of starting the JVM and the AWS SDK.
  The event source mapping invokes the alias `live`, which always points to the newest version.
  Publishing a version takes a minute or two, so the first deploy of the function is slower.
- **When code changes**: the jar is reproducible (fixed timestamps), so the same code gives the
  same checksum. The checksum is part of the S3 key and of the `AWS::Lambda::Version` resource:
  new code updates the function, publishes a new version and moves the alias; unchanged code
  shows no change in the plan.
- **Exactly-once counting**: Kinesis delivers every record at least once, so retries can bring
  the same event again. Each event is counted in one DynamoDB transaction: a conditional put of
  its `eventId` into `processed-events` plus an `ADD 1` on the counter. A second delivery fails
  the condition and changes nothing.
- **Once per session**: a `view` or `cart` counts at most once per session, product, type and
  15-minute window (windows start at :00, :15, :30 and :45). The same transaction puts a
  session marker `session#<sessionId>#<productId>#<type>#<window start>` into
  `processed-events`, also conditionally. If the marker exists, the transaction is cancelled
  and the event is skipped, not retried; the cancellation reasons tell a repeat from a
  duplicate. The batch summary shows these as `repeatSessionSignals`. An `order` always counts.
  Markers expire 30 minutes after their window starts; the window is part of the key, so the
  rule does not depend on when TTL deletes them. Events without a `sessionId` are invalid.
- **Bad records** (invalid JSON, unknown type, missing fields) are logged as `Skipping invalid
  record` and skipped. Retrying them would never succeed and would block the shard.
- **`price_changed` events** from the pricing function share the stream. They are ignored
  (`ignored` in the batch summary): a price is not demand, and counting it would feed pricing
  back into itself. This is done in code rather than with an event source mapping filter,
  because a filter on the record data also drops records that are not valid JSON, without a
  trace, and bad records should stay visible in the logs.
- **DynamoDB errors** stop the batch at the failed record (`ReportBatchItemFailures`); Lambda
  retries from that record up to 3 times. Then the batch position goes to the dead-letter queue
  `realtime-dynamic-pricing-<env>-demand-counter-dlq` and the shard moves on.
  `./scripts/inspect-dlq.sh <env>` shows those batches with their records.
- **Expiry**: demand items expire 2 hours after their minute, processed event ids after
  24 hours (the stream retention), both through DynamoDB TTL. TTL deletes within a few days of
  expiry, not at the exact second, so readers filter on time themselves.
- **Logs**: one JSON object per line in `/aws/lambda/realtime-dynamic-pricing-<env>-demand-counter`,
  kept 7 days (`LogRetentionDays`). Queries are in the [commands reference](commands.md#demand-counter-lambda).

## Pricing Lambda

`pricing` runs every minute and sets the price of every product from its demand over the last
15 minutes. The rules live in `pricing-core` (see [README](../README.md#the-business-story)):
target price from demand relative to the product's baseline, at most 5 % per change, one
change per 10 minutes, always between 90 % and 130 % of the base price.

- **Trigger**: an EventBridge Scheduler schedule, `rate(1 minute)`. It is only a timer. A
  schedule instead of the stream, because when demand stops, no events arrive, and a function
  triggered by events would never bring the price back down.
- **One run**: scan the products table, query the demand of each product (current minute plus
  the 14 before), decide, and for each change write the new price and publish a `price_changed`
  event to the events stream (partition key `productId`). The event carries old and new price,
  target, demand score, baseline and the reason in one sentence.
- **Optimistic locking**: each product has a `version` number. A price update is written only if
  the version is still the one that was read, and increments it. If two runs overlap, or
  anything else changes the product in between, the later write is rejected (logged as
  `Product changed during the run`) instead of overwriting the other change.
- **Demand score for trending**: every run also stores `demandScore` and `scoreUpdatedAt` on
  each product, the same score the price was decided from. The API sorts by it for
  `GET /products/trending`. The score is written only when it changed, so quiet products cost no
  writes, and `scoreUpdatedAt` is the time of the last change. A score write has no version
  check and does not increment `version`: it is a reading that every run overwrites, and it must
  not make a stock update conflict. When the price changes, the score goes into the same write
  as the price.
- **Anomaly guard**: when demand is at least twice the baseline and less than 5 % of the score
  comes from orders, a rise is held (`HELD_ANOMALY`): the price stays, a decrease still goes
  ahead, and the run logs `Price rise held, demand not backed by orders` with the product id and
  its views, carts and orders. The demand score is still stored, so trending still shows the
  product. Normal shoppers bring 10 to 15 % of the score from orders. Below twice the baseline
  the target is at most 10 % above the base price, within normal ups and downs; the guard has to
  start well before 4 times, where the target already reaches the ceiling. Thresholds are in
  `PricingRules` (`anomalyDemandRatio`, `minOrderShare`) and the same in both pricing modes.
- **Rules from the environment**: `PRICING_COOLDOWN_MINUTES` and `PRICING_MAX_STEP_PERCENT`,
  set by the stack from `PricingMode` (see [Pricing mode](#pricing-mode)). Out-of-range values
  (cooldown above 60 minutes, step outside 1-30 %) stop the function at start-up instead of
  pricing with them. The rules in effect are logged once per execution environment as
  `Pricing rules loaded`.
- **Cooldown**: measured from `lastPriceChangeAt`, which only the pricing function writes. Seeded
  products have none, so they can change at once. `priceUpdatedAt`, shown by the API, is set
  at the same time. The cooldown counts from the start of the minute of the last change: runs
  start at about the same second every minute with a few milliseconds of jitter, and counting
  from the exact instant let a run that started slightly early miss its turn (11 minutes instead
  of 10, or every other minute in demo mode).
- **Price history**: each price change is one DynamoDB transaction (`TransactWriteItems`) of two
  writes: the new price on the product, with the version check, and an item in the
  `price-history` table (key `productId` + `changedAt`, 7 days TTL). Both happen or neither does,
  so the price chart in the API (`GET /products/{id}/price-history`) never misses a change or
  shows one that lost the version check. A transaction costs two write units per write instead
  of one; at a few changes a minute that is still fractions of a cent.
- **Known gap**: the price update and the stream put are two writes. The SDK retries a failed
  put; if it still fails, the price has changed but the audit trail misses that event. The run
  then logs `Price change not published` and ends as a Lambda error. An outbox through DynamoDB
  Streams would close the gap (see the plan, later upgrades).
- **Errors**: a failure on one product is logged, the run continues with the next product and
  ends as a Lambda error. Failed runs are not retried (`MaximumRetryAttempts: 0` on the schedule
  and on asynchronous invocation): a retry would use stale demand, and the next run starts within
  a minute.
- **Versions and SnapStart**: same as the demand counter. The schedule invokes the alias `live`.
- **Logs**: `/aws/lambda/realtime-dynamic-pricing-<env>-pricing`. One `Price changed` line per change,
  one `Price rise held` warning per held rise, one `Pricing run finished` line per run
  (with `heldAnomalies`) and one `Pricing metrics` line per run. That last line is in Embedded
  Metric Format: CloudWatch turns it into the metrics `DemandAnomaliesHeld` and
  `MaxEventsPerProductPerMinute` (the minute before last, because the last one may still be
  counted when the run starts; namespace `RealtimeDynamicPricing`, dimension `Environment`),
  and it names the `busiestProductId`. No product dimension: one custom metric per product would
  cost about 0.30 USD each a month. Queries are in the
  [commands reference](commands.md#pricing-lambda).

## Data lake

Every record of the events stream, shopper events and `price_changed` alike, ends up in S3 and
can be queried with SQL in Athena. Live screens read DynamoDB; the data lake answers questions
over longer periods. Design: [ADR 0010](adr/0010-one-events-table-with-hourly-partitions.md).

- **Firehose** `realtime-dynamic-pricing-<env>-events` is a second consumer of the stream with its
  own read position. It writes a gzip file of newline-delimited JSON every 60 seconds (or 5 MB)
  to `s3://realtime-dynamic-pricing-<env>-data-<account>/events/dt=2026-12-13-10/`, one folder
  per hour of arrival in UTC. No transformation and no dynamic partitioning, both charged extra.
  Delivery errors go to the log group `/aws/kinesisfirehose/realtime-dynamic-pricing-<env>-events`.
- **One record, one line**: Firehose writes records exactly as received, so both the API and the
  pricing function end each record with a newline. Without it Athena would see one long line.
- **Glue table** `dynamic_pricing_<env>.events`: one table for all four types, the columns of the
  other type are null. Column names are lowercase (`productid`), timestamps are ISO-8601 strings
  (`from_iso8601_timestamp(receivedat)` turns them into timestamps).
- **Partition projection** on `dt`: Athena computes the hours from the table settings, so a new
  hour is queryable at once without crawlers. The range is the last `EventsRetentionDays` days.
  Filter on `dt` (`WHERE dt >= '2026-12-13-09'`) to scan only the hours you need.
- **Athena workgroup** `realtime-dynamic-pricing-<env>`: results go to `athena-results/` in the
  same bucket, encrypted, and are deleted after 7 days. A query that would scan more than 1 GB is
  cancelled.
- **Retention**: event files are deleted after `EventsRetentionDays` (np 30, pr 365).
- **Security**: the bucket blocks public access, refuses plain HTTP and is encrypted (SSE-S3).
  The events stream is encrypted at rest with the AWS managed key `aws/kinesis`; producers and
  consumers need no extra permission for it.
- **Delay**: an event shows up in Athena one to two minutes after it was sent (stream, then the
  Firehose buffer).

```bash
./scripts/athena-query.sh np "SELECT type, count(*) AS events FROM events GROUP BY type"
```

### Saved queries

Five answers to business questions are saved in the workgroup (`AWS::Athena::NamedQuery` in
`infra/stack.yaml`) and listed under "Saved queries" in the Athena console. Design:
[ADR 0011](adr/0011-saved-queries-with-execution-parameters.md).

| Name | Question | Parameters, in order |
|---|---|---|
| `funnel-by-product` | How many sessions viewed, added to cart and ordered each product? | first hour, last hour |
| `price-history` | How did the price of one product move, and on what demand? | product id, first hour, last hour |
| `why-price-changed` | Why did the price change at 14:32? Stored reason next to the demand recounted from raw events | product id, time, time, time |
| `trending-by-hour` | Which five products had the highest demand score in each hour? | first hour, last hour |
| `revenue-dynamic-vs-base` | How much more (or less) did orders bring at dynamic prices than at base prices? | first hour, last hour |

- **Hours** are hours of arrival in UTC, `yyyy-MM-dd-HH` (`2026-12-13-09`); only those hours
  are scanned. **Times** are `yyyy-MM-dd HH:mm` in UTC. In the console, type every value in
  single quotes; the script adds them.
- **Catalogue**: names and base prices come from the Glue table `products`, a snapshot of the
  products table that `scripts/export-catalog.sh` writes to `catalog/products/` on every deploy.
  Run it by hand after changing the catalogue.
- **Duplicates** (same `eventId`) are counted once. **Revenue** counts one unit per order; the
  price of an order is the new price of the last change before it.

```bash
./scripts/athena-saved-query.sh np                                          # list with parameters
./scripts/athena-saved-query.sh np funnel-by-product 2026-12-13-09 2026-12-13-12
./scripts/athena-saved-query.sh np why-price-changed p-007 "2026-12-13 14:32" "2026-12-13 14:32" "2026-12-13 14:32"
```

More queries: [commands reference](commands.md#data-lake).

## API probe

`api-probe` is a small Java Lambda that checks the running API the way a monitor would. It runs
inside the default VPC, next to the API instance, and calls the API on its private address. That
keeps port 8080 closed to the internet: the API security group admits the load balancer's and
the probe's security groups, nothing else. The probe's own security group
allows outbound connections to the API port only.

- **Health** (every 5 minutes, EventBridge Scheduler): `GET /actuator/health`, the one endpoint
  without a token. Healthy means HTTP 200 with `"status":"UP"` within 5 seconds. The result is
  the metric `ApiHealthy` (1 or 0) in the namespace `RealtimeDynamicPricing`, dimension
  `Environment`, which the `api-health` alarm watches.
- **Metrics without AWS calls**: the probe prints one JSON line per check in Embedded Metric
  Format, and CloudWatch Logs turns it into the metric. The function has no internet access, no
  VPC endpoint and no permission beyond its logs and network interface.
- **Security** (every 6 hours): 16 attempts to get into the API without credentials (no token,
  forged and expired tokens, `alg: none`, token in the query string, closed methods and paths,
  CORS from a foreign site; one more in `pr`). Every attempt must be refused. The number that
  got through is the metric `SecurityProbeBreaches`, watched by the `security-probe-breach`
  alarm. Details and the full list in [security](security.md#live-security-probe).
- **No credentials**: the probe holds no client id, secret or token. Its forged tokens are
  signed with a key made fresh for each run. The issuer it puts in them is public.
- **Run it by hand**: `./scripts/probe-api.sh <env>` (health) or
  `./scripts/probe-api.sh <env> security` (prints each attempt and its outcome).
- **Deploy**: `deploy.sh` picks the first default subnet of the region (stable between deploys)
  and passes it as `ProbeSubnetId`. A Lambda in a VPC needs a network interface, which AWS
  creates when the function is created and removes some minutes after it is deleted, so
  creating and destroying `np` can take a few minutes longer.
- **Logs**: `/aws/lambda/realtime-dynamic-pricing-<env>-api-probe`, one `API healthy` or
  `API unhealthy` line per health check, with `statusCode`, `latencyMs` and the `problem`; one
  `Security probe attempt` line per attempt (`attempt`, `statusCode`, `outcome`) and a
  `Security probe finished` or `Security probe breach` line per security run.

## Alarms and alerts

Failures are noticed without looking: CloudWatch alarms email the SNS topic
`realtime-dynamic-pricing-alerts` of the bootstrap stack when they fire. The alarm name in the
subject says which environment it is. There is no email when an alarm returns to OK:
CloudWatch would also send one for every new alarm going from "no data" to OK, so every deploy
of a fresh `np` would fill the inbox. Check the current state with
[the commands reference](commands.md#show-the-state-of-every-alarm).

| Alarm | Fires when |
|---|---|
| `<env>-demand-counter-errors` | the demand-counter Lambda failed at least once in 5 minutes |
| `<env>-pricing-errors` | a pricing run failed in the last 5 minutes |
| `<env>-demand-counter-dlq` | the dead-letter queue holds a batch the demand-counter gave up on |
| `<env>-demand-counter-lag` | the demand-counter is more than 2 minutes behind the stream, 3 minutes out of 5 |
| `<env>-api-health` | the API did not answer `UP` to the probe twice in a row (about 10 minutes) |
| `<env>-api-probe-errors` | the probe itself failed, so nobody checks the API health or security |
| `<env>-security-probe-breach` | an attempt of the security probe got into the API |
| `<env>-demand-anomalies-held` | the anomaly guard held 3 or more price rises in 5 minutes (demand without orders) |
| `<env>-demand-spike` | one product got more than 200 counted events a minute, in 2 of 5 minutes |

9 alarms per environment; an account gets 10 for free, so only one environment should be up at
a time (`np` and `pr` together would be 18, about 0.80 USD a month).

All names start with `realtime-dynamic-pricing-`. No traffic means no metrics, and that is
not treated as a failure.

### What to do when an alarm fires

An alarm email is a signal to look, not proof of lost data. Start with the alarm description in
the email, then:

- **`demand-counter-dlq`**: the demand-counter gave up on a batch of events after 3 retries, so
  those views, carts and orders were not counted and prices did not react to them. Run
  `./scripts/inspect-dlq.sh <env>`: it shows the shard, the sequence numbers, the reason and the
  records themselves (while they are still in the stream, 24 hours). Fix the cause (usually a
  malformed record or a missing table), then remove the messages with
  `./scripts/inspect-dlq.sh <env> --delete`. The alarm returns to OK once the queue is empty.
  A message with `"source":"test-alerts.sh"` comes from the alert test and is safe to delete.
- **`demand-counter-errors`**: the function crashed on a batch. The event source mapping retries
  it and splits it in halves; batches that still fail end in the dead-letter queue. Read the
  `ERROR` lines in its logs ([commands](commands.md#follow-the-logs)). Often the cause is a
  permission or a table that is missing after a partial deploy.
- **`demand-counter-lag`**: counting is more than 2 minutes behind the stream, so prices react
  to old demand. Usually a burst of traffic bigger than one shard or one function at a time can
  take, or repeated errors (check the alarm above). It recovers by itself once the function
  catches up; more shards (`ShardCount`) is the lasting fix.
- **`pricing-errors`**: a pricing run could not price every product or could not publish a price
  change. Prices of the affected products stay as they were until the next run a minute later.
  Look for `Pricing run finished` with `errors` or `unpublished` above 0 in the pricing logs
  ([commands](commands.md#follow-the-logs-1)).
- **`api-health`**: the API is down or does not answer within 5 seconds. Read the `problem` field
  of the last `API unhealthy` lines in the probe logs
  ([commands](commands.md#check-the-api-health-now)), then the service on the instance through SSM
  ([API on EC2](#api-on-ec2)). A deploy restarts the API for under a minute and does not fire it.
- **`api-probe-errors`**: the probe Lambda itself failed, for example at start-up. Read its logs.
  Until it runs again, API health and security are not checked.
- **`security-probe-breach`**: treat it as an incident until proven otherwise. Run
  `./scripts/probe-api.sh <env> security` to see which attempt got through and with what status.
  Then check what changed: the last deploy (security configuration, `environments/<env>.yml`),
  the API security group, the issuer parameter. If the API is really open, stop it until it is
  fixed (`systemctl stop dynamic-pricing-api` through SSM, see [API on EC2](#api-on-ec2)), and
  add the attempt to `AccessTokenAttacksIT` so the build catches it next time.
- **`demand-anomalies-held`**: someone is pushing demand for a product without buying, possibly
  a bot. Prices are safe: the guard keeps them. Find the product in the pricing logs
  ([commands](commands.md#logs-insights-price-changes-and-runs), `Price rise held`): views, carts
  and orders show the pattern. Many views from rotated sessions with no orders is a bot; a real
  surge (a product mentioned somewhere) brings orders soon and the rise goes through. Against a
  lasting attack, rotate the secret of the app client that sends events, or delete the client
  (see [security](security.md)); rate limiting per client comes in step 23.
- **`demand-spike`**: one product gets far more counted events than normal. Its id is
  `busiestProductId` in the `Pricing metrics` lines of the pricing logs. With orders behind it,
  it is a real surge and the price may rise. Without orders, the `demand-anomalies-held` alarm
  usually fires too; handle it as above. Either way, check the cost side: events, Kinesis and
  DynamoDB writes grow with the spike.

### Confirm the subscription once

After the first deploy with alarms, AWS sends an email
"AWS Notification - Subscription Confirmation". Alarms arrive only after its link was clicked.
The topic lives in the bootstrap stack, so destroying and redeploying `np` does not ask again.
`deploy.sh` prints a warning while the subscription is still pending. Each alarm email has an
unsubscribe link; clicking it stops all alarm emails until the next bootstrap change or a new
subscription.

### Test the whole path

Dead-letter queue metric, alarm, topic, email:

```bash
./scripts/test-alerts.sh np
```

It puts one test message into the dead-letter queue, waits until the alarm fires (5 to 15
minutes, SQS publishes queue metrics every few minutes), and removes the test message again.
Real failed batches in the queue stay untouched.

### Security of the alerts

Only CloudWatch alarms of this account can publish to the topic from outside IAM
(topic policy with `aws:SourceAccount`). The email address is passed in from your shell and
stored only in the bootstrap stack parameters, never in the repository. The topic is not
encrypted with KMS: CloudWatch needs a customer managed key for that (1 USD a month), and alarm
messages carry names and numbers, no data.

## Dashboard

CloudWatch dashboard `realtime-dynamic-pricing-<env>`: the whole flow on one page, last 3 hours
by default. Open it from the CloudWatch console (Dashboards), or print the link with
[the commands reference](commands.md#open-the-dashboard).

| Widget | Shows |
|---|---|
| Alarms | the state of every alarm of the environment |
| Events into the stream | records per minute arriving in Kinesis |
| Shopper events counted | counted events, skipped duplicates, repeat session signals (views and carts already counted for that session) and skipped invalid records per 5 minutes (Logs Insights); `price_changed` events in the stream are not counted |
| Demand-counter lag | how far behind the stream counting is, with the alarm threshold |
| Price changes | raised and lowered prices per 5 minutes (Logs Insights) |
| Lambda errors | errors of demand-counter, pricing and api-probe |
| Lambda duration p95 | how long demand-counter batches and pricing runs take |
| API healthy | `ApiHealthy`, 1 = up |
| Security probe breaches | `SecurityProbeBreaches` per security run (every 6 hours), 0 = good |
| Failed batches | messages in the dead-letter queue |
| Records delivered to the data lake | Firehose deliveries to S3 |
| Fake demand: price rises held | `DemandAnomaliesHeld` per 5 minutes, with the alarm line at 3 |
| Fake demand: most events of one product | `MaxEventsPerProductPerMinute` per minute, with the alarm line at 200 |
| Web firewall | requests allowed and blocked by the web ACL, and blocked by the rate limit per address |
| API through the load balancer | requests, and 4xx (401, 403, 429) and 5xx answered by the API |

The dashboard is part of the environment stack, so it disappears with `destroy` and comes back
with the next deploy.

## Tracing (X-Ray)

The API and the `demand-counter` and `pricing` functions are traced with OpenTelemetry and the
traces land in AWS X-Ray (CloudWatch console, Traces and Trace Map). AWS put the X-Ray SDKs into
maintenance mode in February 2026 and recommends OpenTelemetry instead, so nothing here uses them.

### Lambda functions

The functions use the OpenTelemetry SDK directly:

- **Active tracing** on both functions: Lambda decides per invocation whether to sample it
  (1 a second plus 5 % of the rest) and passes the X-Ray trace header to the function.
- **One span per invocation** continues that trace, with the batch or run counts as attributes
  (`batch.counted`, `pricing.raised`, ...). A failed run marks the span as an error.
- **One child span per AWS SDK call** (OpenTelemetry instrumentation of the AWS SDK), so a trace
  shows every DynamoDB transaction and Kinesis put with its duration.
- **Export over UDP** to the X-Ray endpoint Lambda runs next to the function: no collector, no
  Lambda layer, no CloudWatch Transaction Search. The roles only gained the right to write traces
  (`AWSXRayDaemonWriteAccess`).
- **SnapStart**: tracing is set up before the snapshot like the AWS clients. Span ids come from
  `SecureRandom`, which stays unique across environments restored from one snapshot. X-Ray also
  shows a `Restore` subsegment for restored environments.
- Tests and local runs have no X-Ray endpoint, so tracing is switched off there automatically.

### API

- **Spring Boot tracing** (`spring-boot-starter-opentelemetry`): one server span per request,
  Spring Security's spans below it (`authorize request`, `secured request`), and one client span
  per DynamoDB or Kinesis call through the same AWS SDK instrumentation as the functions.
- **Sampling**: a share of requests starts a trace, 20 % in `np` (enough for a demo session to
  fill the Trace Map) and 5 % in `pr` (`management.tracing.sampling.probability`).
- **Caller trace headers are ignored**: a filter in front of everything hides `traceparent`,
  `tracestate`, `baggage`, B3 and `X-Amzn-Trace-Id` from the rest of the API. A caller can
  therefore neither force sampling of every request (and fill the free tier) nor pick trace ids.
- **Export**: the API sends spans over OTLP/HTTP to `127.0.0.1:4318`, where the CloudWatch agent
  on the same instance listens and forwards them to X-Ray with the instance role. The agent
  listens on localhost only, the security group does not open the port, and the agent is told
  to collect traces only (no metrics, no logs). Export is on only where `TRACING_EXPORT_ENABLED`
  is `true`, which the systemd unit sets, so tests and `./mvnw spring-boot:run` send nothing.
- **New instance needed**: the agent is installed by user data, which runs only on first boot.
  An instance created before step 21f gets it after `./scripts/destroy.sh np` and a new deploy.

### From request to counted event

A `POST /events` and the counting of its events form **one trace**, although a stream sits between
them and the demand-counter is invoked later, in its own invocation:

- The API publishes inside a producer span (`<stream> publish`). When the request is traced, every
  record gets an optional `traceparent` field: the W3C trace context of that span (see
  [shopper-event.v1.schema.json](api/events/shopper-event.v1.schema.json)). Untraced requests add
  nothing, so 80 % of records in `np` and 95 % in `pr` stay as they were.
- The demand-counter counts such an event inside a consumer span whose parent is the API's
  publish span, so its DynamoDB transaction appears under the request in X-Ray. A span link points
  to the invocation span of the batch. Events without the field are counted as before, under the
  invocation span.
- The data lake ignores the field: the Glue table does not list it and the JSON SerDe skips
  unknown fields.

A trace id is not a secret: it only lets someone who can already read X-Ray find a trace. Only the
API can write to the stream (IAM), so nobody outside can plant a trace context there.

## Destroy

```bash
./scripts/destroy.sh np            # environment stack with all its data
./scripts/destroy.sh --bootstrap   # shared stack; refused while any environment stack exists
```

The script lists every resource that will be deleted in red and asks for approval.
There is no undo. It empties the data bucket before deleting the stack. Firehose may still
deliver its last buffered file after that (the pricing function publishes changes every
minute even without traffic); the bucket then fails to delete, and the script empties it once
more and deletes the stack again.

The certificate's DNS validation record (`CNAME _<token>.api.<env>.<zone>` pointing to
`acm-validations.aws`) is created by CloudFormation for ACM but not deleted with the stack.
`destroy.sh` removes it after the stack is gone, and `--bootstrap` removes any left in the zone
before deleting it (Route 53 refuses to delete a zone that still holds records). After a
destroy the zone holds only its `NS` and `SOA` records:

```bash
aws route53 list-resource-record-sets --hosted-zone-id "$(aws cloudformation describe-stacks \
  --stack-name realtime-dynamic-pricing-bootstrap \
  --query "Stacks[0].Outputs[?OutputKey=='DnsZoneId'].OutputValue" --output text)" \
  --query "ResourceRecordSets[].[Type,Name]" --output table
```

## Working session routine

The project is not meant to run around the clock. To pay only for the hours you work:

```bash
./scripts/deploy.sh np                    # start of the session
./scripts/check-auth.sh np                # optional: tokens and API authentication
./scripts/check-tls.sh np                 # optional: HTTPS, certificate, who may connect
./scripts/generate-traffic.sh np          # traffic, and/or
./scripts/run-ui.sh np                    # the demo UI on http://localhost:5173
./scripts/destroy.sh np                   # end of the session
```

The bootstrap stack stays between sessions. It costs close to nothing.

## Costs

- Bootstrap: the artifacts bucket holds the jars, tens of MB (cents per month); the first two
  budgets in an account are free. The DNS hosted zone costs 0.50 USD a month plus
  0.40 USD per million DNS queries; the domain itself is paid at your registrar.
- Environment stack: three resources are charged per hour while they exist, traffic or not:
  the EC2 `t3.small` instance and the Kinesis shard, each roughly 0.02 USD per hour, and the
  load balancer, roughly 0.025 USD per hour plus 0.005 USD per hour for each of its two public
  IPv4 addresses (check the EC2, Kinesis and Elastic Load Balancing pricing pages). The ACM
  certificate is free. The web ACL costs 5 USD a month plus 1 USD per rule (four), prorated by
  the hour, so about 0.012 USD per hour, plus 0.60 USD per million requests. An idle on-demand DynamoDB table costs only storage
  (cents for 30 items).
  Point-in-time recovery, enabled only for `pr`, is charged per GB of table size.
- Pay per use, cents at demo traffic: Lambda invocations and duration (within the free tier;
  the pricing schedule adds 1,440 invocations a day), EventBridge Scheduler (14 million
  invocations a month free), DynamoDB reads and writes (each counted event is a transaction of
  two writes, and transactions cost double; each pricing run reads the catalogue and 30 demand
  queries), SQS messages. Lambda polls the stream at no extra charge.
- Data lake, cents at demo traffic: Firehose per GB ingested (each record counts as at least
  5 KB), S3 storage and requests (about 1,440 small files a day while the stack runs),
  Athena 5 USD per TB scanned with a 10 MB minimum per query (a fraction of a cent per query
  here). Glue Data Catalog: the first million objects are free. KMS for the stream: the AWS
  managed key has no monthly fee and Kinesis caches data keys, so the calls stay within the
  KMS free tier.
- Cognito: client credentials are charged per access token issued (about 0.00225 USD, no
  free tier), nothing per user pool or app client. The generator, the demo UI and the IntelliJ
  client each keep their token for its hour; `check-auth.sh` fetches two. A session costs well
  under a cent.
- Alarms: the first 10 CloudWatch alarms of an account are free, then 0.10 USD a month each;
  `np` has 7. SNS email notifications: the first 1,000 a month are free. Custom metrics: the
  first 10 are free; the probe publishes two (`ApiHealthy`, `SecurityProbeBreaches`). The probe
  runs about 8,760 times a month, inside the Lambda and Scheduler free tiers; a Lambda in a VPC
  has no extra charge. Dashboards: 3 per account are free; `np` has one. Its two log widgets run
  a Logs Insights query each time the page is opened, a fraction of a cent.
- X-Ray: the first 100,000 traces recorded and 1,000,000 retrieved each month are free, then
  5 USD per million recorded. Lambda samples at most about 1 invocation a second per function:
  the pricing runs give 43,200 a month if `np` ran all month, a working session a few thousand.
  The API traces 20 % of requests in `np`: an hour of traffic generator and demo UI gives a few
  thousand traces. The CloudWatch agent itself is free.
- The budget covers the whole account, not only this project, and only sends alerts.
  It never stops or deletes resources.
