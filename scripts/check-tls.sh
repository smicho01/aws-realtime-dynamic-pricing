#!/usr/bin/env bash
# Checks how the API of one environment is exposed, without a token and without sending events:
#   1. the health endpoint answers over HTTPS,
#   2. the certificate is the ACM one for the API hostname,
#   3. TLS 1.1 is refused, TLS 1.2 works, a default client gets TLS 1.3,
#   4. nothing answers on plain HTTP: neither port 80 of the hostname nor port 8080 of the
#      instance,
#   5. which address range the load balancer admits,
#   6. that the web firewall is attached to the load balancer, with its rate limit.
# Run it from an address the load balancer admits (by default the one that deployed).
#
# Usage: ./scripts/check-tls.sh <environment>
# Requires: aws CLI v2, curl, openssl
set -uo pipefail

# shellcheck source=lib/common.sh
source "$(dirname "$0")/lib/common.sh"

require_tools aws curl openssl

load_environment "${1:-}"

API_URL=$(stack_output "$MAIN_STACK" ApiUrl)
if [[ "$API_URL" != https://* ]]; then
  error "ApiUrl of ${MAIN_STACK} is '${API_URL}'. Is the environment deployed with HTTPS (step 23b)?"
  exit 1
fi
HOST=${API_URL#https://}
INSTANCE_ID=$(stack_output "$MAIN_STACK" ApiInstanceId)
INSTANCE_IP=$(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" --region "$REGION" \
  --query "Reservations[0].Instances[0].PublicIpAddress" --output text)
stack_resource() {
  aws cloudformation describe-stack-resource --stack-name "$MAIN_STACK" --logical-resource-id "$1" \
    --region "$REGION" --query StackResourceDetail.PhysicalResourceId --output text
}
LOAD_BALANCER_GROUP=$(stack_resource LoadBalancerSecurityGroup)
LOAD_BALANCER_ARN=$(stack_resource ApiLoadBalancer)

failures=0
pass() { success "  OK    $*"; }
fail() { error "  FAIL  $*"; failures=$((failures + 1)); }

info "API: ${API_URL}"

info "1. Health over HTTPS"
code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "${API_URL}/actuator/health")
if [[ "$code" == "200" ]]; then
  pass "GET /actuator/health: 200"
else
  fail "GET /actuator/health: ${code} (000 = no connection: is your address admitted? see 5.)"
fi

info "2. Certificate"
certificate=$(echo | openssl s_client -connect "${HOST}:443" -servername "$HOST" 2>/dev/null \
  | openssl x509 -noout -subject -issuer -enddate 2>/dev/null)
echo "$certificate" | sed 's/^/        /'
if echo "$certificate" | grep -q "CN *= *${HOST}" && echo "$certificate" | grep -q "Amazon"; then
  pass "issued by Amazon (ACM) for ${HOST}"
else
  fail "not the ACM certificate for ${HOST}"
fi

info "3. TLS versions"
# openssl, not curl: the curl of macOS (SecureTransport) cannot force a TLS version.
handshake() {
  echo | openssl s_client -connect "${HOST}:443" -servername "$HOST" "$1" 2>/dev/null \
    | grep -q "BEGIN CERTIFICATE"
}
if handshake -tls1_1; then fail "TLS 1.1 accepted"; else pass "TLS 1.1 refused"; fi
if handshake -tls1_2; then pass "TLS 1.2 works"; else fail "TLS 1.2 refused"; fi
negotiated=$(curl -sv -o /dev/null --max-time 10 "${API_URL}/actuator/health" 2>&1 \
  | sed -n 's/.*SSL connection using \(TLSv[0-9.]*\).*/\1/p')
if [[ "$negotiated" == "TLSv1.3" ]]; then
  pass "a default client gets TLS 1.3"
else
  fail "a default client gets ${negotiated:-no TLS}"
fi

info "4. No plain HTTP"
if curl -s -o /dev/null --max-time 5 "http://${HOST}/actuator/health"; then
  fail "http://${HOST} (port 80) answered"
else
  pass "http://${HOST} (port 80) does not answer"
fi
if curl -s -o /dev/null --max-time 5 "http://${INSTANCE_IP}:8080/actuator/health"; then
  fail "the instance answered directly on ${INSTANCE_IP}:8080"
else
  pass "the instance (${INSTANCE_IP}:8080) is not reachable from the internet"
fi

info "5. Who may connect (load balancer, port 443)"
aws ec2 describe-security-groups --group-ids "$LOAD_BALANCER_GROUP" --region "$REGION" \
  --query "SecurityGroups[0].IpPermissions[].IpRanges[].[CidrIp, Description]" --output text \
  | sed 's/^/        /'

info "6. Web firewall"
web_acl=$(aws wafv2 get-web-acl-for-resource --resource-arn "$LOAD_BALANCER_ARN" --region "$REGION" \
  --query "WebACL.[Name, Rules[?Name=='rate-limit-per-ip'].Statement.RateBasedStatement.Limit | [0]]" \
  --output text 2>/dev/null)
if [[ -n "$web_acl" && "$web_acl" != "None" ]]; then
  read -r acl_name rate_limit <<<"$web_acl"
  pass "web ACL ${acl_name} attached, at most ${rate_limit} requests per address in 5 minutes"
else
  fail "no web ACL attached to the load balancer"
fi

echo
if [[ "$failures" -eq 0 ]]; then
  success "All checks passed."
else
  error "${failures} check(s) failed."
  exit 1
fi
