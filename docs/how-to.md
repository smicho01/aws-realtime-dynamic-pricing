# How to

Task-oriented recipes: what to run, in which order, for the jobs that come up again and again.
Each recipe links to the place that explains the details. Commands run from the repository root.
`np` is the working environment; replace it with `pr` where a recipe says so.

## Contents

- [Set up from scratch](#set-up-from-scratch)
- [Start and end a working session](#start-and-end-a-working-session)
- [Check that everything works](#check-that-everything-works)
- [Show the demo](#show-the-demo)
- [Call the API from Postman](#call-the-api-from-postman)
- [Connect a shop](#connect-a-shop)
- [Change who can reach the API](#change-who-can-reach-the-api)
- [Find out why a price changed](#find-out-why-a-price-changed)
- [React to an alarm email](#react-to-an-alarm-email)
- [Deploy production once](#deploy-production-once)
- [Remove everything](#remove-everything)

## Set up from scratch

Once per AWS account and machine.

1. Install the tools: AWS CLI v2 with credentials (`aws sts get-caller-identity` works), `jq`,
   Java 21, Python 3, Node.js (demo UI only). Optional for `check.sh`: `shellcheck`,
   `cfn-lint`, Docker (integration tests).
2. Put the settings in `~/.zshrc` (or `~/.bashrc`) and open a new terminal:

   ```bash
   export BUDGET_ALERT_EMAIL=you@example.com          # cost alerts and alarm emails
   export DNS_ZONE_NAME=pricing.example.com           # a subdomain of a domain you own
   ```

3. Create the shared stack: `./scripts/deploy.sh np`, approve the bootstrap stack with `yes`,
   and answer `no` at the environment stack: its certificate can only be validated once the
   zone is delegated. Confirm the email from AWS for the alarms.
4. Delegate the zone: `./scripts/check-dns.sh` prints four name servers. Add them as four `NS`
   records at your registrar, host = the subdomain part (`pricing`). Never change the domain's
   own name servers. Run `./scripts/check-dns.sh` until it says `OK`.
   Details: [deployment.md, Domain and DNS zone](deployment.md#domain-and-dns-zone).
5. Deploy the environment: `./scripts/deploy.sh np`, approve with `yes`, then
   `./scripts/check-tls.sh np` and `./scripts/check-auth.sh np`.

## Start and end a working session

```bash
./scripts/deploy.sh np        # start: about 5 minutes for a new environment
...                           # work
./scripts/destroy.sh np       # end: removes everything that costs per hour
```

The bootstrap stack (artifacts bucket, budget, alerts topic, DNS zone) stays and costs about
0.50 USD a month. Details: [deployment.md, Working session routine](deployment.md#working-session-routine).

## Check that everything works

| What | Command | Expect |
|---|---|---|
| Build, unit and integration tests, lint | `./scripts/check.sh` | `All checks passed.` |
| HTTPS, certificate, TLS versions, no plain HTTP, admitted range, web firewall | `./scripts/check-tls.sh np` | `All checks passed.` |
| Web firewall rules and per-client limit (`waf` as 2nd argument also tests the per-address limit and blocks you for 5-10 min) | `./scripts/check-rate-limits.sh np` | `All checks passed.` |
| Tokens and API authentication end to end | `./scripts/check-auth.sh np` | every line `OK` |
| Health from inside the VPC | `./scripts/probe-api.sh np` | a healthy API |
| Access control as an outsider sees it | `./scripts/probe-api.sh np security` | every attempt `BLOCKED` |
| The alarm email path | `./scripts/test-alerts.sh np` | an email within a few minutes |

## Show the demo

Without AWS: the [animated walk-through](demo-animation/pricing-demo-animation.html) explains the
flow in four scenarios. With a deployed environment:

```bash
./scripts/generate-traffic.sh np --hot-product p-007 --duration 20   # shoppers, p-007 popular
./scripts/run-ui.sh np                                               # second terminal: http://localhost:5173
```

Watch p-007 rise within a few minutes (`np` prices in demo mode). Then show the fake-demand
defence:

```bash
./scripts/generate-traffic.sh np --bot-product p-019 --bot-rotate-sessions --duration 10
```

The price of p-019 does not follow the bot, the logs say `Price rise held`, and the
`demand-spike` and `demand-anomalies-held` alarms email. Background:
[security.md, Fake demand](security.md#fake-demand).

## Call the API from Postman

The collection has one folder that gets a token from Cognito and folders that call the API with
it, so the token is fetched once an hour and reused.

1. Deploy the environment and make sure your address is admitted (`./scripts/check-tls.sh np`).
2. `./scripts/postman-env.sh np` writes `api/postman/np.private.postman_environment.json` with
   the base URL, token URL, scopes, client id and client secret.
3. In Postman, in a **private** workspace: **Import** both
   `api/postman/dynamic-pricing.postman_collection.json` and the environment file, then pick
   the environment `dynamic-pricing np` (top right).
4. Delete the environment file: `rm api/postman/np.private.postman_environment.json`. Postman
   keeps its own copy, with the secret as a secret variable.
5. Run **1. Auth (Cognito) / Get access token**. It saves the token as `accessToken` (current
   value only, never synced).
6. Run anything in **2. Products**, **3. Events** or **4. Health**. After an hour the requests
   stop with "No valid access token": run step 5 again.

After `destroy.sh` and a new deploy the pool and its clients are new: repeat steps 2 to 4.

## Connect a shop

From a shop's request to its first call. Steps 2 and 4 change `pr`, so they need the `pr`
approval prompt.

1. **Agree on the contract.** Send the shop [integration.md](integration.md) and
   [api/openapi.yaml](api/openapi.yaml). It needs to send `view`, `cart` and `order` events and
   read prices; browsers never call the API.
2. **Give it its own app client.** Each caller gets its own Cognito app client with only the
   scopes it needs (`products.read`, `events.write`), so its secret can be rotated or revoked
   without touching anyone else. The environment stack defines one app client per caller
   (`TrafficGeneratorClient` and `DemoUiClient` in `infra/stack.yaml`); a shop's client is one
   more resource of the same shape, named after the shop.
3. **Hand over the credentials safely.** The client id and token URL are stack outputs. The
   secret is read on demand with your IAM credentials and goes to the shop through a secret
   sharing channel (a password manager share), never email or chat, and never a file in a
   repository. See [security.md, Secrets](security.md#secrets).
4. **Open the network.** Ask for the outbound address range of the shop's backend and deploy
   with it: `API_ALLOWED_CIDR=203.0.113.0/24 ./scripts/deploy.sh pr`. Use the same value on
   every later deploy of `pr`. Details and the rules for `0.0.0.0/0`:
   [deployment.md, Opening the API to a shop](deployment.md#opening-the-api-to-a-shop).
5. **Let the shop test.** It follows the checklist in
   [integration.md](integration.md#checklist-for-a-new-shop): token, one event batch, one price
   read, retries on `503` and `429`. Agree on its peak request rate first: the limits are 600
   requests a minute per client and 3,000 per address in 5 minutes
   ([deployment.md](deployment.md#web-firewall-and-rate-limits)).
6. **Watch the first hour.** The dashboard (`realtime-dynamic-pricing-pr`) shows events and
   price runs; the alarms email if anything breaks.

## Change who can reach the API

- **Your own address changed** (other network, router restart, API calls time out):
  `./scripts/deploy.sh np`. It detects the new address.
- **Admit a shop's range**: `API_ALLOWED_CIDR=<range> ./scripts/deploy.sh pr`.
- **See who is admitted**: `./scripts/check-tls.sh <environment>`, last section.
- **Take a shop's access away**: deploy without `API_ALLOWED_CIDR`, and delete or rotate its app
  client so it gets no new tokens (tokens already issued expire within an hour).
- **An address gets `429` from the firewall**: it sent more than 3,000 requests in 5 minutes.
  The block lifts by itself once its rate drops. To see who is blocked and why:
  [commands.md, Web firewall](commands.md#web-firewall). To raise the limit, change
  `WafRequestsPerIpPer5Minutes` in `infra/stack.yaml` and deploy.
- **A client gets `429` from the API**: it went over 600 requests a minute (100 at once). The
  log says `Rate limit exceeded clientId=...`; the limits are `app.rate-limit` in
  `api/src/main/resources/application.yml`.

## Find out why a price changed

```bash
./scripts/athena-saved-query.sh np                      # list the saved queries
./scripts/athena-saved-query.sh np why-price-changed p-005 "2026-12-13 14:32" "2026-12-13 14:32" "2026-12-13 14:32"
```

Every price change is stored with its inputs and reason. Events reach the data lake within
about a minute. More queries: [commands.md, Data lake](commands.md#data-lake).

## React to an alarm email

The subject names the alarm. Find it in the runbook,
[deployment.md, What to do when an alarm fires](deployment.md#what-to-do-when-an-alarm-fires),
which says what it means, how to confirm it and what to do.

## Deploy production once

`pr` uses the real pricing rules (10-minute cooldown, 5 % steps), protected tables and user
pool, no Swagger UI and no demo seed. It is deployed only to show the protected flow and
destroyed afterwards. While it runs it costs about the same per hour as `np`, plus its own 9
alarms (beyond the 10 free ones, a few cents for an afternoon).

```bash
./scripts/deploy.sh pr                      # type "pr" to approve
./scripts/seed-products.sh pr               # catalogue, type "pr" (never automatic in pr)
./scripts/check-tls.sh pr                   # HTTPS, certificate, web firewall
./scripts/check-auth.sh pr                  # tokens and API authentication
./scripts/check-rate-limits.sh pr           # firewall rules and per-client limit
./scripts/probe-api.sh pr security          # the 17 attacks of the security probe, all blocked
./scripts/generate-traffic.sh pr --duration 15
PROTECT_DATA=false ./scripts/deploy.sh pr   # type "pr": deletion protection off
./scripts/destroy.sh pr                     # type "pr"
```

`destroy.sh pr` refuses to start while protection is on, so the extra deploy is required.
Details: [deployment.md, Environments](deployment.md#environments) and
[Seed the product catalogue](deployment.md#seed-the-product-catalogue).

## Remove everything

1. `./scripts/destroy.sh np` (and `pr` if it exists).
2. `./scripts/destroy.sh --bootstrap`: artifacts bucket, budget, alerts topic and DNS zone
   (with any certificate validation records left in it).
3. Remove the four `NS` records at your registrar. A new bootstrap stack gets a new zone with
   **new** name servers, so after a redeploy the records must be replaced, not kept.
