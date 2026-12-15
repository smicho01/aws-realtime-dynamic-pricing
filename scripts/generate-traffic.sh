#!/usr/bin/env bash
# Runs the traffic generator against one environment as the traffic-generator app client.
#
# Reads the API URL, token URL and client id from the stack and the client secret from Cognito,
# and hands them to traffic/generate.py as environment variables of that one process: nothing
# is written to disk or shown in the process list. The generator fetches one access token and
# reuses it for its hour. Every other argument goes to the generator unchanged.
#
# Usage: ./scripts/generate-traffic.sh <environment> [generator options]
# Example: ./scripts/generate-traffic.sh np --sessions-per-minute 120 --hot-product p-007 --duration 20
#          ./scripts/generate-traffic.sh np --bot-product p-019 --bot-rotate-sessions --duration 10
# Requires: aws CLI v2, jq, python3
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq python3

load_environment "${1:-}"
shift

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
if [[ -z "$API_URL" || "$API_URL" == "None" ]]; then
  error "No ApiUrl output in stack ${MAIN_STACK}. Is the environment deployed?"
  exit 1
fi
load_client_credentials traffic-generator

info "Traffic against ${API_URL} as app client traffic-generator"
COGNITO_TOKEN_URL="$TOKEN_URL" COGNITO_CLIENT_ID="$CLIENT_ID" COGNITO_CLIENT_SECRET="$CLIENT_SECRET" \
  exec python3 "$(dirname "$0")/../traffic/generate.py" --api-url "$API_URL" "$@"
