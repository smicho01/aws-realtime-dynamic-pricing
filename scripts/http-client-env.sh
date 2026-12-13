#!/usr/bin/env bash
# Writes api/http/http-client.private.env.json for the IntelliJ HTTP Client: base URL, token URL,
# client id and secret of the traffic-generator app client of one environment. The requests in
# api/http/*.http then get their token through {{$auth.token("cognito")}}; IntelliJ fetches it
# once and reuses it until it expires.
#
# The file holds a client secret: it is git-ignored and readable by you only (chmod 600).
# Run it again after the environment was recreated, because a new pool means new clients.
# Environment "local" gets the same client, for an API started with COGNITO_ISSUER_URI set.
#
# Usage: ./scripts/http-client-env.sh <environment>
# Requires: aws CLI v2, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
load_client_credentials traffic-generator

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
TARGET="${ROOT_DIR}/api/http/http-client.private.env.json"

if ! git -C "$ROOT_DIR" check-ignore -q "$TARGET"; then
  error "${TARGET} is not git-ignored. Refusing to write a secret into it."
  exit 1
fi

umask 077
jq -n --arg env "$ENVIRONMENT" --arg baseUrl "$API_URL" --arg tokenUrl "$TOKEN_URL" \
  --arg clientId "$CLIENT_ID" --arg clientSecret "$CLIENT_SECRET" '
  {tokenUrl: $tokenUrl, clientId: $clientId, clientSecret: $clientSecret} as $client
  | {($env): ($client + {baseUrl: $baseUrl}), local: $client}' > "$TARGET"
chmod 600 "$TARGET"
success "Written ${TARGET} for environments ${ENVIRONMENT} and local (client traffic-generator)."
