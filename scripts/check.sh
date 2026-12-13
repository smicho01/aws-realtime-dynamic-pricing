#!/usr/bin/env bash
# Runs every check worth running before a push:
#   1. Java build and all tests of all modules (./mvnw verify), including the API contract test
#      and the integration tests (*IT) against LocalStack, which need a running Docker
#   2. Syntax of the shell scripts (bash -n)
#   3. Lint of the shell scripts (shellcheck)
#   4. Lint of the CloudFormation templates (cfn-lint)
#   5. Traffic generator tests (python3)
#
# A missing optional tool (Docker, shellcheck, cfn-lint, python3) skips its check with a warning instead of
# failing. Every check runs even after one fails; the summary lists the failures and the script
# exits with 1 if there are any.
#
# Usage: ./scripts/check.sh
# Requires: Java 21; optional: shellcheck (brew install shellcheck), cfn-lint (pip install cfn-lint)
set -uo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR" || exit 1

failed_checks=""
skipped_checks=""

run_check() {
  local name="$1"
  shift
  info "$name"
  if "$@"; then
    success "OK: $name"
  else
    error "FAILED: $name"
    failed_checks="${failed_checks}  - ${name}"$'\n'
  fi
  echo
}

skip_check() {
  warn "Skipped: $1 ($2 not installed)"
  skipped_checks="${skipped_checks}  - $1"$'\n'
  echo
}

lint_shell_scripts() {
  (cd scripts && shellcheck -x ./*.sh lib/common.sh)
}

if docker info >/dev/null 2>&1; then
  run_check "Java build and tests" ./mvnw -q verify
else
  run_check "Java build and unit tests" ./mvnw -q verify -DskipITs
  warn "Skipped: integration tests (Docker is not running)"
  skipped_checks="${skipped_checks}  - Integration tests"$'\n'
  echo
fi
run_check "Shell script syntax" bash -n scripts/*.sh scripts/lib/common.sh

if command -v shellcheck >/dev/null 2>&1; then
  run_check "Shell script lint" lint_shell_scripts
else
  skip_check "Shell script lint" shellcheck
fi

if command -v cfn-lint >/dev/null 2>&1; then
  run_check "CloudFormation lint" cfn-lint infra/bootstrap.yaml infra/stack.yaml
else
  skip_check "CloudFormation lint" cfn-lint
fi

if command -v python3 >/dev/null 2>&1; then
  run_check "Traffic generator tests" python3 -m unittest discover -s traffic
else
  skip_check "Traffic generator tests" python3
fi

if [[ -n "$skipped_checks" ]]; then
  warn "Skipped checks:"
  printf '%s' "$skipped_checks"
fi
if [[ -n "$failed_checks" ]]; then
  error "Failed checks:"
  printf '%s' "$failed_checks"
  exit 1
fi
success "All checks passed."
