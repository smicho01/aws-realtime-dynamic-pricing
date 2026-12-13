#!/usr/bin/env bash
# Starts the demo UI (Vite dev server, http://localhost:5173) against one environment as the
# demo-ui app client.
#
# Reads the API URL, token URL and client id from the stack and the client secret from Cognito,
# and hands them to the dev server as environment variables of that one process. The dev server
# keeps the access token in memory and adds it to the API calls it forwards
# (ui/dev-server/apiProxy.ts); the browser sees neither the secret nor the token. Nothing is
# written to disk.
#
# Usage: ./scripts/run-ui.sh <environment>
# Requires: aws CLI v2, jq, Node 20.19+ or 22.12+ with ui/node_modules installed (cd ui && npm install)
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq npm

load_environment "${1:-}"

UI_DIR="$(cd "$(dirname "$0")/../ui" && pwd)"
if [[ ! -d "${UI_DIR}/node_modules" ]]; then
  error "ui/node_modules is missing. Run: (cd ui && npm install)"
  exit 1
fi

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
if [[ -z "$API_URL" || "$API_URL" == "None" ]]; then
  error "No ApiUrl output in stack ${MAIN_STACK}. Is the environment deployed?"
  exit 1
fi
load_client_credentials demo-ui

info "Demo UI against ${API_URL} as app client demo-ui: http://localhost:5173"
cd "$UI_DIR"
API_URL="$API_URL" COGNITO_TOKEN_URL="$TOKEN_URL" COGNITO_CLIENT_ID="$CLIENT_ID" COGNITO_CLIENT_SECRET="$CLIENT_SECRET" \
  exec npm run dev
