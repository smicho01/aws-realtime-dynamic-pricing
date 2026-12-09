# Deployment

How to deploy, update and remove the Realtime Dynamic Pricing environments.
All infrastructure is CloudFormation, deployed by `scripts/deploy.sh` and removed by
`scripts/destroy.sh`. Both work like `terraform apply` and `terraform destroy`: they show a plan
and change nothing until you approve it.

## Contents

- [Prerequisites](#prerequisites)
- [Environments](#environments)
- [What gets deployed](#what-gets-deployed)
- [Deploy](#deploy)
- [Seed the product catalogue](#seed-the-product-catalogue)
- [API on EC2](#api-on-ec2)
- [Demand counter Lambda](#demand-counter-lambda)
- [Destroy](#destroy)
- [Working session routine](#working-session-routine)
- [Costs](#costs)

## Prerequisites

- AWS CLI v2 with credentials for the target account (`aws sts get-caller-identity` works).
- `jq`.
- Java 21 (the deploy builds the API jar with `api/mvnw`).
- Region: `eu-west-2` by default. `AWS_REGION` overrides it.
- `BUDGET_ALERT_EMAIL` exported in your shell. The bootstrap stack creates a monthly cost
  budget that emails this address. It is read from the environment so it never lands in the
  repository. Add it to `~/.zshrc`:

  ```bash
  export BUDGET_ALERT_EMAIL=you@example.com
  ```

## Environments

Environments are defined in [`infra/environments.json`](../infra/environments.json).

| Code | Meaning | Protected |
|---|---|---|
| `np` | non-prod, used for daily work | no |
| `pr` | prod, deployed only to demonstrate the protected flow | yes |

A protected environment:
- requires typing its name (`pr`) instead of `yes` to approve,
- refuses `--auto-approve`.

Every resource name contains the environment code, for example
`realtime-dynamic-pricing-np`. Every stack is tagged with `Project` and `Environment`.

## What gets deployed

| Stack | Template | Contents |
|---|---|---|
| `realtime-dynamic-pricing-bootstrap` | `infra/bootstrap.yaml` | Artifacts bucket (Lambda code, API jar), monthly cost budget with email alerts. Shared by all environments. |
| `realtime-dynamic-pricing-<env>` | `infra/stack.yaml` | Everything the environment runs: SSM parameter marking the environment, DynamoDB `products`, `demand` and `processed-events` tables, Kinesis `events` stream, API on EC2 with its security group and role, `demand-counter` Lambda with its event source mapping and dead-letter queue. It grows step by step. |

## Deploy

```bash
./scripts/deploy.sh np
```

The script runs these stages in order:
1. bootstrap stack (plan, approve, apply),
2. builds the API jar and uploads it to `s3://<artifacts bucket>/api/<env>/dynamic-pricing-api.jar`,
   then builds the Lambda jar and uploads it to `lambdas/demand-counter/<checksum>.jar` when that
   key is not there yet,
3. detects your public IP, the only address allowed to call the API (`API_ALLOWED_CIDR` overrides it),
4. environment stack (plan, approve, apply),
5. seeds an empty products table (unprotected environments only),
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
point-in-time recovery for tables. It is `true` for `pr`, so destroying `pr` fails until
it is set to `false` and deployed. That is deliberate.

## API on EC2

Every environment runs the API on its own EC2 instance:

- **Image**: latest Amazon Linux 2023, resolved at deploy time from the public SSM parameter
  `/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64`. When AWS publishes
  a new image, the next plan shows `REPLACE ApiInstance`; the instance holds no data, so
  replacing it is safe.
- **Network**: default VPC with a public IP. The security group allows only TCP 8080 from
  the detected address. No port 22.
- **Access**: AWS Systems Manager. `aws ssm start-session` opens a shell through the AWS API,
  controlled by IAM and logged in CloudTrail. No SSH keys exist.
- **Role**: read-only access to this environment's products table, publishing to this
  environment's events stream, read access to this environment's jar, SSM. The AWS SDK in the API uses these credentials automatically.
- **Startup**: user data runs once on first boot. It installs Java 21 (Amazon Corretto) and the
  systemd service `dynamic-pricing-api`, which runs as the unprivileged user `pricingapi` with
  `APP_ENVIRONMENT`, `AWS_REGION` and `PRODUCTS_TABLE_NAME` set, and downloads the current jar
  from S3 before every start.
- **Readiness**: a `CreationPolicy` makes CloudFormation wait up to 10 minutes for `cfn-signal`
  from the instance, sent only after the API answers its health check. A successful deploy
  therefore means a working API; a failed start rolls the stack back.
- **Configuration**: the API derives the table and stream names from `APP_ENVIRONMENT` and the
  naming convention. User data runs only on first boot, so a new setting added to the systemd
  unit would reach only new instances; derived names avoid that.
- **Code updates**: user data does not run again, so `deploy.sh` restarts the service through
  SSM Run Command after uploading a new jar. The restart causes a few seconds of downtime;
  zero-downtime deployments would need several instances behind a load balancer.
- **Your IP changed** (other network, router restart): run `./scripts/deploy.sh np` again.
  The plan shows `~ update ApiSecurityGroup` with the new address.

Commands for calling the API, opening a shell and reading logs:
[commands reference](commands.md#api-on-ec2).

## Demand counter Lambda

`demand-counter` reads the events stream and counts views, carts and orders per product and
minute in the `demand` table. The pricing function will read the last 15 minutes from there.

- **Runtime**: Java 21 on arm64 (Graviton), 512 MB. The jar is built from `lambdas/demand-counter`
  with the Maven wrapper of `api/`.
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
- **Bad records** (invalid JSON, unknown type, missing fields) are logged as `Skipping invalid
  record` and skipped. Retrying them would never succeed and would block the shard.
- **DynamoDB errors** stop the batch at the failed record (`ReportBatchItemFailures`); Lambda
  retries from that record up to 3 times. Then the batch position goes to the dead-letter queue
  `realtime-dynamic-pricing-<env>-demand-counter-dlq` and the shard moves on.
  `./scripts/inspect-dlq.sh <env>` shows those batches with their records.
- **Expiry**: demand items expire 2 hours after their minute, processed event ids after
  24 hours (the stream retention), both through DynamoDB TTL. TTL deletes within a few days of
  expiry, not at the exact second, so readers filter on time themselves.
- **Logs**: one JSON object per line in `/aws/lambda/realtime-dynamic-pricing-<env>-demand-counter`,
  kept 7 days (`LogRetentionDays`). Queries are in the [commands reference](commands.md#demand-counter-lambda).

## Destroy

```bash
./scripts/destroy.sh np            # environment stack with all its data
./scripts/destroy.sh --bootstrap   # shared stack; refused while any environment stack exists
```

The script lists every resource that will be deleted in red and asks for approval.
There is no undo.

## Working session routine

The project is not meant to run around the clock. To pay only for the hours you work:

```bash
./scripts/deploy.sh np     # start of the session
./scripts/destroy.sh np    # end of the session
```

The bootstrap stack stays between sessions. It costs close to nothing.

## Costs

- Bootstrap: the artifacts bucket holds the jars, tens of MB (cents per month); the first two
  budgets in an account are free.
- Environment stack: two resources are charged per hour while they exist, traffic or not:
  the EC2 `t3.small` instance and the Kinesis shard, each roughly 0.02 USD per hour (check the
  EC2 and Kinesis pricing pages). An idle on-demand DynamoDB table costs only storage
  (cents for 30 items).
  Point-in-time recovery, enabled only for `pr`, is charged per GB of table size.
- Pay per use, cents at demo traffic: Lambda invocations and duration (within the free tier),
  DynamoDB writes (each counted event is a transaction of two writes, and transactions cost
  double), SQS messages. The Lambda polls the stream at no extra charge.
- The budget covers the whole account, not only this project, and only sends alerts.
  It never stops or deletes resources.