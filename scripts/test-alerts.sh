#!/usr/bin/env bash
# Proves that alarms reach your inbox: puts one test message into the demand-counter
# dead-letter queue, waits until the dead-letter queue alarm fires (SQS publishes its metrics
# every few minutes, so this takes 5 to 15 minutes), then removes the test message again.
# The alarm returns to OK some minutes later, without an email.
#
# Only the test message is removed; real failed batches stay in the queue.
#
# Usage:
#   ./scripts/test-alerts.sh np
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws jq

load_environment "${1:-}"
QUEUE_NAME="${PROJECT_NAME}-${ENVIRONMENT}-demand-counter-dlq"
ALARM_NAME="${PROJECT_NAME}-${ENVIRONMENT}-demand-counter-dlq"
TEST_MARKER="test-alerts.sh"
MAX_WAIT_SECONDS=1200

QUEUE_URL=$(aws sqs get-queue-url --queue-name "$QUEUE_NAME" --region "$REGION" \
  --query QueueUrl --output text)

alarm_state() {
  aws cloudwatch describe-alarms --alarm-names "$ALARM_NAME" --region "$REGION" \
    --query "MetricAlarms[0].StateValue" --output text
}

remove_test_messages() {
  local removed=0 response handles
  for _ in 1 2 3 4 5; do
    response=$(aws sqs receive-message \
      --queue-url "$QUEUE_URL" \
      --max-number-of-messages 10 \
      --visibility-timeout 30 \
      --wait-time-seconds 2 \
      --region "$REGION" \
      --output json)
    handles=$(echo "$response" | jq -r --arg marker "$TEST_MARKER" \
      '.Messages // [] | .[] | select((.Body | fromjson? | .source) == $marker) | .ReceiptHandle')
    while IFS= read -r handle; do
      [[ -z "$handle" ]] && continue
      aws sqs delete-message --queue-url "$QUEUE_URL" --receipt-handle "$handle" --region "$REGION"
      removed=$((removed + 1))
    done <<< "$handles"
  done
  echo "$removed"
}

info "Alarm ${ALARM_NAME} is now: $(alarm_state)"

info "Sending a test message to ${QUEUE_NAME}"
aws sqs send-message \
  --queue-url "$QUEUE_URL" \
  --message-body "{\"source\":\"${TEST_MARKER}\",\"note\":\"Alarm test, safe to delete\"}" \
  --region "$REGION" \
  --query MessageId --output text > /dev/null

info "Waiting for the alarm (up to $((MAX_WAIT_SECONDS / 60)) minutes)"
waited=0
state=$(alarm_state)
while [[ "$state" != "ALARM" && $waited -lt $MAX_WAIT_SECONDS ]]; do
  sleep 30
  waited=$((waited + 30))
  state=$(alarm_state)
  echo "  after $((waited / 60))m$((waited % 60))s: ${state}"
done

info "Removing the test message"
echo "  removed: $(remove_test_messages)"

if [[ "$state" == "ALARM" ]]; then
  success "Alarm fired. Check your inbox for \"ALARM: ${ALARM_NAME}\"."
  success "It returns to OK within about 10 minutes (no email for that)."
else
  error "The alarm did not fire within $((MAX_WAIT_SECONDS / 60)) minutes."
  error "Check that the stack was deployed with step 21a and that the queue metric shows the message:"
  error "  aws cloudwatch describe-alarms --alarm-names ${ALARM_NAME} --region ${REGION}"
  exit 1
fi
