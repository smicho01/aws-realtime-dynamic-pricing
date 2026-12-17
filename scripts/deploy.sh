#!/usr/bin/env bash
# Deploys one environment of the project, Terraform style: plan, approve, apply.
#
# Environments and their settings live in infra/environments.json. For each stack
# (the shared bootstrap stack first, then the environment stack) the script creates a
# CloudFormation change set, shows every planned change, highlights deletions and
# replacements in red, and executes the change set only after approval.
# Stacks without changes are skipped.
#
# Between the two stacks it builds every module from the repository root (API and Lambdas)
# and uploads the jars to the artifacts bucket.
# After the environment stack it seeds an empty products table and, when the API instance
# already existed, restarts the API through SSM so it loads the new jar.
#
# Requires BUDGET_ALERT_EMAIL in the environment: the bootstrap stack creates a monthly
# cost budget that emails this address. Keeping it out of the repository keeps it private.
# Requires DNS_ZONE_NAME: the public DNS zone (bootstrap stack) for the API hostnames, for
# example pricing.example.com. See docs/deployment.md, "Domain and DNS zone".
# API_ALLOWED_CIDR optionally overrides the address allowed to call the API.
# PRICING_MODE optionally overrides the pricing mode of environments.json (standard or demo);
# the stack refuses demo for pr.
# PROTECT_DATA optionally overrides ProtectData of environments.json (true or false). Only for
# the last deploy before destroying a protected environment: PROTECT_DATA=false turns deletion
# protection of its tables and user pool off, so destroy.sh can remove them.
#
# Usage:
#   ./scripts/deploy.sh np
#   ./scripts/deploy.sh pr                  # protected: type "pr" to approve
#   ./scripts/deploy.sh np --auto-approve   # no questions, for CI (not allowed for protected)
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq curl openssl shasum

usage() {
  echo "Usage: $0 <environment> [--auto-approve]"
  echo "Environments: $(environment_names | paste -sd ' ' -)"
}

AUTO_APPROVE=false
ENVIRONMENT_ARG=""
for arg in "$@"; do
  case "$arg" in
    --auto-approve) AUTO_APPROVE=true ;;
    -h|--help) usage; exit 0 ;;
    -*) error "Unknown option: $arg"; usage; exit 1 ;;
    *) ENVIRONMENT_ARG="$arg" ;;
  esac
done

load_environment "$ENVIRONMENT_ARG"
guard_auto_approve

cd "$(dirname "$0")/.."

# Prints the change set as a colour-coded plan. Returns 0 when the plan deletes
# or replaces at least one resource, so the caller can show a red alert.
show_plan() {
  local stack="$1" change_set="$2" destructive=1
  local action resource type replacement

  echo
  echo "${BOLD}Planned changes for stack ${stack}:${RESET}"
  echo
  while IFS=$'\t' read -r action resource type replacement; do
    case "$action" in
      Add)
        echo "  ${GREEN}+ create   ${resource} (${type})${RESET}" ;;
      Remove)
        echo "  ${RED}- DELETE   ${resource} (${type})${RESET}"
        destructive=0 ;;
      Modify)
        if [[ "$replacement" == "True" ]]; then
          echo "  ${RED}-/+ REPLACE ${resource} (${type}) - the existing resource will be deleted${RESET}"
          destructive=0
        elif [[ "$replacement" == "Conditional" ]]; then
          echo "  ${YELLOW}~ update   ${resource} (${type}) - may require replacement${RESET}"
        else
          echo "  ${YELLOW}~ update   ${resource} (${type})${RESET}"
        fi ;;
      *)
        echo "  ${action} ${resource} (${type})" ;;
    esac
  done < <(aws cloudformation describe-change-set \
    --stack-name "$stack" \
    --change-set-name "$change_set" \
    --region "$REGION" \
    --query "Changes[].ResourceChange.[Action, LogicalResourceId, ResourceType, Replacement]" \
    --output text)
  echo
  return "$destructive"
}

