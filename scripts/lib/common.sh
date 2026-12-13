#!/usr/bin/env bash
# Shared helpers for deploy.sh, destroy.sh and the other scripts: environment map,
# colours, Terraform-style confirmation, tool checks and small CloudFormation queries.
# Sourced, never executed directly.

# shellcheck disable=SC2034  # constants used by the scripts that source this file
PROJECT_NAME="realtime-dynamic-pricing"
REGION="${AWS_REGION:-eu-west-2}"
# AWS CLI v2 pipes long output through a pager (less), which stops the script until you press q.
export AWS_PAGER=""
# shellcheck disable=SC2034
BOOTSTRAP_STACK="${PROJECT_NAME}-bootstrap"
ENVIRONMENTS_FILE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)/infra/environments.json"

# Colours only when writing to a terminal, so logs and CI output stay clean.
if [[ -t 1 ]]; then
  RED=$'\033[1;31m'
  GREEN=$'\033[1;32m'
  YELLOW=$'\033[1;33m'
  BLUE=$'\033[1;34m'
  BOLD=$'\033[1m'
  RESET=$'\033[0m'
else
  RED="" GREEN="" YELLOW="" BLUE="" BOLD="" RESET=""
fi

info()    { echo "${BLUE}==>${RESET} ${BOLD}$*${RESET}"; }
success() { echo "${GREEN}$*${RESET}"; }
warn()    { echo "${YELLOW}$*${RESET}"; }
error()   { echo "${RED}$*${RESET}" >&2; }

danger_banner() {
  local line="!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!"
  echo
  echo "${RED}${line}${RESET}"
  for message in "$@"; do
    echo "${RED}!!  ${message}${RESET}"
  done
  echo "${RED}${line}${RESET}"
  echo
}

# Stops early with a clear message when a required command line tool is missing.
require_tools() {
  local missing=()
  for tool in "$@"; do
    command -v "$tool" > /dev/null 2>&1 || missing+=("$tool")
  done
  if (( ${#missing[@]} > 0 )); then
    error "Missing required tools: ${missing[*]}"
    exit 1
  fi
}

# Environment names defined in infra/environments.json, one per line.
environment_names() {
  jq -r 'keys[]' "$ENVIRONMENTS_FILE"
}

# Validates the environment and sets ENVIRONMENT, MAIN_STACK and PROTECTED.
# Protected environments (production) require typing their name to approve
# and cannot be changed with --auto-approve.
load_environment() {
  local name="${1:-}"
  if [[ -z "$name" ]] || ! jq -e --arg env "$name" 'has($env)' "$ENVIRONMENTS_FILE" > /dev/null; then
    error "Unknown or missing environment: '${name}'."
    error "Available environments: $(environment_names | paste -sd ',' - | sed 's/,/, /g')"
    exit 1
  fi
  ENVIRONMENT="$name"
  MAIN_STACK="${PROJECT_NAME}-${ENVIRONMENT}"
  PROTECTED=$(jq -r --arg env "$ENVIRONMENT" '.[$env].protected // false' "$ENVIRONMENTS_FILE")
}

# CloudFormation parameters of the environment as Key=Value lines, plus Environment itself.
environment_parameters() {
  echo "Environment=${ENVIRONMENT}"
  jq -r --arg env "$ENVIRONMENT" '.[$env].parameters // {} | to_entries[] | "\(.key)=\(.value)"' "$ENVIRONMENTS_FILE"
}

production_banner() {
  danger_banner \
    "PRODUCTION: environment '${ENVIRONMENT}' is protected." \
    "Changes affect live resources and data." \
    "To approve, type the environment name '${ENVIRONMENT}' instead of 'yes'."
}

# Refuses --auto-approve for protected environments.
guard_auto_approve() {
  if [[ "${AUTO_APPROVE:-false}" == "true" && "${PROTECTED:-false}" == "true" ]]; then
    error "--auto-approve is not allowed for protected environment '${ENVIRONMENT}'."
    exit 1
  fi
}

# Asks for explicit approval like `terraform apply`. The expected answer is "yes",
# or the environment name for protected environments. AUTO_APPROVE=true skips the question.
confirm() {
  local question="$1" expected="${2:-yes}"
  if [[ "${AUTO_APPROVE:-false}" == "true" ]]; then
    warn "Auto-approved (--auto-approve)."
    return 0
  fi
  echo "${BOLD}${question}${RESET}"
  echo "  Only '${expected}' will be accepted to approve."
  echo
  local answer
  read -r -p "  Enter a value: " answer
  echo
  [[ "$answer" == "$expected" ]]
}

stack_status() {
  aws cloudformation describe-stacks \
    --stack-name "$1" \
    --region "$REGION" \
    --query "Stacks[0].StackStatus" \
    --output text 2>/dev/null || echo "DOES_NOT_EXIST"
}

stack_output() {
  aws cloudformation describe-stacks \
    --stack-name "$1" \
    --region "$REGION" \
    --query "Stacks[0].Outputs[?OutputKey=='$2'].OutputValue" \
    --output text 2>/dev/null || true
}

print_failed_events() {
  error "Recent failures for stack $1:"
  aws cloudformation describe-stack-events \
    --stack-name "$1" \
    --region "$REGION" \
    --query "StackEvents[?contains(ResourceStatus, 'FAILED')].[LogicalResourceId, ResourceStatus, ResourceStatusReason]" \
    --output table >&2 || true
}
# --- API authentication (Cognito, OAuth2 client credentials) ---------------------------------
# App clients by caller name, as created by infra/stack.yaml.
client_id_output() {
  case "$1" in
    traffic-generator) echo TrafficGeneratorClientId ;;
    demo-ui) echo DemoUiClientId ;;
    *) error "Unknown app client: $1 (traffic-generator or demo-ui)"; return 1 ;;
  esac
}

