#!/usr/bin/env bash
# Regenerates the API contract docs/api/openapi.yaml from the code and shows what changed.
#
# OpenApiContractTest compares the committed contract with the one springdoc builds from the
# controllers; with -DupdateContract=true it writes the file first. Run this after an API change,
# read the diff and commit the contract together with the code.
#
# Usage: ./scripts/update-openapi-contract.sh
# Requires: Java 21, git
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools java git

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CONTRACT="docs/api/openapi.yaml"
cd "$ROOT_DIR"

info "Generating ${CONTRACT} from the API code"
./mvnw -q -pl api test -Dtest=OpenApiContractTest -DupdateContract=true

if ! git ls-files --error-unmatch "$CONTRACT" >/dev/null 2>&1; then
  warn "New contract file, not in git yet: git add ${CONTRACT}"
elif git diff --quiet -- "$CONTRACT"; then
  success "Contract unchanged."
else
  warn "Contract changed:"
  git --no-pager diff --stat -- "$CONTRACT"
  echo
  echo "Read it with: git diff ${CONTRACT}"
  echo "A removed or renamed field, a new required field or a narrower range breaks existing"
  echo "clients: raise the major contract version in OpenApiConfig."
fi
