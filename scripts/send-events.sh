#!/usr/bin/env bash
# Sends a burst of shopper events for one product through the API, to see the pricing react
# without the traffic generator.
#
# Every event gets a new id from uuidgen. The API accepts at most 500 events per request,
# so larger bursts go out in several requests. Authenticates as the traffic-generator app
# client with one access token for the whole burst.
#
# Usage: ./scripts/send-events.sh <environment> <product-id> <count> [view|cart|order]
# Example: ./scripts/send-events.sh np p-005 200          # 200 views of p-005
#          ./scripts/send-events.sh np p-005 20 order     # 20 orders of p-005
# Requires: aws CLI v2, curl, jq, uuidgen
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws curl jq uuidgen

usage() {
  echo "Usage: $0 <environment> <product-id> <count> [view|cart|order]"
}

if [[ $# -lt 3 ]]; then
  usage
  exit 1
fi

load_environment "$1"
PRODUCT_ID="$2"
COUNT="$3"
TYPE="${4:-view}"

if ! [[ "$COUNT" =~ ^[1-9][0-9]*$ ]]; then
  error "Count must be a positive number: ${COUNT}"
  exit 1
fi
case "$TYPE" in
  view|cart|order) ;;
  *) error "Unknown event type: ${TYPE}"; usage; exit 1 ;;
esac

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
if [[ -z "$API_URL" || "$API_URL" == "None" ]]; then
  error "No ApiUrl output in stack ${MAIN_STACK}. Is the environment deployed?"
  exit 1
fi

load_client_credentials traffic-generator
ACCESS_TOKEN=$(fetch_access_token)
unset CLIENT_SECRET

MAX_BATCH=500
sent=0
while (( sent < COUNT )); do
  batch_size=$(( COUNT - sent < MAX_BATCH ? COUNT - sent : MAX_BATCH ))
  occurred_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)

  body=$(for _ in $(seq 1 "$batch_size"); do uuidgen; done | jq -R -s -c \
    --arg type "$TYPE" --arg productId "$PRODUCT_ID" --arg occurredAt "$occurred_at" '
      split("\n") | map(select(length > 0)) | map({
        eventId: ascii_downcase, type: $type, productId: $productId,
        sessionId: "s-burst", occurredAt: $occurredAt
      })')

  response=$(printf 'header = "Authorization: Bearer %s"\n' "$ACCESS_TOKEN" | curl -s --config - \
    -w '\n%{http_code}' -X POST "${API_URL}/events" \
    -H 'Content-Type: application/json' -d "$body")
  status=$(echo "$response" | tail -n 1)
  if [[ "$status" != "202" ]]; then
    error "The API answered ${status}: $(echo "$response" | sed '$d')"
    exit 1
  fi

  sent=$(( sent + batch_size ))
  info "Sent ${sent}/${COUNT} ${TYPE} events for ${PRODUCT_ID}"
done

success "Done. The pricing function picks the burst up within a minute."
