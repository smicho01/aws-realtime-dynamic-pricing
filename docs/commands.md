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

## Script checks

### Syntax check and lint

```bash
bash -n scripts/*.sh scripts/lib/common.sh
(cd scripts && shellcheck -x deploy.sh destroy.sh lib/common.sh)
```

`bash -n` parses without running. `shellcheck -x` follows the sourced `lib/common.sh`, so run it
from `scripts/`. Install with `brew install shellcheck`.