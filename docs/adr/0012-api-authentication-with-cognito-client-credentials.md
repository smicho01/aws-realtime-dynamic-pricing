# 0012. API authentication with Cognito, OAuth2 client credentials

Status: Accepted, 2026-12-13

## Context

The API was open: anyone who could reach port 8080 could read prices and, worse, send shopper
events that move prices. Its callers are machines, not people: the traffic generator, the demo
UI, later a shop backend and an admin import. The project is public and must stay cheap, and no
secret or token may ever reach a browser, the UI bundle, logs or the repository.

Options: a static API key (simple, but one shared secret with no expiry and no scopes), Cognito
user sign-in (built for people, needs a login page) or OAuth2 client credentials (one identity
per calling system, short-lived signed tokens, scopes).

## Decision

- Amazon Cognito, OAuth2 client credentials grant. One user pool per environment, in the
  environment stack, Lite tier, without users and without sign-up. A resource server
  `dynamic-pricing-api` defines the scopes `products.read`, `events.write` and `products.write`.
- One app client per caller (`traffic-generator`, `demo-ui`; later `shop`, `admin`), each with
  only the scopes it needs, so one leaked secret is rotated without touching the others and
  every token names its caller (`client_id`).
- The API is a Spring Security resource server. `GET /products/**` needs `products.read`,
  `POST /events` needs `events.write`, anything not listed is denied. Health, info and the
  OpenAPI document stay public; the document is off in `pr`. Tokens are checked for signature
  (the pool's JWKS, cached), issuer, expiry and `token_use = access`, which rejects Cognito ID
  tokens signed with the same keys.
- The pool id changes whenever np is recreated, so the issuer cannot live in the jar (ADR 0009).
  The stack writes it to SSM (`/realtime-dynamic-pricing/<env>/auth/issuer-uri`) and the API
  reads it on the first request that carries a token.
- Client secrets never leave AWS through the stack: no output, no file in the repository.
  Scripts read a secret on demand (`describe-user-pool-client`) and pass it only to the one
  process that needs it, through stdin or the process environment, never as an argument.
- Every caller caches its token until five minutes before it expires (validity 60 minutes).
- The demo UI talks to a proxy in the Vite dev server, which adds the token in Node. The
  browser holds neither secret nor token; the proxy forwards only the calls the page makes,
  listens on localhost only and refuses requests from other origins.

## Consequences

- Cost: Cognito charges per token issued for client credentials (about $0.00225 in eu-west-2,
  no free tier), nothing per app client or pool. With caching an hour of traffic costs one token
  per caller: cents per month.
- Callers need two extra lines: fetch a token, send `Authorization: Bearer`. A shop backend
  does the same; browsers of a real shop must go through the shop's backend, never call the API
  with a token of their own. CORS stays configured but no current caller needs it.
- Contract version 2.0: every operation now requires a bearer token.
- The API still speaks plain HTTP, so a token could be read on the way to EC2. Tokens expire
  within an hour, but TLS in front of the API remains a must before `pr`. (Resolved by
  [ADR 0016](0016-https-with-acm-and-a-load-balancer.md): HTTPS only, since step 23b.)
- Revoking a client means deleting or rotating it in Cognito; issued tokens stay valid until
  they expire (at most an hour).
