# Shop integration

How a shop connects to the pricing system: it sends what shoppers do and reads the prices back.
Everything here is part of the contract and versioned (see [Versioning](#versioning)).

```
  shop backend (token of its app client)          pricing system
  ─────────────────────────                       ──────────────
  product page shown     ── POST /events view ──>
  added to cart          ── POST /events cart ──>  demand per product and minute
  order placed           ── POST /events order ─>          │
                                                           v  every minute
  show and charge price  <── GET /products ──────  pricing job: new price within guardrails
  (optional) react       <── price_changed ──────  one event per change, with the reason
```

## Contents

- [Contract files](#contract-files)
- [Authentication](#authentication)
- [Send shopper events](#send-shopper-events)
- [Read prices](#read-prices)
- [React to price changes](#react-to-price-changes)
- [Products](#products)
- [Versioning](#versioning)
- [Environments](#environments)
- [Checklist for a new shop](#checklist-for-a-new-shop)

## Contract files

| File | What it describes | Checked by |
|---|---|---|
| [api/openapi.yaml](api/openapi.yaml) | The HTTP API: endpoints, fields, ranges, errors | `OpenApiContractTest` |
| [api/events/shopper-event.v1.schema.json](api/events/shopper-event.v1.schema.json) | A shopper event as stored in the stream | `ShopperEventRecordSchemaTest` |
| [api/events/price-changed.v1.schema.json](api/events/price-changed.v1.schema.json) | A price change as stored in the stream | `PriceChangedEventSchemaTest` |

Each test fails when the code and the file differ, so a contract change is always a visible diff
in the file. A running np API serves the same OpenAPI document at `/v3/api-docs.yaml` and Swagger UI
at `/swagger-ui.html`; pr does not.

## Authentication

Every call needs an OAuth2 access token from the environment's Amazon Cognito user pool, sent as
`Authorization: Bearer <token>`. The shop gets its own app client (client id and secret) with
the scopes it needs:

| Scope | Opens |
|---|---|
| `dynamic-pricing-api/products.read` | `GET /products`, `/products/{id}`, `/products/trending`, `/products/{id}/demand`, `/products/{id}/price-history` |
| `dynamic-pricing-api/events.write` | `POST /events` |
| `dynamic-pricing-api/products.write` | Reserved for the product import (step 14d) |

Get a token with the client credentials grant from the token URL (stack output `TokenUrl`):

```bash
curl -s -X POST "$TOKEN_URL" -u "$CLIENT_ID:$CLIENT_SECRET" \
  -H 'Content-Type: application/x-www-form-urlencoded' -d 'grant_type=client_credentials'
# {"access_token":"eyJ...","expires_in":3600,"token_type":"Bearer"}
```

- **Fetch once, reuse for the hour.** Every token costs money; one per request would also be
  slow. Fetch a new one shortly before `expires_in` runs out, or once after a `401`.
- **Only from a backend.** The client secret and the token must never reach a browser. A
  storefront page asks the shop's backend, which calls this API.
- `401` with `WWW-Authenticate: Bearer`: no token, an expired or foreign one. `403`: the token
  lacks the scope. Both use problem details. Health (`/actuator/health`) needs no token.

## Send shopper events

`POST /events` with a JSON array of 1 to 500 events.

```json
[
  {
    "eventId": "7f1c1a52-8f3e-4c55-9a7e-2f0c5b1d6e11",
    "type": "view",
    "productId": "p-005",
    "sessionId": "s-4b9e",
    "occurredAt": "2026-12-12T18:53:05Z"
  }
]
```

**When to send which type.** The types have different weights in the demand score, so sending
them at the right moment matters more than sending many.

| Type | Send when | Weight |
|---|---|---|
| `view` | The product page is shown (not a product tile in a list) | 1 |
| `cart` | The product is added to the cart | 3 |
| `order` | An order with the product is placed, once per product in the order | 10 |

**Fields.**
- `eventId`: a random UUID created once per event. When a request fails and you send the event
  again, keep the same id: duplicates are counted once.
- `sessionId`: an anonymous browsing session id, at most 64 characters. Never a customer id,
  email address or anything else that identifies a person. Keep it for the whole visit: a
  `view` or `cart` counts once per session, product and 15 minutes, so repeats from one visit
  do not count as more demand. Orders always count.
- `occurredAt`: when it happened, by your clock, ISO 8601 (for example `2026-12-12T18:53:05Z`).
- `productId`: your product id. Ids are not checked on the way in: events for unknown products
  are ignored later, so a typo does not fail the request but does not count either.

**Responses and retries.**

| Status | Meaning | What to do |
|---|---|---|
| `202` | Every event is in the stream. Prices react within a minute. | Nothing |
| `400` | The batch is invalid (problem detail in the body). Nothing was stored. | Fix the request, do not retry as is |
| `429` | Too many requests: your client went over its limit, or your address over the firewall's. Nothing was stored. | Wait the seconds in `Retry-After`, then send the same batch again |
| `503` | Some events were still rejected after the API's own retries. | Send the whole batch again with the same event ids, with backoff (for example 1 s, 2 s, 4 s) |

**Limits.** Each client may send 100 requests at once and 600 a minute on average; each address
3,000 in any 5 minutes. Batching (below) keeps a shop far under both. Every endpoint can answer
`429`, reads too: wait `Retry-After` seconds and repeat the call.

Network errors and timeouts are handled like `503`: retrying is always safe because of the event
ids. Batch events from a backend (one request per second, or per 100 events) rather than one
request per click.

## Read prices

`GET /products` returns all products, `GET /products/{productId}` one product.

- **`currentPrice` is the price to show and to charge.** It always stays between 90 % and 130 %
  of `basePrice`.
- A price changes **at most once a minute** per product (in `standard` mode at most every
  10 minutes, by at most 5 % per change). Caching prices for up to 60 seconds is safe.
- **At checkout, read the price again** and show the shopper if it changed since the product page.
  Whether the shop then honours the older price is a business decision outside this system.
- Every shopper gets the same price at the same moment: nothing depends on who is asking.
- `priceUpdatedAt` and `scoreUpdatedAt` are `null` until the first change.

Other read endpoints, useful for a storefront: `GET /products/trending?limit=10` (products in
demand right now), `GET /products/{id}/price-history?hours=24` and
`GET /products/{id}/demand?minutes=60` (chart data).

Errors use problem details (RFC 9457, `application/problem+json`): `404` for an unknown product,
`400` for a parameter out of range.

## React to price changes

Every price change is a `price_changed` event in the events stream (Kinesis, partition key
`productId`, so the changes of one product arrive in order), described by
[price-changed.v1.schema.json](api/events/price-changed.v1.schema.json).

- Keep the event with the highest `productVersion` per product: that is the latest price.
- Drop duplicates by `eventId`: a change published twice has the same id.
- `reason` explains the change in one sentence for people; do not parse it.
- Each record is one JSON object followed by a newline, the same as the shopper events.

Today the stream lives in the same AWS account as the pricing system, so this is for internal
consumers (the data lake, alarms). A shop in another account polls `GET /products` instead;
pushing changes to it (an EventBridge bus or a webhook) is listed under later upgrades in the
[plan](plan.md#later-upgrades-optional).

## Products

The shop owns its catalogue: product id, name, category, base price and stock. The pricing
system only changes `currentPrice` and never the base price.

- In `np` the 30 demo products come from `infra/seed/products.json`.
- In `pr` the shop's own products are imported instead of the seed (step 14d).

## Versioning

| Contract | Version | Where |
|---|---|---|
| HTTP API | `2.1` (2.0: bearer token required; 2.1: `429` documented) | `info.version` in `openapi.yaml`, set in `OpenApiConfig` |
| Stream events | `1` | `schemaVersion` in every event, `v1` in the schema file name |

Within one major version only **additive** changes are allowed: a new optional field, a new
endpoint, a new event type, a wider range. Clients must therefore **ignore fields they do not
know**.

A **breaking** change needs a new major version: a removed or renamed field, a field whose meaning
changes, a new required request field, a narrower range or a removed endpoint. The old version
then stays available until every client has moved.

The minor version of the HTTP API goes up with additive changes (`1.0` to `1.1`), so a client can
tell which fields it may expect.

## Environments

| | `np` | `pr` |
|---|---|---|
| Products | Demo seed, 30 products | The shop's import |
| Traffic | Traffic generator, demo UI, `send-events.sh` | The real shop |
| Pricing mode | `demo`: 1 minute cooldown, 10 % steps | `standard`: 10 minutes, 5 % (a CloudFormation rule refuses `demo`) |
| Address | `https://api.np.<zone>` (stack output `ApiUrl`) | `https://api.pr.<zone>` |
| Access | Cognito access token; the load balancer also answers only the deployer's IP | Cognito access token of the shop's app client; the load balancer admits the shop's address range |
| Browser access (CORS) | Configured for `http://localhost:5173`, unused: the demo UI goes through its dev server | Placeholder; browsers do not call the API directly |

## Checklist for a new shop

1. Get an app client (client id and secret) and keep the secret in the backend only. Call the
   API only over `https://`; plain HTTP is not served.
2. Map your product ids to the catalogue and import the products (base price, stock).
3. Send `view`, `cart` and `order` at the moments in the table above, with a new UUID per event
   and an anonymous session id.
4. Retry `503` and network errors with the same event ids, `429` after its `Retry-After`; log
   and fix `400`.
5. Show `currentPrice`, cache it for at most 60 seconds, read it again at checkout.
6. Generate a client from `docs/api/openapi.yaml` if you like (for example with
   `openapi-generator`), and ignore unknown fields when parsing.
7. Watch the price react: send a burst of orders for one product in `np` and read it again a
   minute later (`./scripts/send-events.sh np p-005 20 order`). Views alone do not raise a
   price: from twice the normal demand, a rise needs orders behind it.
