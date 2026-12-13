#!/usr/bin/env bash
# Writes a snapshot of the product catalogue to the data lake, for the saved Athena queries:
# names and base prices, which the events do not carry.
#
# Reads the products table (one scan, a few dozen items) and writes newline-delimited JSON to
# s3://<data bucket>/catalog/products/products.json, the location of the Glue table
# "products". Overwrites the previous snapshot. Current prices are left out on purpose: they
# change every minute and the price_changed events already record them.
# deploy.sh runs it after every deploy; run it by hand after changing the catalogue.
#
# Usage: ./scripts/export-catalog.sh np
# Requires: aws CLI v2, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"

TABLE=$(stack_output "$MAIN_STACK" ProductsTableName)
BUCKET=$(stack_output "$MAIN_STACK" DataBucketName)
if [[ -z "$TABLE" || "$TABLE" == "None" || -z "$BUCKET" || "$BUCKET" == "None" ]]; then
  error "Products table or data bucket not found in stack ${MAIN_STACK}. Deploy it first: ./scripts/deploy.sh ${ENVIRONMENT}"
  exit 1
fi

KEY="catalog/products/products.json"
NOW=$(date -u +%Y-%m-%dT%H:%M:%SZ)

# "name" is a reserved word in DynamoDB expressions, hence #name. The CLI follows the pages.
CATALOGUE=$(aws dynamodb scan \
  --table-name "$TABLE" \
  --projection-expression "productId, #name, category, basePrice, baselineDemand" \
  --expression-attribute-names '{"#name": "name"}' \
  --region "$REGION" \
  --output json \
  | jq -c --arg now "$NOW" '.Items | sort_by(.productId.S)[] | {
      productId: .productId.S,
      name: .name.S,
      category: .category.S,
      basePrice: (.basePrice.N | tonumber),
      baselineDemand: (.baselineDemand.N | tonumber),
      exportedAt: $now
    }')

COUNT=$(printf '%s' "$CATALOGUE" | grep -c . || true)
if [[ "$COUNT" == "0" ]]; then
  warn "Table ${TABLE} is empty. Catalogue snapshot not written."
  exit 0
fi

printf '%s\n' "$CATALOGUE" | aws s3 cp - "s3://${BUCKET}/${KEY}" \
  --content-type application/x-ndjson --region "$REGION" --only-show-errors
success "Catalogue snapshot of ${COUNT} products written to s3://${BUCKET}/${KEY}"
