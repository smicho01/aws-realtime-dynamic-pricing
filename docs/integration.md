# Shop integration

How a shop connects to the pricing system: it sends what shoppers do and reads the prices back.
Everything here is part of the contract and versioned (see [Versioning](#versioning)).

```
  shop (backend or browser)                       pricing system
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
in the file. A running API serves the same OpenAPI document at `/v3/api-docs.yaml` and Swagger UI
at `/swagger-ui.html`.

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
  email address or anything else that identifies a person.
- `occurredAt`: when it happened, by your clock, ISO 8601 (for example `2026-12-12T18:53:05Z`).
- `productId`: your product id. Ids are not checked on the way in: events for unknown products
  are ignored later, so a typo does not fail the request but does not count either.

**Responses and retries.**

| Status | Meaning | What to do |
|---|---|---|
| `202` | Every event is in the stream. Prices react within a minute. | Nothing |
| `400` | The batch is invalid (problem detail in the body). Nothing was stored. | Fix the request, do not retry as is |
| `503` | Some events were still rejected after the API's own retries. | Send the whole batch again with the same event ids, with backoff (for example 1 s, 2 s, 4 s) |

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
| HTTP API | `1.0` | `info.version` in `openapi.yaml`, set in `OpenApiConfig` |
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
| Writes (`POST /events`) | No key; the API only answers the deployer's IP | API key (step 14d) |
| Browser access (CORS) | The local demo UI (`http://localhost:5173`) | The shop's domain, set in `environments/pr.yml` |

## Checklist for a new shop

1. Map your product ids to the catalogue and import the products (base price, stock).
2. Send `view`, `cart` and `order` at the moments in the table above, with a new UUID per event
   and an anonymous session id.
3. Retry `503` and network errors with the same event ids; log and fix `400`.
4. Show `currentPrice`, cache it for at most 60 seconds, read it again at checkout.
5. Generate a client from `docs/api/openapi.yaml` if you like (for example with
   `openapi-generator`), and ignore unknown fields when parsing.
6. Watch the price react: send a burst of views for one product in `np` and read it again a
   minute later (`./scripts/send-events.sh np p-005 200`).