# Reads the id, secret and token URL of an app client into CLIENT_ID, CLIENT_SECRET and
# TOKEN_URL. The secret comes from Cognito on demand and stays in this shell's memory:
# no stack output, no file, no command-line argument.
load_client_credentials() {
  local output
  output=$(client_id_output "$1") || return 1
  TOKEN_URL=$(stack_output "$MAIN_STACK" TokenUrl)
  CLIENT_ID=$(stack_output "$MAIN_STACK" "$output")
  local user_pool_id
  user_pool_id=$(stack_output "$MAIN_STACK" UserPoolId)
  if [[ -z "$CLIENT_ID" || "$CLIENT_ID" == "None" || -z "$TOKEN_URL" || "$TOKEN_URL" == "None" ]]; then
    error "No Cognito outputs in stack ${MAIN_STACK}. Is the environment deployed with step 19?"
    return 1
  fi
  CLIENT_SECRET=$(aws cognito-idp describe-user-pool-client \
    --user-pool-id "$user_pool_id" \
    --client-id "$CLIENT_ID" \
    --region "$REGION" \
    --query UserPoolClient.ClientSecret \
    --output text)
}

# Prints an access token for CLIENT_ID and CLIENT_SECRET (load_client_credentials first).
# The credentials reach curl through stdin, so they never show up in the process list.
# Every call costs one Cognito token request: fetch once and reuse it for its hour.
fetch_access_token() {
  local response
  response=$(printf 'user = "%s:%s"\n' "$CLIENT_ID" "$CLIENT_SECRET" | curl -s --config - \
    -w '\n%{http_code}' -X POST "$TOKEN_URL" \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    --data 'grant_type=client_credentials')
  local status
  status=$(echo "$response" | tail -n 1)
  if [[ "$status" != "200" ]]; then
    error "The token endpoint answered ${status}: $(echo "$response" | sed '$d')"
    return 1
  fi
  echo "$response" | sed '$d' | jq -r '.access_token'
}

# Prints the claims of a JWT (its middle part) as JSON. Reads the token, never checks it:
# for showing what a token says, not for trusting it.
jwt_claims() {
  local payload
  payload=$(echo "$1" | cut -d. -f2 | tr '_-' '/+')
  while (( ${#payload} % 4 )); do payload="${payload}="; done
  jq -rn --arg payload "$payload" '$payload | @base64d | fromjson'
}
