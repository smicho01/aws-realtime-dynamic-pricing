#!/usr/bin/env bash
# Shows the batches the demand-counter Lambda gave up on, with the records they contained.
#
# For a Kinesis source, the dead-letter queue receives only the position of a failed batch
# (shard, first sequence number, batch size) and why it failed, not the records. This script
# prints that information and reads the records back from the stream, which works while they
# are still retained (24 hours).
#
# Messages stay in the queue unless --delete is given. Received messages are hidden from
# other readers for 30 seconds, so run the script again after that to see them again.
#
# Usage:
#   ./scripts/inspect-dlq.sh np
#   ./scripts/inspect-dlq.sh np --delete   # remove every message after printing it
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

DELETE=false
ENVIRONMENT_ARG=""
for arg in "$@"; do
  case "$arg" in
    --delete) DELETE=true ;;
    -*) error "Unknown option: $arg"; exit 1 ;;
    *) ENVIRONMENT_ARG="$arg" ;;
  esac
done

load_environment "$ENVIRONMENT_ARG"
QUEUE_NAME="${PROJECT_NAME}-${ENVIRONMENT}-demand-counter-dlq"
STREAM_NAME="${PROJECT_NAME}-${ENVIRONMENT}-events"

QUEUE_URL=$(aws sqs get-queue-url --queue-name "$QUEUE_NAME" --region "$REGION" \
  --query QueueUrl --output text)

print_batch_records() {
  local shard_id="$1" start_sequence="$2" batch_size="$3" iterator
  if ! iterator=$(aws kinesis get-shard-iterator \
      --stream-name "$STREAM_NAME" \
      --shard-id "$shard_id" \
      --shard-iterator-type AT_SEQUENCE_NUMBER \
      --starting-sequence-number "$start_sequence" \
      --region "$REGION" \
      --query ShardIterator --output text 2>/dev/null); then
    warn "  Records are no longer in the stream (retention passed)."
    return
  fi
  aws kinesis get-records --shard-iterator "$iterator" --limit "$batch_size" --region "$REGION" --output json \
    | jq -r '.Records[].Data' \
    | while read -r data; do
        printf '    %s\n' "$(echo "$data" | base64 -d)"
      done
}

total=0
while true; do
  response=$(aws sqs receive-message \
    --queue-url "$QUEUE_URL" \
    --max-number-of-messages 10 \
    --visibility-timeout 30 \
    --wait-time-seconds 1 \
    --region "$REGION" \
    --output json)

  count=$(echo "$response" | jq '.Messages // [] | length')
  if (( count == 0 )); then
    break
  fi

  for (( i = 0; i < count; i++ )); do
    body=$(echo "$response" | jq -r ".Messages[$i].Body")
    receipt_handle=$(echo "$response" | jq -r ".Messages[$i].ReceiptHandle")
    total=$((total + 1))
    echo
    echo "${BOLD}Failed batch ${total}${RESET}"
    echo "$body" | jq -r '
      "  failed at:   \(.timestamp)",
      "  condition:   \(.requestContext.condition)",
      "  invocations: \(.requestContext.approximateInvokeCount)",
      "  error:       \(.responseContext.functionError // "none (records reported as failed)")",
      "  shard:       \(.KinesisBatchInfo.shardId)",
      "  records:     \(.KinesisBatchInfo.batchSize), from \(.KinesisBatchInfo.startSequenceNumber)"'
    echo "  data:"
    print_batch_records \
      "$(echo "$body" | jq -r '.KinesisBatchInfo.shardId')" \
      "$(echo "$body" | jq -r '.KinesisBatchInfo.startSequenceNumber')" \
      "$(echo "$body" | jq -r '.KinesisBatchInfo.batchSize')"

    if [[ "$DELETE" == "true" ]]; then
      aws sqs delete-message --queue-url "$QUEUE_URL" --receipt-handle "$receipt_handle" --region "$REGION"
      echo "  ${GREEN}deleted from the queue${RESET}"
    fi
  done
done

echo
if (( total == 0 )); then
  success "Dead-letter queue ${QUEUE_NAME} is empty."
else
  info "${total} failed batch(es) in ${QUEUE_NAME}."
fi