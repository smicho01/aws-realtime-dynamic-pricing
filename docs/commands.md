# Commands

Reference of the commands used in this project, grouped by service. Each command is explained
once; the scripts in `scripts/` use the same calls.

## Choose the environment first

Most commands below use these variables. Set them once per terminal session:

```bash
export AWS_REGION=eu-west-2
export ENV=np
export STACK=realtime-dynamic-pricing-${ENV}
export BOOTSTRAP_STACK=realtime-dynamic-pricing-bootstrap
```

## Contents

- [Account](#account)
- [CloudFormation](#cloudformation)
- [Budgets](#budgets)
- [SSM Parameter Store](#ssm-parameter-store)
- [DynamoDB](#dynamodb)
- [Spring Boot API](#spring-boot-api)
- [Script checks](#script-checks)

## Account

### Check which account and user the CLI uses

```bash
aws sts get-caller-identity
```

Returns the account id, user id and ARN. Run it before any deploy to make sure you target the
right account.

## CloudFormation

### Validate a template

```bash
aws cloudformation validate-template --template-body file://infra/stack.yaml
```

Checks the syntax and lists the parameters. It does not check that resource properties are valid;
`cfn-lint` does much more (`pip install cfn-lint`, then `cfn-lint infra/*.yaml`).

### Show stack status and outputs

```bash
aws cloudformation describe-stacks --stack-name "$STACK" \
  --query "Stacks[0].[StackStatus, Outputs]" --output json
```

### Show stack events

```bash
aws cloudformation describe-stack-events --stack-name "$STACK" \
  --query "StackEvents[0:15].[Timestamp, LogicalResourceId, ResourceStatus, ResourceStatusReason]" \
  --output table
```

The newest events come first. Use it when a deploy fails to see which resource failed and why.

### List resources in a stack

```bash
aws cloudformation list-stack-resources --stack-name "$STACK" \
  --query "StackResourceSummaries[].[LogicalResourceId, ResourceType, ResourceStatus]" \
  --output table
```

### List all stacks of this project

```bash
aws cloudformation list-stacks \
  --stack-status-filter CREATE_COMPLETE UPDATE_COMPLETE ROLLBACK_COMPLETE \
  --query "StackSummaries[?starts_with(StackName, 'realtime-dynamic-pricing')].[StackName, StackStatus]" \
  --output table
```

## Budgets

### Show the budget and current spend

```bash
aws budgets describe-budget \
  --account-id "$(aws sts get-caller-identity --query Account --output text)" \
  --budget-name realtime-dynamic-pricing-monthly \
  --query "Budget.[BudgetLimit.Amount, CalculatedSpend.ActualSpend.Amount, CalculatedSpend.ForecastedSpend.Amount]" \
  --output table
```

Columns: limit, actual spend this month, forecast. Spend data refreshes a few times a day,
not in real time.

## SSM Parameter Store

### Read the environment marker

```bash
aws ssm get-parameter --name "/realtime-dynamic-pricing/${ENV}/environment" \
  --query "Parameter.Value" --output text
```

Prints `np` when the environment stack is deployed.

## DynamoDB

```bash
export PRODUCTS_TABLE=realtime-dynamic-pricing-${ENV}-products
```

### Count products

```bash
aws dynamodb scan --table-name "$PRODUCTS_TABLE" --select COUNT --query Count --output text
```

`--select COUNT` returns only the number of items, not the items themselves. A scan still reads
the whole table, which is fine for 30 items and expensive for millions.

### Read one product

```bash
aws dynamodb get-item --table-name "$PRODUCTS_TABLE" \
  --key '{"productId": {"S": "p-001"}}' --output json
```

The key and the result use DynamoDB JSON: every value carries its type, `S` for string,
`N` for number (sent as a string to keep decimals exact).

### List products as a table

```bash
aws dynamodb scan --table-name "$PRODUCTS_TABLE" \
  --query "Items[].[productId.S, category.S, basePrice.N, currentPrice.N, stock.N]" \
  --output table
```

### Change the stock of one product

```bash
aws dynamodb update-item --table-name "$PRODUCTS_TABLE" \
  --key '{"productId": {"S": "p-001"}}' \
  --update-expression "SET stock = :stock" \
  --expression-attribute-values '{":stock": {"N": "3"}}' \
  --return-values UPDATED_NEW
```

Useful later to test the low-stock pricing rule.

### Reset all prices to base

```bash
./scripts/seed-products.sh "$ENV"
```

## Spring Boot API

All commands run from `api/`.

### Build and run the tests

```bash
./mvnw verify
```

Compiles, runs unit tests and builds `target/dynamic-pricing-api-<version>.jar`.

### Run locally against np

```bash
./mvnw spring-boot:run
```

Uses your local AWS credentials (the same as the AWS CLI) and reads
`realtime-dynamic-pricing-np-products`. The startup log shows what it targets:

```
Version: 0.1.0-SNAPSHOT | Environment: np | Products table: realtime-dynamic-pricing-np-products | region: eu-west-2
```

### Override configuration with environment variables

| Variable | Default | Meaning |
|---|---|---|
| `APP_ENVIRONMENT` | `np` | Environment code; also selects the table name |
| `AWS_REGION` | `eu-west-2` | Region of the tables |
| `PRODUCTS_TABLE_NAME` | `realtime-dynamic-pricing-<env>-products` | Explicit table name |

```bash
APP_ENVIRONMENT=pr ./mvnw spring-boot:run
```

### Call the endpoints

```bash
curl -s localhost:8080/products | jq length                 # 30
curl -s localhost:8080/products/p-001 | jq                  # one product
curl -s -i localhost:8080/products/p-999                    # 404, application/problem+json
curl -s localhost:8080/actuator/health                      # {"status":"UP",...}
```

The same requests are in `api/http/products.http` for the IntelliJ HTTP client
(environment `local`).

## Script checks

### Syntax check and lint

```bash
bash -n scripts/*.sh scripts/lib/common.sh
(cd scripts && shellcheck -x *.sh lib/common.sh)
```

`bash -n` parses without running. `shellcheck -x` follows the sourced `lib/common.sh`, so run it
from `scripts/`. Install with `brew install shellcheck`.