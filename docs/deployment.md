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
- [Destroy](#destroy)
- [Working session routine](#working-session-routine)
- [Costs](#costs)

## Prerequisites

- AWS CLI v2 with credentials for the target account (`aws sts get-caller-identity` works).
- `jq`.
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
| `realtime-dynamic-pricing-<env>` | `infra/stack.yaml` | Everything the environment runs: SSM parameter marking the environment, DynamoDB `products` table. It grows step by step. |

## Deploy

```bash
./scripts/deploy.sh np
```

For each stack (bootstrap first) the script:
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

- Bootstrap: the artifacts bucket holds a few MB; the first two budgets in an account are free.
- Environment stack: an idle on-demand DynamoDB table costs only storage (cents for 30 items).
  Point-in-time recovery, enabled only for `pr`, is charged per GB of table size.
- The budget covers the whole account, not only this project, and only sends alerts.
  It never stops or deletes resources.