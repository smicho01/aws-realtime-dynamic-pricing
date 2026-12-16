#!/usr/bin/env bash
# Writes a Postman environment for one deployed environment:
# api/postman/<environment>.private.postman_environment.json with the API base URL, the Cognito
# token URL, the scopes, and the client id and secret of the traffic-generator app client.
# Import it in Postman together with api/postman/dynamic-pricing.postman_collection.json, run
# "1. Auth (Cognito) / Get access token" once an hour, then call the API.
#
# The file holds a client secret: it is git-ignored (the script refuses to write it otherwise),
# readable by you only (chmod 600), and the secret is marked as a secret variable. Delete the
# file after the import. Keep the environment in a private Postman workspace, never a public or
# team one. Run the script again after the environment was recreated: a new pool means new
# clients.
#
# Usage: ./scripts/postman-env.sh <environment>
# Requires: aws CLI v2, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
load_client_credentials traffic-generator

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
TARGET="${ROOT_DIR}/api/postman/${ENVIRONMENT}.private.postman_environment.json"

if ! git -C "$ROOT_DIR" check-ignore -q "$TARGET"; then
  error "${TARGET} is not git-ignored. Refusing to write a secret into it."
  exit 1
fi

umask 077
jq -n --arg name "dynamic-pricing ${ENVIRONMENT}" --arg baseUrl "$API_URL" --arg tokenUrl "$TOKEN_URL" \
  --arg clientId "$CLIENT_ID" --arg clientSecret "$CLIENT_SECRET" '
  {
    name: $name,
    values: [
      {key: "baseUrl", value: $baseUrl, type: "default", enabled: true},
      {key: "tokenUrl", value: $tokenUrl, type: "default", enabled: true},
      {key: "scope", value: "dynamic-pricing-api/products.read dynamic-pricing-api/events.write", type: "default", enabled: true},
      {key: "clientId", value: $clientId, type: "default", enabled: true},
      {key: "clientSecret", value: $clientSecret, type: "secret", enabled: true},
      {key: "accessToken", value: "", type: "secret", enabled: true},
      {key: "accessTokenExpiresAt", value: "", type: "default", enabled: true}
    ],
    _postman_variable_scope: "environment"
  }' > "$TARGET"
chmod 600 "$TARGET"
success "Written ${TARGET} (client traffic-generator)."
echo "Import it in Postman (Import, then the file), delete it afterwards: rm '${TARGET}'"
