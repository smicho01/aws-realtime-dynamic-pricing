# 0011. Saved queries in the stack, with execution parameters and a catalogue snapshot

Status: Accepted, 2026-12-13

## Context

The data lake should answer the same business questions again and again: the funnel per
product, the price history of a product, why a price changed at a given minute, the trending
products per hour, and the revenue at the dynamic price versus the base price. Athena charges
per data scanned, so each answer must read only the hours it needs. The events carry no product
names and no base prices, and an order does not carry the price it was placed at.

## Decision

- The five queries are `AWS::Athena::NamedQuery` resources in `infra/stack.yaml`, in the
  workgroup of the environment. They are versioned with the code, show up under "Saved queries"
  in the console, and are deleted with the stack.
- Every query takes execution parameters (`?`) for the hours of arrival to scan (`dt`), and the
  product or time where the question needs one. Bound values are literals, so partition
  projection reads only those hours. Parameters are positional: a value needed twice is asked
  for twice (`why-price-changed` takes the time three times).
- `scripts/athena-saved-query.sh` runs a saved query by name, quotes the values and checks their
  number; `scripts/athena-query.sh` accepts parameters too.
- Names and base prices come from a second Glue table, `products`: a snapshot of the products
  table that `scripts/export-catalog.sh` writes to `catalog/products/` on every deploy. No
  Athena DynamoDB connector, which would add a Lambda function and a spill bucket.
- The price of an order is derived from the `price_changed` events: the new price of the last
  change before the order, else the previous price of the first change after it, else the base
  price.

## Consequences

- Changing a query is a deploy, reviewed like any other change. Ad hoc questions still go
  through `athena-query.sh` or the console.
- The catalogue snapshot can lag behind the products table until the next deploy or a manual
  `export-catalog.sh`. Base prices rarely change, so this is acceptable.
- Revenue is an estimate: one unit per order, and a product whose only change happened before
  the scanned hours is priced at its base price. Adding the price to the order event (an optional
  field within schema version 1) would make it exact.
- Duplicates (same `eventId`) are counted once in every query, as the demand counter does.
