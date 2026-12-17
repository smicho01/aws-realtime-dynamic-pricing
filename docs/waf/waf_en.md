# Web firewall (AWS WAF) and rate limits

[Polish version](waf_pl.md) · Decision: [ADR 0017](../adr/0017-rate-limits-at-the-edge-and-per-client.md) ·
Commands: [commands.md, Web firewall](../commands.md#web-firewall)

## Contents

- [What a WAF is](#what-a-waf-is)
- [Where it sits in this project](#where-it-sits-in-this-project)
- [What a request goes through](#what-a-request-goes-through)
- [The rules, one by one](#the-rules-one-by-one)
- [The second limit: per client in the API](#the-second-limit-per-client-in-the-api)
- [What it protects against](#what-it-protects-against)
- [What it does not protect against](#what-it-does-not-protect-against)
- [How to test it](#how-to-test-it)
- [How to see what it blocked](#how-to-see-what-it-blocked)
- [Changing the limits](#changing-the-limits)
- [Cost](#cost)

## What a WAF is

A web application firewall looks at every HTTP request **before** it reaches the application
and decides, by rules, whether to let it through. An ordinary network firewall (here: the
security groups) only sees addresses and ports: "may 203.0.113.7 talk to port 443?". A WAF sees
the request itself: the path, the query string, the headers, the body, and how many requests
the same address sent recently. So it can stop things a network firewall cannot, for example
a request whose header carries a Log4j attack string, or one address sending thousands of
requests a minute.

AWS WAF is the managed WAF of AWS. Its configuration is a **web ACL** (web access control
list): an ordered list of rules plus a default action. Each rule has a condition and an action
(allow, block, count). The first rule that matches and blocks ends the evaluation; if none
blocks, the default action applies (here: allow). The web ACL is attached to a resource, here
the Application Load Balancer, and AWS runs it inside the load balancer's request path: there
is no extra server, nothing to patch and no added hop.

## Where it sits in this project

```
shop / client ──HTTPS──> Application Load Balancer ──HTTP 8080──> API on EC2
                         │ security group: 443 only from API_ALLOWED_CIDR
                         │ TLS 1.2/1.3 (ACM certificate)
                         └ AWS WAF web ACL  realtime-dynamic-pricing-<env>-api
```

The web ACL is defined in `infra/stack.yaml` (`ApiWebAcl`, attached by `ApiWebAclAssociation`)
and created and removed with the environment stack, like everything else in it.

## What a request goes through

In this order; the first "no" ends it:

1. **Security group of the load balancer**: is the source address inside `API_ALLOWED_CIDR`?
   If not, the connection is not even accepted (the client sees a timeout).
2. **TLS**: TLS 1.2 or 1.3 with the ACM certificate. Older versions are refused.
3. **AWS WAF**, rule by rule (next section). A block ends here with `403` (attack rules) or
   `429` (rate limit). The API never sees the request.
4. **The API**: Spring Security checks the token (no token or a bad one: `401`; wrong scope:
   `403`), then the per-client limit (`429`), then validation (`400`), then the work.

Because WAF answers before the API, a `403` **without** a token is a sign that the firewall
blocked it; the API itself would have answered `401`.

## The rules, one by one

| Priority | Rule | What it checks | Action |
|---|---|---|---|
| 0 | `rate-limit-per-ip` | How many requests the same source address sent in the last 5 minutes | Above 3,000: `429`, header `Retry-After: 60`, JSON body |
| 1 | `aws-ip-reputation` (AWS managed `AWSManagedRulesAmazonIpReputationList`) | Source address on Amazon's own threat lists: botnets, scanners, addresses seen in attacks and DDoS | `403` |
| 2 | `aws-known-bad-inputs` (AWS managed `AWSManagedRulesKnownBadInputsRuleSet`) | Request patterns of known exploits: Log4j / JNDI lookups (`${jndi:...}`) in headers, URI or body, Java deserialization payloads, `Host: localhost`, `PROPFIND`, paths of known exploitable files | `403` |
| 3 | `aws-common` (AWS managed `AWSManagedRulesCommonRuleSet`) | The OWASP Top 10 basics: cross-site scripting (`<script>` in query, body, cookie), path traversal and local / remote file inclusion (`../`, `http://` in parameters), EC2 metadata SSRF (`169.254.169.254`), requests without a `User-Agent` or with a known bad-bot one, oversized query strings, cookies and URI paths, restricted file extensions (`.log`, `.ini`, `.bak` ...) | `403`, except the body size rule below |
| default | | Nothing above blocked | allow |

Notes:

- **Rate limit per address.** AWS WAF keeps a sliding 5-minute count per source address and
  re-evaluates it every few seconds, so a block starts within about half a minute of crossing
  the limit, and lifts by itself once the address's count in the window falls below 3,000
  again (usually 5 to 10 minutes after the flood stops). The address is the real TCP source
  seen by the load balancer, not an `X-Forwarded-For` header, so a client cannot dodge the
  limit by faking a header. 3,000 in 5 minutes is 10 a second on average: far above what one
  shop or the traffic generator sends, far below a flood.
- **Body size in count mode.** The common rule set blocks bodies over 8 KB. A full event batch
  (up to 500 events) is bigger than that, so this one rule (`SizeRestrictions_BODY`) only counts
  matches instead of blocking. The API caps the batch size itself.
- **Managed rule groups** are written and updated by AWS. When a new exploit appears (as Log4j
  did in December 2021), AWS adds a rule to the group and our web ACL uses it without a deploy.

## The second limit: per client in the API

WAF counts per **address**. Several shops behind one corporate proxy share one address, and
one client can spread its calls over many addresses, so the API has its own limit per
**client**, keyed by the `client_id` claim of the access token:

- each app client has a bucket of 100 requests (a burst), refilled at 600 a minute
  (`app.rate-limit` in `api/src/main/resources/application.yml`);
- an empty bucket answers `429` with `Retry-After` (seconds until the next request fits) and a
  problem JSON body; the API logs `Rate limit exceeded clientId=...` once a minute per client;
- requests without a valid token are refused with `401` before the limit, so they never use up
  a real client's bucket;
- the traffic generator honours `Retry-After`: it waits and sends the same batch again.

The counts live in the API's memory. With one instance that is exact; with several instances
behind the load balancer each would count on its own (move the buckets to Redis or DynamoDB
then).

## What it protects against

| Threat | Stopped by | What happens |
|---|---|---|
| One address flooding the API (script, broken client, small DoS) | WAF `rate-limit-per-ip` | `429` at the edge after 3,000 requests in 5 minutes; the API and its EC2 instance are not loaded |
| A client with a valid token calling far too often (bug, leaked credentials) | API per-client limit | `429` after the burst; other clients are not affected |
| Requests from known malicious addresses (botnets, scanners) | `aws-ip-reputation` | `403` before any request reaches the API |
| Log4Shell and similar known exploits | `aws-known-bad-inputs` | `403`; matters even though this API does not use Log4j 2, because a scanner probing for it is blocked early |
| XSS, path traversal, file inclusion, SSRF to the EC2 metadata service | `aws-common` | `403`; a second layer on top of the API's own validation and IMDSv2 |
| Dumb bots without a User-Agent, oversized query strings and headers | `aws-common` | `403` |
| Network-level floods (SYN floods, UDP reflection) | AWS Shield Standard, on by default and free on every load balancer | absorbed by AWS before the load balancer |

## What it does not protect against

Knowing the limits matters as much as the features:

- **A distributed attack under the limit.** 1,000 addresses each sending 2,000 requests in 5
  minutes pass the rate rule. In this project the security group admits only
  `API_ALLOWED_CIDR`, so this needs addresses inside the shop's range. Fully open APIs would
  add AWS Shield Advanced or a lower limit on expensive paths.
- **Stolen valid credentials.** WAF does not know who a token belongs to. Cognito, short token
  lifetimes (1 hour), scopes and the per-client limit handle that.
- **Fake demand made of normal-looking requests.** A bot that views a product 200 times with a
  valid token sends perfectly ordinary requests. That is step 22's job: session dedup, the
  orders-backed price guard and the demand alarms.
- **Bugs in our own code.** WAF matches patterns; it does not understand the business logic.
  The API's validation, the tests and the security probe still matter.
- **Everything behind the load balancer.** The probe Lambda calls the instance directly inside
  the VPC; the Lambdas read Kinesis and DynamoDB. None of that goes through WAF, and none of
  it is reachable from the internet.

## How to test it

All from the repository root, with the environment deployed.

1. **Is it attached?** `./scripts/check-tls.sh np`, check 6 prints the web ACL name and the
   limit:

   ```
   OK    web ACL realtime-dynamic-pricing-np-api attached, at most 3000 requests per address in 5 minutes
   ```

2. **Do the managed rules and the per-client limit work?** `./scripts/check-rate-limits.sh np`
   - three harmless attack-shaped requests must get `403` from the firewall: a `<script>` tag
     in the query, a Log4j `${jndi:...}` lookup in a header, and no `User-Agent`; an ordinary
     request without a token must get `401` (it reached the API);
   - 300 fast authenticated reads as the `demo-ui` client: at least 100 get `200`, the rest
     `429` with `Retry-After`, and after waiting the client gets `200` again.

   Example result on np (December 2026): 123 × `200`, 177 × `429`, `200` after waiting.

3. **Does the rate limit per address work?** `./scripts/check-rate-limits.sh np waf` also sends
   3,200 health calls and waits until the firewall answers `429`. **This blocks your own
   address for 5 to 10 minutes** (UI, traffic generator, curl), so run it last.

4. **By hand**, one request at a time:

   ```bash
   API_URL=$(aws cloudformation describe-stacks --stack-name realtime-dynamic-pricing-np \
     --query "Stacks[0].Outputs[?OutputKey=='ApiUrl'].OutputValue" --output text)
   curl -s -o /dev/null -w '%{http_code}\n' "$API_URL/products"                                   # 401: reached the API
   curl -s -o /dev/null -w '%{http_code}\n' "$API_URL/products?q=%3Cscript%3E"                     # 403: WAF, XSS
   curl -s -o /dev/null -w '%{http_code}\n' -H 'User-Agent:' "$API_URL/products"                  # 403: WAF, no User-Agent
   curl -s -o /dev/null -w '%{http_code}\n' -H 'X-Api-Version: ${jndi:ldap://example.invalid/a}' "$API_URL/products"  # 403: WAF, Log4j
   ```

   These requests are safe: they only carry the pattern, and WAF drops them before the API.

## How to see what it blocked

- **Dashboard** `realtime-dynamic-pricing-<env>`: widget "Web firewall: allowed and blocked
  requests" (all rules and the rate rule) and "API through the load balancer: requests and
  errors" (`4xx`, `5xx` as the load balancer counts them).
- **WAF console** (region eu-west-2, Web ACLs, `realtime-dynamic-pricing-<env>-api`, Sampled
  requests): up to 100 recent requests per rule with address, country, path, headers and the
  rule that matched. Kept for 3 hours.
- **CLI**: [commands.md, Web firewall](../commands.md#web-firewall) lists the rules, the
  addresses the rate rule is blocking right now, sampled requests and metric sums.
- **Per-client limit**: the API log, `Rate limit exceeded clientId=...`.

There is no alarm on blocks: the ten free alarms are in use, and a block means the firewall is
doing its job. Full request logging (WAF logs to S3 or CloudWatch Logs) is off to keep costs
down; sampled requests and metrics are enough at this size.

## Changing the limits

- Per address: stack parameter `WafRequestsPerIpPer5Minutes` in `infra/stack.yaml` (default
  3,000, minimum 100), then `./scripts/deploy.sh <env>`. Takes effect within a minute, no
  downtime.
- Per client: `app.rate-limit.requests-per-minute` and `burst` in `application.yml`, then
  deploy (the API restarts with the new values). `enabled: false` turns it off.
- Before raising either for a shop, agree on its peak request rate; the
  [integration guide](../integration.md) tells shops to retry on `429` after `Retry-After`.

## Cost

AWS WAF bills per web ACL, per rule and per request, by the hour while the stack exists:
about 5 USD a month for the web ACL plus 1 USD a month for each of the 4 rules (the three AWS
managed groups used here have no extra subscription fee), plus 0.60 USD per million requests.
That is about 0.012 USD an hour while an environment is up, and nothing once it is destroyed.
The per-client limit in the API costs nothing.
