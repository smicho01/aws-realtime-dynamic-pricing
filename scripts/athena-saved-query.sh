#!/usr/bin/env bash
# Runs one of the saved Athena queries of an environment by name, or lists them.
#
# The queries live in infra/stack.yaml (AWS::Athena::NamedQuery) and show up in the Athena
# console under "Saved queries" of the workgroup. Values for the ? marks follow the name, in
# order, as plain text: the script adds the single quotes Athena expects for strings.
# Hours are 'yyyy-MM-dd-HH' and times 'yyyy-MM-dd HH:mm', both UTC.
#
# Usage:
#   ./scripts/athena-saved-query.sh np                      # list the saved queries and their parameters
#   ./scripts/athena-saved-query.sh np funnel-by-product 2026-12-13-09 2026-12-13-12
#   ./scripts/athena-saved-query.sh np why-price-changed p-005 "2026-12-13 14:32" "2026-12-13 14:32" "2026-12-13 14:32"
# Requires: aws CLI v2, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"
QUERY_NAME="${2:-}"
WORK_GROUP="${PROJECT_NAME}-${ENVIRONMENT}"

# list-named-queries returns ids only, at most 50 per page; batch-get takes up to 50 ids.
named_queries() {
  local ids
  ids=$(aws athena list-named-queries --work-group "$WORK_GROUP" --region "$REGION" \
    --max-items 50 --query "NamedQueryIds" --output json)
  if [[ "$(echo "$ids" | jq 'length')" == "0" ]]; then
    echo '[]'
    return
  fi
  # shellcheck disable=SC2046  # one argument per id is intended
  aws athena batch-get-named-query --region "$REGION" --output json \
    --named-query-ids $(echo "$ids" | jq -r '.[]') \
    | jq '.NamedQueries | sort_by(.Name)'
}

QUERIES=$(named_queries)

if [[ -z "$QUERY_NAME" ]]; then
  info "Saved queries in workgroup ${WORK_GROUP}"
  echo "$QUERIES" | jq -r '.[] | "\(.Name)\n    \(.Description // "")\n"'
  exit 0
fi

SQL=$(echo "$QUERIES" | jq -r --arg name "$QUERY_NAME" 'map(select(.Name == $name)) | first | .QueryString // empty')
if [[ -z "$SQL" ]]; then
  error "No saved query named '${QUERY_NAME}' in workgroup ${WORK_GROUP}."
  error "Available: $(echo "$QUERIES" | jq -r '[.[].Name] | join(", ")')"
  exit 1
fi

VALUES=("${@:3}")
EXPECTED=$(printf '%s' "$SQL" | tr -cd '?' | wc -c | tr -d ' ')
if (( ${#VALUES[@]} != EXPECTED )); then
  error "${QUERY_NAME} takes ${EXPECTED} values, got ${#VALUES[@]}."
  error "$(echo "$QUERIES" | jq -r --arg name "$QUERY_NAME" 'map(select(.Name == $name)) | first | .Description')"
  exit 1
fi

# Every parameter of the saved queries is a string: quote it, doubling any quote inside.
PARAMETERS=()
if (( ${#VALUES[@]} > 0 )); then
  for value in "${VALUES[@]}"; do
    PARAMETERS+=("'${value//\'/\'\'}'")
  done
fi

info "Running ${QUERY_NAME}"
if (( ${#PARAMETERS[@]} > 0 )); then
  "$(dirname "$0")/athena-query.sh" "$ENVIRONMENT" "$SQL" "${PARAMETERS[@]}"
else
  "$(dirname "$0")/athena-query.sh" "$ENVIRONMENT" "$SQL"
fi
