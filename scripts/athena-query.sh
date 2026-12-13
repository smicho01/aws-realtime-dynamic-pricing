#!/usr/bin/env bash
# Runs one SQL query in the Athena workgroup of an environment and prints the result as a table.
#
# The workgroup decides where results go (the data bucket, encrypted) and cancels queries that
# would scan more than 1 GB. The database of the environment is the default, so the query can
# say "events" instead of "dynamic_pricing_np.events". Filter on dt to scan only the hours you
# need: dt is the hour of arrival in UTC, for example '2026-12-13-10'.
#
# Values for the ? marks of a parameterized query follow the query, one argument each, as SQL
# literals: strings in single quotes.
#
# Usage:
#   ./scripts/athena-query.sh np "SELECT type, count(*) AS events FROM events GROUP BY type"
#   ./scripts/athena-query.sh np "SELECT count(*) FROM events WHERE dt = ?" "'2026-12-13-10'"
#   ./scripts/athena-query.sh np < query.sql
# Prints at most the first 1000 rows.
# Requires: aws CLI v2, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"
PARAMETERS=("${@:3}")
if [[ -n "${2:-}" ]]; then
  SQL="$2"
elif [[ ! -t 0 ]]; then
  SQL="$(cat)"
else
  error "No query. Pass it as the second argument or on standard input."
  exit 1
fi

WORK_GROUP="${PROJECT_NAME}-${ENVIRONMENT}"
DATABASE="dynamic_pricing_${ENVIRONMENT}"

START_ARGUMENTS=(
  --work-group "$WORK_GROUP"
  --query-execution-context "Database=${DATABASE}"
  --query-string "$SQL"
  --region "$REGION"
  --query "QueryExecutionId"
  --output text
)
if (( ${#PARAMETERS[@]} > 0 )); then
  START_ARGUMENTS+=(--execution-parameters "${PARAMETERS[@]}")
fi
QUERY_ID=$(aws athena start-query-execution "${START_ARGUMENTS[@]}")

while true; do
  execution=$(aws athena get-query-execution --query-execution-id "$QUERY_ID" --region "$REGION" --output json)
  state=$(echo "$execution" | jq -r '.QueryExecution.Status.State')
  case "$state" in
    SUCCEEDED) break ;;
    FAILED|CANCELLED)
      error "Query ${state}: $(echo "$execution" | jq -r '.QueryExecution.Status.StateChangeReason // "no reason given"')"
      exit 1 ;;
    *) sleep 1 ;;
  esac
done

aws athena get-query-results \
  --query-execution-id "$QUERY_ID" \
  --max-items 1000 \
  --region "$REGION" \
  --output json \
  | jq -r '.ResultSet.Rows[] | [.Data[] | .VarCharValue // "NULL"] | @tsv' \
  | column -t -s $'\t'

echo "$execution" | jq -r '.QueryExecution.Statistics
  | "\nScanned \(.DataScannedInBytes) bytes in \(.TotalExecutionTimeInMillis) ms"'
