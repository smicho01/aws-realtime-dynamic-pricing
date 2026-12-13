#!/usr/bin/env bash
# Removes one environment, or the shared bootstrap stack, Terraform style: shows
# everything that will be deleted in a red alert and continues only after approval.
#
# <environment>: empties the data bucket (once it exists) and deletes the environment stack
#   with everything in it: tables, stream, functions, Firehose, bucket, Glue table, Athena
#   workgroup, roles, log groups. Empties the bucket again and retries once when Firehose
#   delivered a last file in the meantime.
# --bootstrap: deletes the shared bootstrap stack with the artifacts bucket and the budget alert.
#   Refused while any environment stack still exists.
#
# Usage:
#   ./scripts/destroy.sh np
#   ./scripts/destroy.sh pr                 # protected: type "pr" to approve
#   ./scripts/destroy.sh --bootstrap
#   ./scripts/destroy.sh np --auto-approve  # no questions, for CI (not allowed for protected)
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

usage() {
  echo "Usage: $0 <environment> [--auto-approve]"
  echo "       $0 --bootstrap [--auto-approve]"
  echo "Environments: $(environment_names | paste -sd ' ' -)"
}

AUTO_APPROVE=false
DESTROY_BOOTSTRAP=false
ENVIRONMENT_ARG=""
for arg in "$@"; do
  case "$arg" in
    --bootstrap) DESTROY_BOOTSTRAP=true ;;
    --auto-approve) AUTO_APPROVE=true ;;
    -h|--help) usage; exit 0 ;;
    -*) error "Unknown option: $arg"; usage; exit 1 ;;
    *) ENVIRONMENT_ARG="$arg" ;;
  esac
done

if [[ "$DESTROY_BOOTSTRAP" == "true" && -n "$ENVIRONMENT_ARG" ]]; then
  error "Use either an environment or --bootstrap, not both."
  usage
  exit 1
fi

if [[ "$DESTROY_BOOTSTRAP" == "true" ]]; then
  REMAINING=()
  while read -r env; do
    if [[ "$(stack_status "${PROJECT_NAME}-${env}")" != "DOES_NOT_EXIST" ]]; then
      REMAINING+=("${PROJECT_NAME}-${env}")
    fi
  done < <(environment_names)
  if (( ${#REMAINING[@]} > 0 )); then
    error "The bootstrap stack is shared. Destroy these environment stacks first: ${REMAINING[*]}"
    exit 1
  fi
  STACK="$BOOTSTRAP_STACK"
  BUCKET_OUTPUT="ArtifactsBucketName"
  PROTECTED=false
  EXPECTED="yes"
else
  load_environment "$ENVIRONMENT_ARG"
  guard_auto_approve
  STACK="$MAIN_STACK"
  BUCKET_OUTPUT="DataBucketName"
  EXPECTED="yes"
  [[ "$PROTECTED" == "true" ]] && EXPECTED="$ENVIRONMENT"
fi

if [[ "$(stack_status "$STACK")" == "DOES_NOT_EXIST" ]]; then
  success "Stack ${STACK} does not exist. Nothing to destroy."
  exit 0
fi

BUCKET=$(stack_output "$STACK" "$BUCKET_OUTPUT")

echo
echo "${BOLD}The following resources will be PERMANENTLY DELETED:${RESET}"
echo
echo "${RED}Stack ${STACK}:${RESET}"
aws cloudformation list-stack-resources \
  --stack-name "$STACK" \
  --region "$REGION" \
  --query "StackResourceSummaries[].[LogicalResourceId, ResourceType, PhysicalResourceId]" \
  --output text | while IFS=$'\t' read -r logical type physical; do
    echo "  ${RED}- ${logical} (${type}) ${physical}${RESET}"
  done
if [[ -n "$BUCKET" && "$BUCKET" != "None" ]]; then
  OBJECT_COUNT=$(aws s3 ls "s3://${BUCKET}" --recursive --summarize --region "$REGION" 2>/dev/null \
    | awk '/Total Objects:/ {print $3}')
  echo "  ${RED}- all ${OBJECT_COUNT:-0} objects in s3://${BUCKET}${RESET}"
fi

danger_banner \
  "DESTROY: stack ${STACK} and all its data will be deleted." \
  "Table items, stream records, S3 objects and logs cannot be recovered." \
  "There is no undo."
[[ "$PROTECTED" == "true" ]] && production_banner

if ! confirm "Do you really want to destroy these resources?" "$EXPECTED"; then
  warn "Cancelled. Nothing was deleted."
  exit 1
fi

empty_bucket() {
  if [[ -n "$BUCKET" && "$BUCKET" != "None" ]]; then
    info "Emptying s3://${BUCKET}"
    aws s3 rm "s3://${BUCKET}" --recursive --region "$REGION" > /dev/null
  fi
}

delete_stack() {
  info "Deleting stack ${STACK}"
  aws cloudformation delete-stack --stack-name "$STACK" --region "$REGION"
  aws cloudformation wait stack-delete-complete --stack-name "$STACK" --region "$REGION"
}

# Firehose can still deliver its last buffered file after the bucket was emptied (the pricing
# function publishes price changes every minute even without traffic). The bucket then fails
# to delete while everything else, Firehose included, is already gone. Nothing writes any more
# at that point, so emptying the bucket once more and deleting again always finishes the job.
empty_bucket
if ! delete_stack; then
  if [[ -n "$BUCKET" && "$BUCKET" != "None" ]]; then
    warn "Delete failed, most likely files written to the bucket after it was emptied. Retrying once."
    empty_bucket
    if delete_stack; then
      success "Stack ${STACK} deleted."
      exit 0
    fi
  fi
  print_failed_events "$STACK"
  exit 1
fi
success "Stack ${STACK} deleted."
