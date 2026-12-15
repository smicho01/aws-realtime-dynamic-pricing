#!/usr/bin/env bash
# Shows the four name servers of the project's DNS zone and checks that the domain's registrar
# delegates the zone to them. Run it once after the first deploy that creates the zone, add the
# NS records it prints at your registrar, then run it again until it reports OK.
# Delegation usually works within minutes; the registrar's NS TTL can make it take up to a few
# hours. Reads only, changes nothing.
#
# Usage: ./scripts/check-dns.sh
# Requires: aws CLI v2, dig
set -euo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws dig

ZONE_NAME=$(stack_output "$BOOTSTRAP_STACK" DnsZoneName)
NAME_SERVERS=$(stack_output "$BOOTSTRAP_STACK" DnsZoneNameServers)
if [[ -z "$ZONE_NAME" || -z "$NAME_SERVERS" ]]; then
  error "No DNS zone in stack ${BOOTSTRAP_STACK}. Export DNS_ZONE_NAME and run ./scripts/deploy.sh np first."
  exit 1
fi

expected=$(echo "$NAME_SERVERS" | tr ',' '\n' | sed 's/\.$//' | tr '[:upper:]' '[:lower:]' | sort)

info "Zone: ${ZONE_NAME}"
echo "Add these NS records at your registrar (host: the part of ${ZONE_NAME} before your domain):"
echo "$expected" | sed 's/^/  NS  /'
echo

# Asks a public resolver, so the answer is what the rest of the internet sees.
actual=$(dig +short NS "$ZONE_NAME" @1.1.1.1 | sed 's/\.$//' | tr '[:upper:]' '[:lower:]' | sort)

if [[ "$actual" == "$expected" ]]; then
  success "OK   ${ZONE_NAME} is delegated to the Route 53 zone."
else
  warn "NOT YET   public DNS answers for ${ZONE_NAME}:"
  echo "${actual:-  (no NS records)}" | sed 's/^/  /'
  exit 1
fi
