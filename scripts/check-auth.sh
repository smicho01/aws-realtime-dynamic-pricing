#!/usr/bin/env bash
# Checks the API authentication of one environment end to end, without printing any secret
# or token:
#   1. for every app client it fetches an access token from Cognito and checks what the token
#      says (client, scopes, issuer, lifetime);
#   2. it calls the API without a token, with a forged one and with a real one, and checks that
#      only the real one gets in. POST /events is called with an empty batch, which passes the
#      token check and then fails validation, so no event is ever published.
#
# Costs one Cognito token request per app client (about $0.00225 each).
#
# Usage: ./scripts/check-auth.sh <environment>
# Requires: aws CLI v2, curl, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws curl jq

load_environment "${1:-}"

ISSUER_URI=$(stack_output "$MAIN_STACK" IssuerUri)
info "Issuer: ${ISSUER_URI}"
info "Token endpoint: $(stack_output "$MAIN_STACK" TokenUrl)"

failures=0
check() {
  if [[ "$2" == "$3" ]]; then
    success "  OK   $1: $2"
  else
    error "  FAIL $1: expected '$3', got '$2'"
    failures=$(( failures + 1 ))
  fi
}

# Status code of an API call. The token goes to curl through stdin, never as an argument.
api_status() {
  local method="$1" path="$2" token="${3:-}"
  {
    if [[ -n "$token" ]]; then
      printf 'header = "Authorization: Bearer %s"\n' "$token"
    fi
  } | curl -s -o /dev/null -w '%{http_code}' --config - -X "$method" "${API_URL}${path}" \
    -H 'Content-Type: application/json' ${4:+--data "$4"}
}

API_TOKEN=""
for client in traffic-generator demo-ui; do
  info "App client ${client}"
  load_client_credentials "$client"
  TOKEN=$(fetch_access_token)
  CLAIMS=$(jwt_claims "$TOKEN")
  check "client_id" "$(jq -r '.client_id' <<< "$CLAIMS")" "$CLIENT_ID"
  check "issuer" "$(jq -r '.iss' <<< "$CLAIMS")" "$ISSUER_URI"
  check "token_use" "$(jq -r '.token_use' <<< "$CLAIMS")" "access"
  check "scopes" "$(jq -r '.scope | split(" ") | sort | join(" ")' <<< "$CLAIMS")" \
    "dynamic-pricing-api/events.write dynamic-pricing-api/products.read"
  check "lifetime in minutes" "$(jq -r '(.exp - .iat) / 60' <<< "$CLAIMS")" "60"
  if [[ -z "$API_TOKEN" ]]; then
    API_TOKEN="$TOKEN"
  fi
  unset TOKEN CLIENT_SECRET
done

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
info "API ${API_URL}"
FORGED_TOKEN="$(printf '{"alg":"none"}' | base64 | tr -d '=').$(printf '{"token_use":"access"}' | base64 | tr -d '=')."
check "GET /actuator/health without a token" "$(api_status GET /actuator/health)" "200"
check "GET /products without a token" "$(api_status GET /products)" "401"
check "GET /products with a forged token" "$(api_status GET /products "$FORGED_TOKEN")" "401"
check "GET /products with a token" "$(api_status GET /products "$API_TOKEN")" "200"
check "POST /events without a token" "$(api_status POST /events "" "[]")" "401"
check "POST /events (empty batch) with a token" "$(api_status POST /events "$API_TOKEN" "[]")" "400"
unset API_TOKEN

if (( failures > 0 )); then
  error "${failures} check(s) failed."
  exit 1
fi
success "Cognito issues the expected tokens and the API accepts only them."