# Plans and, after approval, applies one stack.
# Arguments: stack name, template file, "protected" flag, environment tag value,
# then optional "Key=Value" parameters.
deploy_stack() {
  local stack="$1" template="$2" protected="$3" environment_tag="$4"
  shift 4
  local parameters=()
  local value
  for pair in "$@"; do
    # A comma inside a value (a list parameter) must be escaped in the CLI shorthand syntax.
    value=$(printf '%s' "${pair#*=}" | sed 's/,/\\,/g')
    parameters+=("ParameterKey=${pair%%=*},ParameterValue=${value}")
  done

  local status change_set_type
  status=$(stack_status "$stack")
  case "$status" in
    DOES_NOT_EXIST|REVIEW_IN_PROGRESS) change_set_type="CREATE" ;;
    ROLLBACK_COMPLETE)
      error "Stack ${stack} is in ROLLBACK_COMPLETE after a failed creation and cannot be updated."
      error "Delete it with ./scripts/destroy.sh, then deploy again."
      exit 1 ;;
    *_IN_PROGRESS)
      error "Stack ${stack} is busy (${status}). Wait until it finishes and try again."
      exit 1 ;;
    *) change_set_type="UPDATE" ;;
  esac

  local change_set
  change_set="deploy-$(date +%Y%m%d-%H%M%S)"
  info "Planning ${stack} (${change_set_type})"

  # CloudFormation accepts at most 51,200 bytes inline. Larger templates go through the
  # artifacts bucket (private; CloudFormation reads it with the caller's permissions).
  local template_source=(--template-body "file://${template}")
  if [[ -n "${TEMPLATE_BUCKET:-}" ]]; then
    local template_key="templates/${stack}.yaml"
    aws s3 cp "$template" "s3://${TEMPLATE_BUCKET}/${template_key}" --region "$REGION" --only-show-errors
    template_source=(--template-url "https://${TEMPLATE_BUCKET}.s3.${REGION}.amazonaws.com/${template_key}")
  fi

  local create_args=(
    --stack-name "$stack"
    --change-set-name "$change_set"
    --change-set-type "$change_set_type"
    "${template_source[@]}"
    --capabilities CAPABILITY_IAM
    --tags "Key=Project,Value=${PROJECT_NAME}" "Key=Environment,Value=${environment_tag}"
    --region "$REGION"
  )
  if (( ${#parameters[@]} > 0 )); then
    create_args+=(--parameters "${parameters[@]}")
  fi
  aws cloudformation create-change-set "${create_args[@]}" > /dev/null

  if ! aws cloudformation wait change-set-create-complete \
      --stack-name "$stack" --change-set-name "$change_set" --region "$REGION" 2>/dev/null; then
    local reason
    reason=$(aws cloudformation describe-change-set \
      --stack-name "$stack" --change-set-name "$change_set" --region "$REGION" \
      --query "StatusReason" --output text)
    aws cloudformation delete-change-set \
      --stack-name "$stack" --change-set-name "$change_set" --region "$REGION"
    if [[ "$reason" == *"didn't contain changes"* || "$reason" == *"No updates are to be performed"* ]]; then
      success "No changes. Stack ${stack} is up to date."
      return 0
    fi
    error "Planning ${stack} failed: ${reason}"
    exit 1
  fi

  if show_plan "$stack" "$change_set"; then
    danger_banner \
      "WARNING: this plan DELETES or REPLACES resources in stack ${stack}." \
      "Data held by those resources (table items, stream records, S3 objects, logs) may be lost." \
      "Review the red lines above before approving."
  fi

  local expected="yes"
  if [[ "$protected" == "true" ]]; then
    production_banner
    expected="$ENVIRONMENT"
  fi

  if ! confirm "Apply these changes to stack ${stack}?" "$expected"; then
    aws cloudformation delete-change-set \
      --stack-name "$stack" --change-set-name "$change_set" --region "$REGION"
    if [[ "$change_set_type" == "CREATE" ]]; then
      # A declined CREATE leaves an empty stack in REVIEW_IN_PROGRESS; remove it.
      aws cloudformation delete-stack --stack-name "$stack" --region "$REGION"
    fi
    warn "Cancelled. Nothing was changed in ${stack}."
    exit 1
  fi

  info "Applying ${stack}"
  aws cloudformation execute-change-set \
    --stack-name "$stack" --change-set-name "$change_set" --region "$REGION"

  local waiter="stack-update-complete"
  [[ "$change_set_type" == "CREATE" ]] && waiter="stack-create-complete"
  if ! aws cloudformation wait "$waiter" --stack-name "$stack" --region "$REGION"; then
    print_failed_events "$stack"
    exit 1
  fi
  success "Stack ${stack} is ready."
}

if [[ -z "${BUDGET_ALERT_EMAIL:-}" ]]; then
  error "BUDGET_ALERT_EMAIL is not set. The bootstrap stack needs it for the monthly cost alert."
  error "Example: export BUDGET_ALERT_EMAIL=you@example.com"
  exit 1
fi

if [[ -z "${DNS_ZONE_NAME:-}" ]]; then
  error "DNS_ZONE_NAME is not set. The bootstrap stack needs it for the DNS zone of the API."
  error "Example: export DNS_ZONE_NAME=pricing.example.com (see docs/deployment.md)"
  exit 1
fi

info "Environment: ${ENVIRONMENT} (protected: ${PROTECTED})"

deploy_stack "$BOOTSTRAP_STACK" infra/bootstrap.yaml false shared \
  "BudgetAlertEmail=${BUDGET_ALERT_EMAIL}" \
  "AlertEmail=${ALERT_EMAIL:-$BUDGET_ALERT_EMAIL}" \
  "DnsZoneName=${DNS_ZONE_NAME}"

ARTIFACTS_BUCKET=$(stack_output "$BOOTSTRAP_STACK" ArtifactsBucketName)
ALERTS_TOPIC_ARN=$(stack_output "$BOOTSTRAP_STACK" AlertsTopicArn)
DNS_ZONE_ID=$(stack_output "$BOOTSTRAP_STACK" DnsZoneId)
TEMPLATE_BUCKET="$ARTIFACTS_BUCKET"

# One build from the repository root builds every module in the right order: pricing-core
# first, because the pricing Lambda includes it. Tests run in ./mvnw verify, not here.
# clean: a jar left over from an older version must never be the one that gets uploaded.
info "Building the API and the Lambda jars"
./mvnw -q -DskipTests clean package

# The API jar goes to S3 before the environment stack is deployed: a new instance downloads it
# on first boot, and CloudFormation waits until that instance reports a healthy API.
API_JAR=$(find api/target -maxdepth 1 -name '*.jar' ! -name '*-plain.jar' | head -n 1)
if [[ -z "$API_JAR" ]]; then
  error "No jar found in api/target after the build."
  exit 1
fi

API_JAR_KEY="api/${ENVIRONMENT}/dynamic-pricing-api.jar"
info "Uploading ${API_JAR} to s3://${ARTIFACTS_BUCKET}/${API_JAR_KEY}"
aws s3 cp "$API_JAR" "s3://${ARTIFACTS_BUCKET}/${API_JAR_KEY}" --region "$REGION" --only-show-errors

# Uploads the jar of one Lambda and sets LAMBDA_CODE_KEY and LAMBDA_CODE_SHA256 for it.
# Lambda jars are built reproducibly (fixed timestamps), so the same code gives the same
# checksum. The S3 key contains the checksum: unchanged code keeps the key, CloudFormation sees
# no change and the function is not touched. CodeSha256 publishes a new version (and a new
# SnapStart snapshot) only when the code really changed.
upload_lambda() {
  local name="$1"
  local jar="lambdas/${name}/target/${name}.jar"
  if [[ ! -f "$jar" ]]; then
    error "No jar found at ${jar} after the build."
    exit 1
  fi
  LAMBDA_CODE_SHA256=$(openssl dgst -sha256 -binary "$jar" | openssl base64)
  LAMBDA_CODE_KEY="lambdas/${name}/$(shasum -a 256 "$jar" | cut -c1-16).jar"

  if aws s3api head-object --bucket "$ARTIFACTS_BUCKET" --key "$LAMBDA_CODE_KEY" --region "$REGION" > /dev/null 2>&1; then
    info "Lambda jar unchanged: s3://${ARTIFACTS_BUCKET}/${LAMBDA_CODE_KEY}"
  else
    info "Uploading ${jar} to s3://${ARTIFACTS_BUCKET}/${LAMBDA_CODE_KEY}"
    aws s3 cp "$jar" "s3://${ARTIFACTS_BUCKET}/${LAMBDA_CODE_KEY}" --region "$REGION" --only-show-errors
  fi
}

upload_lambda demand-counter
DEMAND_COUNTER_KEY="$LAMBDA_CODE_KEY"
DEMAND_COUNTER_SHA256="$LAMBDA_CODE_SHA256"

upload_lambda pricing
PRICING_KEY="$LAMBDA_CODE_KEY"
PRICING_SHA256="$LAMBDA_CODE_SHA256"

upload_lambda api-probe
API_PROBE_KEY="$LAMBDA_CODE_KEY"

# The api-probe Lambda runs inside the default VPC, where the API instance runs, so it can reach
# the API on its private address. The first subnet by availability zone keeps the choice stable
# between deploys; every subnet of the VPC reaches the instance.
PROBE_SUBNET_ID=$(aws ec2 describe-subnets \
  --filters Name=default-for-az,Values=true \
  --region "$REGION" \
  --query "sort_by(Subnets, &AvailabilityZone)[0].SubnetId" \
  --output text)
if [[ -z "$PROBE_SUBNET_ID" || "$PROBE_SUBNET_ID" == "None" ]]; then
  error "No default subnet found in ${REGION}. The API and its probe run in the default VPC."
  exit 1
fi

# The load balancer needs subnets in at least two availability zones and one in the zone of the
# API instance, so it gets the default subnet of every zone.
LOAD_BALANCER_SUBNET_IDS=$(aws ec2 describe-subnets \
  --filters Name=default-for-az,Values=true \
  --region "$REGION" \
  --query "join(',', sort_by(Subnets, &AvailabilityZone)[].SubnetId)" \
  --output text)

# The API load balancer is reachable only from one address. API_ALLOWED_CIDR overrides the
# detected public IP, so the address never has to be stored in the repository.
if [[ -n "${API_ALLOWED_CIDR:-}" ]]; then
  ALLOWED_CIDR="$API_ALLOWED_CIDR"
else
  ALLOWED_CIDR="$(curl -sf https://checkip.amazonaws.com | tr -d '[:space:]')/32"
fi
info "API access allowed from ${ALLOWED_CIDR}"

# while-read instead of mapfile: macOS ships bash 3.2, which has no mapfile.
MAIN_PARAMETERS=()
while IFS= read -r parameter; do
  if [[ -n "${PRICING_MODE:-}" && "$parameter" == PricingMode=* ]]; then
    continue
  fi
  if [[ -n "${PROTECT_DATA:-}" && "$parameter" == ProtectData=* ]]; then
    continue
  fi
  MAIN_PARAMETERS+=("$parameter")
done < <(environment_parameters)
if [[ -n "${PRICING_MODE:-}" ]]; then
  MAIN_PARAMETERS+=("PricingMode=${PRICING_MODE}")
fi
if [[ -n "${PROTECT_DATA:-}" ]]; then
  if [[ "$PROTECT_DATA" != "true" && "$PROTECT_DATA" != "false" ]]; then
    error "PROTECT_DATA must be true or false, got '${PROTECT_DATA}'."
    exit 1
  fi
  MAIN_PARAMETERS+=("ProtectData=${PROTECT_DATA}")
  if [[ "$PROTECT_DATA" == "false" && "$PROTECTED" == "true" ]]; then
    warn "PROTECT_DATA=false: deletion protection of ${ENVIRONMENT}'s tables and user pool goes OFF."
  fi
fi
PRICING_MODE_IN_USE=$(printf '%s\n' "${MAIN_PARAMETERS[@]}" | sed -n 's/^PricingMode=//p')
info "Pricing mode: ${PRICING_MODE_IN_USE:-standard}"
MAIN_PARAMETERS+=(
  "ArtifactsBucketName=${ARTIFACTS_BUCKET}"
  "ApiAllowedCidr=${ALLOWED_CIDR}"
  "DemandCounterCodeKey=${DEMAND_COUNTER_KEY}"
  "DemandCounterCodeSha256=${DEMAND_COUNTER_SHA256}"
  "PricingCodeKey=${PRICING_KEY}"
  "PricingCodeSha256=${PRICING_SHA256}"
  "AlertsTopicArn=${ALERTS_TOPIC_ARN}"
  "ApiProbeCodeKey=${API_PROBE_KEY}"
  "ProbeSubnetId=${PROBE_SUBNET_ID}"
  "LoadBalancerSubnetIds=${LOAD_BALANCER_SUBNET_IDS}"
  "DnsZoneId=${DNS_ZONE_ID}"
  "DnsZoneName=${DNS_ZONE_NAME}"
)

# Instance id before the deploy. Empty when the instance does not exist yet.
INSTANCE_BEFORE=$(stack_output "$MAIN_STACK" ApiInstanceId)

deploy_stack "$MAIN_STACK" infra/stack.yaml "$PROTECTED" "$ENVIRONMENT" "${MAIN_PARAMETERS[@]}"

# A freshly created table is empty; load the catalogue so the environment is usable at once.
# Only when empty, so a redeploy never resets prices. Protected environments are seeded by hand.
if [[ "$PROTECTED" != "true" ]]; then
  ./scripts/seed-products.sh "$ENVIRONMENT" --if-empty
fi

# Names and base prices for the saved Athena queries. Read-only on the table, so it runs in
# every environment.
./scripts/export-catalog.sh "$ENVIRONMENT"

# User data runs only on the first boot, so an instance that already existed does not pick up
# the new jar by itself. SSM Run Command restarts the service (which downloads the jar before
# every start) and waits for the health check. No SSH, no open port 22. A new or replaced
# instance already runs the uploaded jar, so it is skipped.
INSTANCE_ID=$(stack_output "$MAIN_STACK" ApiInstanceId)
if [[ -n "$INSTANCE_BEFORE" && "$INSTANCE_BEFORE" != "None" && "$INSTANCE_BEFORE" == "$INSTANCE_ID" ]]; then
  info "Restarting the API on ${INSTANCE_ID} to load the new jar"
  # shellcheck disable=SC2016  # $(seq ...) must run on the instance, not locally
  COMMAND_ID=$(aws ssm send-command \
    --instance-ids "$INSTANCE_ID" \
    --document-name AWS-RunShellScript \
    --comment "Restart dynamic-pricing-api with the new jar" \
    --parameters 'commands=["systemctl restart dynamic-pricing-api","for attempt in $(seq 1 18); do curl -sf http://localhost:8080/actuator/health && exit 0; sleep 5; done; exit 1"]' \
    --region "$REGION" \
    --query "Command.CommandId" \
    --output text)

  if aws ssm wait command-executed --command-id "$COMMAND_ID" --instance-id "$INSTANCE_ID" --region "$REGION"; then
    success "API restarted and healthy."
  else
    error "API restart failed. Output of the command on the instance:"
    aws ssm get-command-invocation \
      --command-id "$COMMAND_ID" --instance-id "$INSTANCE_ID" --region "$REGION" \
      --query "[StandardOutputContent, StandardErrorContent]" --output text >&2 || true
    exit 1
  fi
fi

aws cloudformation describe-stacks \
  --stack-name "$MAIN_STACK" \
  --region "$REGION" \
  --query "Stacks[0].Outputs" \
  --output table

# Alarms reach the inbox only after the link in AWS's confirmation email was clicked once.
# The subscription is not a secret, but its endpoint is a personal address: only its state is printed.
PENDING_SUBSCRIPTIONS=$(aws sns list-subscriptions-by-topic \
  --topic-arn "$ALERTS_TOPIC_ARN" \
  --region "$REGION" \
  --query "length(Subscriptions[?SubscriptionArn=='PendingConfirmation'])" \
  --output text)
if [[ "$PENDING_SUBSCRIPTIONS" != "0" ]]; then
  warn "The alerts email subscription is not confirmed yet. Click the link in the email from AWS Notifications."
fi
