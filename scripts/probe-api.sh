#!/usr/bin/env bash
# Runs the api-probe Lambda once, the way its schedules do, and prints the result.
#
#   health    calls the health endpoint over the private network
#   security  tries to get into the API without credentials; every attempt must be BLOCKED
#
# The probe holds no credentials, so this script needs none beyond invoking the function.
#
# Usage:
#   ./scripts/probe-api.sh np             # health
#   ./scripts/probe-api.sh np security
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"
CHECK="${2:-health}"
case "$CHECK" in
  health|security) ;;
  *) error "Unknown check: ${CHECK}. Use health or security."; exit 1 ;;
esac

FUNCTION="${PROJECT_NAME}-${ENVIRONMENT}-api-probe"
RESULT_FILE=$(mktemp)
trap 'rm -f "$RESULT_FILE"' EXIT

info "Running the ${CHECK} check of ${FUNCTION}"
FUNCTION_ERROR=$(aws lambda invoke \
  --function-name "$FUNCTION" \
  --payload "{\"check\":\"${CHECK}\"}" \
  --cli-binary-format raw-in-base64-out \
  --region "$REGION" \
  --query FunctionError \
  --output text \
  "$RESULT_FILE")
if [[ "$FUNCTION_ERROR" != "None" ]]; then
  error "The probe failed:"
  jq . "$RESULT_FILE" >&2
  exit 1
fi

if [[ "$CHECK" == "health" ]]; then
  jq . "$RESULT_FILE"
  if [[ "$(jq -r .healthy "$RESULT_FILE")" == "true" ]]; then
    success "API healthy."
  else
    error "API unhealthy."
    exit 1
  fi
  exit 0
fi

jq -r '.attempts[] | [.name, (.statusCode | tostring), .outcome] | @tsv' "$RESULT_FILE" \
  | awk -F'\t' 'BEGIN { printf "%-24s %-7s %s\n", "ATTEMPT", "STATUS", "OUTCOME" } { printf "%-24s %-7s %s\n", $1, $2, $3 }'
echo
BREACHES=$(jq '[.attempts[] | select(.outcome == "BREACH")] | length' "$RESULT_FILE")
BLOCKED=$(jq '[.attempts[] | select(.outcome == "BLOCKED")] | length' "$RESULT_FILE")
TOTAL=$(jq '.attempts | length' "$RESULT_FILE")
if [[ "$BREACHES" != "0" ]]; then
  error "${BREACHES} of ${TOTAL} attempts got into the API."
  exit 1
fi
if [[ "$BLOCKED" != "$TOTAL" ]]; then
  warn "No breach, but $((TOTAL - BLOCKED)) of ${TOTAL} attempts got no regular refusal (server error or no answer)."
  exit 1
fi
success "All ${TOTAL} attempts were blocked."
