# 0004. CloudFormation deployed by scripts with a plan step

Status: Accepted, 2026-12-08

## Context

The reference project already had a bootstrap stack, an environment map and deploy and destroy
scripts that show a plan before applying. CDK or Terraform would be a separate learning project.

## Decision

Plain CloudFormation templates (`infra/bootstrap.yaml`, `infra/stack.yaml`), deployed by
`scripts/deploy.sh <env>` through a change set: the script prints the planned changes and waits
for "yes". Environment differences live in `infra/environments.json`; `pr` is protected by an
extra confirmation, deletion protection on tables and a CloudFormation rule that refuses demo
pricing.

## Consequences

- One tool, no state file to manage, the plan comes from AWS itself.
- Templates are verbose; reuse is copy and paste rather than functions or modules.
- `np` is destroyed after every working session to keep costs near zero; the scripts make that
  a single command.
