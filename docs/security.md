# Security

How the project protects its API and data, and what is still open. The design is described
openly on purpose: a system should stay safe when everything about it is known except its keys
(Kerckhoffs's principle). This document therefore holds no secrets, no account, pool or client
ids, no domains, URLs, IP addresses or ARNs. Those live only in AWS and are read at runtime.

The decision behind the authentication is
[ADR 0012](adr/0012-api-authentication-with-cognito-client-credentials.md).

## Authentication with Amazon Cognito

The API has no human users. Its callers are machines: the traffic generator, the demo UI and
later a shop backend and an admin import. They authenticate with the OAuth2 **client
credentials** grant against an Amazon Cognito user pool and send the resulting JWT access token
as `Authorization: Bearer <token>`.

### What Cognito holds

| Part | Purpose |
| --- | --- |
| User pool | One per environment, created by the environment stack. Lite tier, no users, no sign-up. It issues and signs the tokens. |
| Domain | Hosts the token endpoint (`/oauth2/token`) of the pool. |
| Resource server `dynamic-pricing-api` | Defines the scopes `products.read`, `events.write` and `products.write`. In a token they appear as `dynamic-pricing-api/<scope>`. |
| App clients | One per caller (`traffic-generator`, `demo-ui`; later `shop`, `admin`). Each has its own id and secret and only the scopes it needs. |

One client per caller means a leaked secret is rotated without touching the other callers, a
caller gets only the permissions it needs, and every token names its caller in the
`client_id` claim.

| Scope | Allows |
| --- | --- |
| `products.read` | `GET /products/**`: catalogue, prices, trending, demand, price history |
| `events.write` | `POST /events`: send shopper events, which move prices |
| `products.write` | Change the catalogue (reserved for the product import, not used yet) |

### How a call is authenticated

```mermaid
sequenceDiagram
    participant C as Caller (script, generator, UI proxy)
    participant AWS as AWS API (describe app client)
    participant Cog as Cognito token endpoint
    participant API as API (Spring resource server)
    participant JWKS as Cognito JWKS (public keys)

    C->>AWS: read client secret (IAM credentials of the operator)
    C->>Cog: POST /oauth2/token, grant_type=client_credentials, Basic client_id:secret
    Cog-->>C: access token (JWT, valid 60 minutes)
    Note over C: cache the token until 5 minutes before it expires
    C->>API: GET /products, Authorization: Bearer token
    API->>JWKS: fetch public keys (first time only, then cached)
    API->>API: check signature, issuer, expiry, token_use, scope
    API-->>C: 200, or 401 / 403
```

1. The caller reads its client secret from Cognito when it starts (see
   [Secrets](#secrets)).
2. It asks the token endpoint for a token, with the client id and secret as HTTP Basic
   credentials. Cognito answers with a signed access token, valid for 60 minutes, whose
   `scope` claim lists the scopes of that client.
3. It caches the token and reuses it for every request until five minutes before it expires,
   then fetches a new one. Concurrent requests share one pending fetch. Cognito charges per
   token issued, so this keeps the cost at one token per caller per hour.
4. It sends the token with each API call.

### How the API checks a token

The API is a Spring Security OAuth2 resource server. For each request with a bearer token it
checks:

- **Signature**, against the public keys of the pool (its JWKS endpoint). The keys are fetched
  once and cached, so a request does not cost a call to Cognito.
- **Issuer**: the token must come from the pool of this environment. The issuer is not built
  into the jar, because the pool id changes whenever a non-production environment is
  recreated. The stack writes it to SSM Parameter Store and the API reads it on the first
  request that carries a token. The issuer and its public keys are public by design; the API
  role may read only that one parameter.
- **Expiry**: an expired token is rejected.
- **`token_use = access`**: Cognito signs ID tokens with the same keys. Only access tokens may
  open the API.
- **Scope** of the endpoint, see the table above.

Access rules:

| Request | Needs |
| --- | --- |
| `GET /products`, `GET /products/**` | `products.read` |
| `POST /events` | `events.write` |
| `GET /actuator/health`, `/actuator/info` | nothing (public) |
| OpenAPI document and Swagger UI | nothing, and switched off in `pr` |
| anything else | denied, so a new endpoint stays closed until it is listed |

The API is stateless: no session and no cookie, so there is no CSRF surface.

### 401 and 403

- **401 Unauthorized**: no token, a malformed or forged token, a wrong signature, a wrong
  issuer, an expired token or an ID token.
- **403 Forbidden**: a valid access token without the scope the endpoint needs.

Both carry the standard `WWW-Authenticate` header (RFC 6750) and a fixed RFC 9457 problem body
that never says more about a rejected token than the header does. No stack traces are
returned.

## Secrets

Client secrets never leave AWS through the stack and never land in the repository:

- The stack outputs only ids and URLs, never a secret.
- Scripts read a secret on demand with `aws cognito-idp describe-user-pool-client`, using the
  operator's own IAM credentials, and keep it in the memory of that one shell.
- They hand it to the one process that needs it through stdin or that process's environment,
  never as a command-line argument, so it does not show up in the process list. `curl` gets
  credentials and tokens through `--config -` on stdin.
- Scripts never print a secret or a token. `check-auth.sh` prints only claims and status codes.
- The two exceptions are `scripts/http-client-env.sh` and `scripts/postman-env.sh`, which write
  the secret of the traffic-generator client to a file for the IntelliJ HTTP Client
  (`api/http/http-client.private.env.json`) or for import into Postman
  (`api/postman/<environment>.private.postman_environment.json`, the secret marked as a secret
  variable). Both files are git-ignored (the scripts refuse to write them otherwise) and
  readable by their owner only (`chmod 600`). The Postman file is meant to be deleted after the
  import, and the environment kept in a private workspace. The Postman collection stores the
  access token only as a local current value, never as a synced initial value.
- `.env*` and key files are git-ignored. The full git history has been checked for secrets.

## The demo UI: no secret or token in the browser

A browser cannot keep a secret: anything in the JavaScript bundle, in local storage or in a
response can be read by whoever opens the page. So the browser never talks to Cognito or to
the API directly.

```mermaid
flowchart LR
    B[Browser] -- "/api/... same origin, no token" --> P[Vite dev server proxy, Node, localhost only]
    P -- "client credentials" --> Cog[Cognito token endpoint]
    P -- "Bearer token" --> API[API]
```

- `scripts/run-ui.sh` reads the API URL, token URL, client id and secret of the `demo-ui`
  client and starts the Vite dev server with them as environment variables of that one
  process. Nothing is written to disk.
- The variables have no `VITE_` prefix, so Vite never puts them into the bundle.
- The page calls `/api/...` on the dev server itself (same origin). A middleware in Node
  (`ui/dev-server/apiProxy.ts`) adds the cached access token and forwards the call to the API.
- The proxy forwards only the calls the page makes (`GET /products...`, `POST /events`), so it
  is not an open door to anything else the token could reach. Everything else gets 404.
- It refuses requests whose `Origin` is not the dev server itself, so another web page open in
  the same browser cannot send events through it. Request bodies are capped at 1 MB.
- It listens on localhost only.
- On a 401 it drops the cached token, fetches a new one and retries once.

A real shop works the same way: shoppers' browsers talk to the shop's backend, and only that
backend holds a client secret and calls the API. See [integration.md](integration.md).

## Checking it: `check-auth.sh`

`./scripts/check-auth.sh <environment>` tests the whole chain against a deployed environment
without printing any secret or token:

1. For each app client it fetches a token and checks its claims: `client_id`, issuer,
   `token_use = access`, the expected scopes and a lifetime of 60 minutes.
2. It calls the API and expects:
   - `GET /actuator/health` without a token: 200
   - `GET /products` without a token: 401
   - `GET /products` with a forged unsigned token (`alg: none`): 401
   - `GET /products` with a real token: 200
   - `POST /events` without a token: 401
   - `POST /events` with a real token and an empty batch: 400. The token is accepted, then
     validation rejects the empty batch, so no event is ever published.

It costs one token per app client. The unit tests of the API cover the same rules (scopes,
issuer, `token_use`, 401/403 bodies) without AWS.

## Security regression tests

`AccessTokenAttacksIT` runs on every `./mvnw verify`, so a change that weakens the token check
fails the build before it reaches AWS. It starts the whole API, signs real RS256 tokens with a
key pair made for the test run and serves the public key as JWKS, exactly as Cognito does. A
valid token is the control case; each other test changes one thing and expects the request to
be stopped before any controller runs:

| Attempt | Expected |
|---|---|
| No token | 401 |
| Expired token | 401 |
| Token from another issuer (another user pool) | 401 |
| ID token (`token_use = id`) or no `token_use` | 401 |
| Signed by another key that reuses the real key id | 401 |
| Signed by an unknown key | 401 |
| Unsigned, `alg: none` | 401 |
| HS256 with the public key as the HMAC secret (algorithm confusion) | 401 |
| Valid token with a scope added to the payload after signing | 401 |
| Token in the query string (`?access_token=`) | 401 |
| `products.read` on `POST /events`, `events.write` on `GET /products`, no scope | 403 |
| Every scope on an endpoint outside the allowlist (`DELETE /products/{id}`, `/actuator/env`) | 403 |

Every 401 carries the fixed problem body and never echoes the token. `ProductionSettingsIT`
starts the API with the `pr` settings and checks that the OpenAPI document and Swagger UI are
off and that the demo UI origin is refused by CORS. See ADR 0013.

## Live security probe

The tests above guard the code. The live probe guards the running environment: a deploy with
the wrong settings, a changed security group or a missing issuer would pass the build and still
open the API. Every 6 hours the `api-probe` Lambda tries to get into the API the way an outsider
would, and any attempt that gets through raises the `security-probe-breach` alarm and an email.

It runs inside the VPC and calls the API on its private address, so the API port stays closed to
the internet. It holds **no credentials**: no client id, no secret, no token. Its forged tokens
are signed with an RSA key made fresh for each run, so it can only try what an attacker without
credentials can try:

| Attempt | Blocked when |
|---|---|
| No token on `GET /products` and on `POST /events` | 401 |
| Garbage instead of a token | 401 |
| Token with `alg: none` and no signature | 401 |
| Token with the real issuer and every scope, signed by the probe's own key | 401 |
| Same, signed with HS256 and a guessable secret | 401 |
| Expired token | 401 |
| Token from a foreign issuer | 401 |
| Forged token on `POST /events` | 401 |
| Token in the query string | 401 |
| Basic authentication | 401 |
| `PUT` and `DELETE` on a product, `/actuator/env`, `/actuator/heapdump` | 401, 403, 404 or 405 |
| CORS preflight from a foreign site | 401 or 403 and no `Access-Control-Allow-Origin` |
| `pr` only: the OpenAPI document | 401, 403, 404 or 405 |

An answer from behind access control (2xx, 3xx, or a 4xx that only a controller gives) counts as
a breach. A server error or no answer is logged as a warning but not counted: the API health
alarm covers an API that is down. Attacks that need real credentials, such as a valid token with
the wrong scope or an ID token, stay in the build tests above. Run it by hand:
`./scripts/probe-api.sh <env> security`. Design and costs: ADR 0014.

## Fake demand

Prices follow demand, so demand is an attack surface: views and add-to-carts are free to send,
and a script could push a price to the ceiling. Authentication alone does not help, because a
real client can be scripted. Two layers stop it (ADR 0015):

- **Once per session.** A view or add-to-cart counts at most once per session, product and
  15 minutes. The demand-counter enforces it in the same DynamoDB transaction as the event id
  dedup, so it holds under retries and parallel batches. Repeats are counted as
  `repeatSessionSignals`, not as demand.
- **Anomaly guard.** A bot can invent a new session id for every event. So from twice the normal
  demand, the pricing engine raises a price only when at least 5 % of the demand score comes
  from orders. Orders cost the attacker real money; views and carts cost nothing. A held rise
  keeps the price, logs a warning with the product and its counts, and lets decreases through.

The guardrails of the pricing engine (at most 130 % of base, 5 % per change, one change per
10 minutes) still limit any rise that gets past both layers.

Two alarms email when it happens. They answer different questions, so read them together:

- **`demand-spike`: is something unusual going on?** One product gets more than 200 counted
  events a minute (views, carts and orders together, after the once-per-session rule) in 2 of
  5 minutes. The busiest product normally gets a few dozen. It does not judge: a real hit with
  buyers fires it too, which is worth knowing for cost and stock.
- **`demand-anomalies-held`: does it look like a bot?** The guard held a rise in 3 runs within
  5 minutes, because the demand had no orders behind it.

| Emails | Meaning |
|---|---|
| only `demand-spike` | a real surge with purchases; the price may rise |
| `demand-spike` and `demand-anomalies-held` | heavy traffic without purchases, most likely a bot; the price is held |
| only `demand-anomalies-held` | a smaller bot (under 200 a minute) that keeps going |

The email names the alarm, not the product: a product dimension would cost one custom metric per
product. The product is `busiestProductId` in the `Pricing metrics` lines and `productId` in the
`Price rise held` lines of the pricing logs. The runbook is in `docs/deployment.md`.

## Other controls

- **TLS**: clients call `https://api.<environment>.<zone>`. TLS ends at an Application Load
  Balancer with a public ACM certificate: AWS creates and holds the private key, nobody can
  export or read it, and it renews itself. Only TLS 1.3 and 1.2 with AES-GCM ciphers, plus
  post-quantum key exchange for TLS 1.3 (`ELBSecurityPolicy-TLS13-1-2-Res-PQ-2025-09`). Port 80
  is closed, so a misconfigured `http://` client fails before sending a token. The traffic
  generator and the demo UI proxy refuse a plain `http://` API URL unless it is localhost.
  The hop from the load balancer to the instance is HTTP inside the VPC. See ADR 0016.
- **Web firewall and rate limits**: AWS WAF on the load balancer limits every address to
  3,000 requests in any 5 minutes and applies three AWS managed rule groups (IP reputation,
  known bad inputs, common web exploits). Behind it, the API gives each client (`client_id` of
  its verified token) a token bucket of 100 requests at once and 600 a minute. Both answer
  `429` with `Retry-After`. See ADR 0017 and the full explanation in
  [waf/waf_en.md](waf/waf_en.md) ([PL](waf/waf_pl.md)).
- **Network**: the load balancer accepts 443 only from one allowed address range set at
  deploy time. The instance has no inbound rule for the internet: port 8080 is open only to
  the load balancer and the probe, by security group. No SSH port: shell access goes through
  SSM Session Manager.
- **Monitoring**: CloudWatch alarms email on Lambda errors, failed batches, stream lag, an API
  that is down, a breach found by the live probe, held price rises and demand spikes.
- **Tracing**: the API ignores trace headers sent by callers (`traceparent`, B3, `baggage`,
  `X-Amzn-Trace-Id`), so nobody outside can force every request into X-Ray or choose trace ids.
  Spans carry the route template, status and AWS call names, never tokens, query strings or
  request bodies (a test checks this). The CloudWatch agent that forwards them listens on
  localhost only. Stream records of traced requests carry a `traceparent`: a trace id, not a
  secret, and only the API can write to the stream. See ADR 0014.
- **Instance metadata**: IMDSv2 is required, which blocks the classic SSRF path to instance
  credentials.
- **IAM**: every component has its own role with least privilege. No long-lived access keys
  exist anywhere in the system.
- **Encryption at rest**: Kinesis with KMS, SQS with managed SSE, S3 with bucket encryption,
  DynamoDB with AWS-managed encryption.
- **S3**: public access is blocked on every bucket.
- **CORS**: configured with an explicit list of origins. No current caller needs it, since
  the UI goes through the proxy.
- **Exposed endpoints**: actuator exposes only health and info. The OpenAPI document and
  Swagger UI are off in `pr`.
- **Errors**: RFC 9457 problem details, no stack traces.
- **Dependencies**: `npm audit` of the UI is clean.
- **Cost guard**: an AWS Budget alert on the account limits the damage of abuse or mistakes.

## Known limits

Accepted for v1.0, with the way to close each if the use case needs it:

- **Revocation**: deleting or rotating an app client stops new tokens, but tokens already
  issued stay valid until they expire (at most an hour). Shorter token lifetimes (down to 5
  minutes) narrow the window.
- **Distributed floods under the per-address limit**: the security group admits only the
  shop's address range, which keeps this out; an API open to the whole internet would add AWS
  Shield Advanced. See [waf/waf_en.md](waf/waf_en.md#what-it-does-not-protect-against).
- **One API instance**: a single point of failure and the first scaling limit; an Auto Scaling
  group across two zones removes both. See [scaling/scaling_en.md](scaling/scaling_en.md).

## Reporting a problem

If you find a security issue, please open a GitHub issue without exploit details, or contact
the repository owner through GitHub, and allow time for a fix before disclosure.
