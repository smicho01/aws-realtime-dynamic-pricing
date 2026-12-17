#!/usr/bin/env bash
# Checks the web firewall and the rate limits of one environment from your machine:
#   1. AWS managed rules: three harmless attack-shaped requests (script tag in the query, Log4j
#      lookup in a header, no User-Agent) must get 403 from the firewall, before any token check;
#   2. per-client limit: 300 fast authenticated reads as the demo-ui client, some must get 429
#      with Retry-After, and the client must get in again after waiting;
#   3. only with the argument "waf": 3,200 health calls from your address, then waits until the
#      firewall answers 429. This blocks YOUR address (UI, generator, curl) for 5 to 10 minutes.
# The token goes to curl through a private temp file, never as an argument or on screen.
#
# Usage: ./scripts/check-rate-limits.sh <environment> [waf]
# Requires: aws CLI v2, curl 7.66+, jq
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws curl jq
load_environment "${1:-}"
WAF_TEST="${2:-}"
API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
if [[ -z "$API_URL" || "$API_URL" == "None" ]]; then
  error "Stack ${MAIN_STACK} has no ApiUrl output. Deploy the environment first: ./scripts/deploy.sh ${ENVIRONMENT}"
  exit 1
fi
info "API: ${API_URL}"

failures=0
pass() { success "  OK    $*"; }
fail() { error "  FAIL  $*"; failures=$(( failures + 1 )); }
expect_status() {
  if [[ "$2" == "$3" ]]; then pass "$1: $2"; else fail "$1: expected $3, got $2"; fi
}

info "1. AWS managed rules (403 comes from the firewall, the API would answer 401)"
expect_status "script tag in the query string" \
  "$(curl -s -o /dev/null -w '%{http_code}' "${API_URL}/products?q=%3Cscript%3Ealert(1)%3C/script%3E")" 403
expect_status "Log4j lookup in a header" \
  "$(curl -s -o /dev/null -w '%{http_code}' -H 'X-Api-Version: ${jndi:ldap://example.invalid/a}' "${API_URL}/products")" 403
expect_status "no User-Agent header" \
  "$(curl -s -o /dev/null -w '%{http_code}' -H 'User-Agent:' "${API_URL}/products")" 403
expect_status "ordinary request without a token (reaches the API)" \
  "$(curl -s -o /dev/null -w '%{http_code}' "${API_URL}/products")" 401

info "2. Per-client limit (bursts of 100, 600 a minute) as the demo-ui client"
load_client_credentials demo-ui
TOKEN=$(fetch_access_token)
unset CLIENT_SECRET
WORK_DIR=$(mktemp -d)
chmod 700 "$WORK_DIR"
trap 'rm -rf "$WORK_DIR"' EXIT
CURL_CONFIG="$WORK_DIR/curl.cfg"
( umask 077; printf 'header = "Authorization: Bearer %s"\n' "$TOKEN" > "$CURL_CONFIG" )
unset TOKEN

BURST_CONFIG="$WORK_DIR/burst.cfg"
cp "$CURL_CONFIG" "$BURST_CONFIG"
for _ in $(seq 1 300); do
  printf 'url = "%s/products/p-001"\noutput = "/dev/null"\n' "$API_URL" >> "$BURST_CONFIG"
done
curl -s --parallel --parallel-max 20 --config "$BURST_CONFIG" -w '%{http_code}\n' \
  > "$WORK_DIR/codes.txt" || true
sort "$WORK_DIR/codes.txt" | uniq -c | awk '{printf "        %s x status %s\n", $1, $2}'
ok_count=$(grep -c '^200$' "$WORK_DIR/codes.txt" || true)
limited_count=$(grep -c '^429$' "$WORK_DIR/codes.txt" || true)
if (( ok_count >= 100 )); then pass "${ok_count} calls got in"; else fail "only ${ok_count} calls got in"; fi
if (( limited_count > 0 )); then pass "${limited_count} calls got 429"; else fail "no call got 429"; fi

headers=$(curl -s -o "$WORK_DIR/body.json" -D - --config "$CURL_CONFIG" "${API_URL}/products/p-001")
retry_after=$(grep -i '^retry-after:' <<< "$headers" | awk '{print $2}' | tr -d '\r' || true)
if [[ -n "$retry_after" ]]; then
  echo "        a 429 says: Retry-After ${retry_after}, $(jq -c '{title, status}' "$WORK_DIR/body.json")"
fi
sleep $(( ${retry_after:-1} + 1 ))
expect_status "after waiting" \
  "$(curl -s -o /dev/null -w '%{http_code}' --config "$CURL_CONFIG" "${API_URL}/products/p-001")" 200

if [[ "$WAF_TEST" == "waf" ]]; then
  info "3. Firewall limit per address (3,000 in 5 minutes). Your address will be blocked."
  HEALTH_CONFIG="$WORK_DIR/health.cfg"
  : > "$HEALTH_CONFIG"
  for _ in $(seq 1 3200); do
    printf 'url = "%s/actuator/health"\noutput = "/dev/null"\n' "$API_URL" >> "$HEALTH_CONFIG"
  done
  curl -s --parallel --parallel-max 50 --config "$HEALTH_CONFIG" -w '%{http_code}\n' \
    | sort | uniq -c | awk '{printf "        %s x status %s\n", $1, $2}' || true
  blocked=""
  for attempt in $(seq 1 24); do
    headers=$(curl -s -o /dev/null -D - "${API_URL}/actuator/health" || true)
    if [[ "$(head -1 <<< "$headers" | awk '{print $2}')" == "429" ]]; then
      blocked="yes"
      pass "firewall answers 429 after ${attempt} check(s), $(grep -i '^retry-after:' <<< "$headers" | tr -d '\r')"
      break
    fi
    sleep 5
  done
  [[ -n "$blocked" ]] || fail "firewall did not block within 2 minutes"
  echo "        The block lifts by itself 5 to 10 minutes after the calls stop."
fi

echo
if (( failures > 0 )); then
  error "${failures} check(s) failed."
  exit 1
fi
success "All checks passed."
