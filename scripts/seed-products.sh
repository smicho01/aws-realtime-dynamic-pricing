#!/usr/bin/env bash
# Loads the product catalogue from infra/seed/products.json into the products table.
#
# Every product starts at its base price: currentPrice = basePrice, version = 0.
# Items are written with BatchWriteItem in chunks of 25 (the API limit). Items that
# DynamoDB returns as UnprocessedItems (throttling) are retried with backoff.
# Writing the same productId again overwrites the item, so the script is idempotent
# and also works as "reset all prices to base".
#
# Usage:
#   ./scripts/seed-products.sh np              # load or reset the catalogue
#   ./scripts/seed-products.sh np --if-empty   # load only when the table has no items (used by deploy.sh)
#   ./scripts/seed-products.sh pr              # protected: type "pr" to approve
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

BATCH_SIZE=25
MAX_ATTEMPTS=5

usage() {
  echo "Usage: $0 <environment> [--if-empty]"
  echo "Environments: $(environment_names | paste -sd ' ' -)"
}

IF_EMPTY=false
ENVIRONMENT_ARG=""
for arg in "$@"; do
  case "$arg" in
    --if-empty) IF_EMPTY=true ;;
    -h|--help) usage; exit 0 ;;
    -*) error "Unknown option: $arg"; usage; exit 1 ;;
    *) ENVIRONMENT_ARG="$arg" ;;
  esac
done

load_environment "$ENVIRONMENT_ARG"
cd "$(dirname "$0")/.."

SEED_FILE="infra/seed/products.json"
TABLE=$(stack_output "$MAIN_STACK" ProductsTableName)
if [[ -z "$TABLE" || "$TABLE" == "None" ]]; then
  error "No products table found in stack ${MAIN_STACK}. Deploy it first: ./scripts/deploy.sh ${ENVIRONMENT}"
  exit 1
fi

# Catches mistakes in the seed file before anything is written.
if ! jq -e '
    type == "array" and length > 0
    and all(.[]; (.productId | type == "string")
                 and (.name | type == "string")
                 and (.category | type == "string")
                 and (.basePrice | type == "number" and . > 0)
                 and (.stock | type == "number" and . >= 0)
                 and (.baselineDemand | type == "number" and . > 0))
    and (map(.productId) | length == (unique | length))
  ' "$SEED_FILE" > /dev/null; then
  error "${SEED_FILE} is invalid: every product needs productId, name, category, basePrice > 0,"
  error "stock >= 0 and baselineDemand > 0, and productIds must be unique."
  exit 1
fi

if [[ "$IF_EMPTY" == "true" ]]; then
  existing=$(aws dynamodb scan --table-name "$TABLE" --select COUNT \
    --region "$REGION" --query "Count" --output text)
  if [[ "$existing" != "0" ]]; then
    success "Table ${TABLE} already has ${existing} products. Seed skipped."
    exit 0
  fi
fi

if [[ "$PROTECTED" == "true" ]]; then
  production_banner
  if ! confirm "Overwrite all products and reset prices in ${TABLE}?" "$ENVIRONMENT"; then
    warn "Cancelled. Nothing was written."
    exit 1
  fi
fi

PRODUCT_COUNT=$(jq 'length' "$SEED_FILE")
NOW=$(date -u +%Y-%m-%dT%H:%M:%SZ)
info "Seeding ${PRODUCT_COUNT} products into ${TABLE}"

# Converts one chunk of the seed file into a BatchWriteItem request in DynamoDB JSON,
# where every value is typed: {"S": "text"} or {"N": "12.5"} (numbers travel as strings).
batch_request() {
  jq -c --arg table "$TABLE" --arg now "$NOW" --argjson start "$1" --argjson size "$BATCH_SIZE" '
    {($table): (.[$start:$start + $size] | map({PutRequest: {Item: {
      productId:      {S: .productId},
      name:           {S: .name},
      category:       {S: .category},
      basePrice:      {N: (.basePrice | tostring)},
      currentPrice:   {N: (.basePrice | tostring)},
      stock:          {N: (.stock | tostring)},
      baselineDemand: {N: (.baselineDemand | tostring)},
      version:        {N: "0"},
      priceUpdatedAt: {S: $now}
    }}}))}
  ' "$SEED_FILE"
}

# Returns the items DynamoDB did not write, as a BatchWriteItem request, or {} when all were
# written. Reads the whole response: an empty map in UnprocessedItems is not always printed
# as {} by the CLI, so the check must not depend on its exact text.
unprocessed_items() {
  jq -c '(.UnprocessedItems // {}) | with_entries(select(.value | length > 0))'
}

start=0
while (( start < PRODUCT_COUNT )); do
  request=$(batch_request "$start")
  attempt=1
  while true; do
    response=$(aws dynamodb batch-write-item --request-items "$request" \
      --region "$REGION" --output json)
    [[ -z "$response" ]] && response='{}'
    request=$(echo "$response" | unprocessed_items)
    if [[ "$request" == "{}" ]]; then
      break
    fi
    if (( attempt >= MAX_ATTEMPTS )); then
      error "DynamoDB still rejected items after ${MAX_ATTEMPTS} attempts."
      exit 1
    fi
    warn "Retrying $(echo "$request" | jq '[.[] | length] | add') unprocessed items (attempt ${attempt})."
    sleep $(( attempt * attempt ))
    attempt=$(( attempt + 1 ))
  done
  start=$(( start + BATCH_SIZE ))
done

count=$(aws dynamodb scan --table-name "$TABLE" --select COUNT \
  --region "$REGION" --query "Count" --output text)
success "Done. Table ${TABLE} holds ${count} products."