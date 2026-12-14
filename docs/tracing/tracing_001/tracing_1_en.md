# X-Ray Trace Map, snapshot 1 (after step 21f)

![X-Ray Trace Map after step 21f](tracing-001-14-Dec-2026.jpg)

This describes the Trace Map as it looks after step 21f, when the API and both Lambda functions
are traced but the traces are not yet linked through Kinesis. A new snapshot with its own
description will be added at the end of the project, when more elements appear.

## The whole story in one sentence

A shopper views and buys products, the API records it (flow 1), the demand-counter counts how much
interest each product gets (flow 3), and every minute the pricing function changes prices based on
that (flow 2).

The map numbers the flows 1, 2, 3 from top to bottom, but **the data really moves in the order
1 → 3 → 2**: event in, demand counted, price changed.

## How to read the map

- The map is not drawn by hand. X-Ray builds it from the traces it receives. A node appears only
  after the first trace that contains it arrives.
- **A circle (node)** is something that did work or was called. **An arrow A → B** means "A called B".
- X-Ray lays the nodes out in **columns**, so a flow does not run along one horizontal row and the
  lines cross. Follow the arrows, not the rows, and look at the label under each node
  (`np-api`, `np-pricing`, `nd-counter`): the same label means the same flow.
- Clicking a node highlights only its incoming and outgoing arrows and shows requests per minute,
  average time and error rate. The ring colour: green is OK, yellow means 4xx errors (for example
  401), red means 5xx errors. Clicking an arrow shows how long the calls on that edge take.

Node types:

| Icon | Meaning |
| --- | --- |
| Person, "Client" | Whoever started the work, outside our code. Different for each flow. |
| λ "Lambda Context" | The AWS Lambda service accepting the invocation. |
| λ "Lambda Function" | The function's environment: JVM start or restore from the SnapStart snapshot. |
| Gear | Our own code. The name comes from the service name set in our tracing setup. |
| Kinesis, DynamoDB | AWS services called by our code (one span per AWS SDK call). |

## Flow 1: the API accepts events from the shop

`Client → np-api → Kinesis`

On the map: top Client → gear `np-api` (top, 2nd column) → long line down → **Kinesis**
(bottom of the middle column).

**Purpose:** the front door of the system. The shop (here the traffic generator or the demo UI)
tells us what shoppers do.

**Who calls (Client):** the traffic generator, the demo UI (View, Cart, Buy buttons) or the health
probe.

**Step by step:**

1. `POST /events` arrives with a batch of 1 to 500 events. Each event says "session X, product
   p-007, type view/cart/order, eventId Y".
2. **Spring Security** checks the Cognito JWT access token: is it genuine, not expired, does it
   have the `events.write` scope. In a single trace these are the `authorize request` and
   `secured request` spans. Without a valid token the request ends with 401 and nothing else happens.
3. The API validates the events (type, product, fields).
4. The API **does not count anything itself**. It puts the events on the Kinesis stream
   (`PutRecords`, the arrow to Kinesis). The partition key is `productId`, so all events of one
   product land in the same place of the stream and keep their order.
5. If Kinesis rejects some records, the API retries only those.
6. The API answers the shop that the events were accepted.

**Why like this:** the API stays fast and simple. Counting happens later and asynchronously. If
counting stalls, the shop can keep sending events because the stream holds them.

When the demo UI is open, the API also reads products, prices and chart data from DynamoDB, and
an arrow `np-api → DynamoDB` appears.

## Flow 3: demand-counter counts demand

`Client → counter:live (Lambda Context) → nd-counter (Lambda Function) → nd-counter (gear) → DynamoDB`

On the map: bottom Client → λ `counter:live` Lambda Context (bottom, 2nd column) → up to
λ `nd-counter` Lambda Function (middle, 3rd column) → up to gear `nd-counter` (top right) →
**DynamoDB**.

**Purpose:** turns raw events from the stream into counters: how many times a product was viewed,
added to a cart and bought in a given minute.

**Who calls (Client):** not a person but the Lambda poller. AWS reads the Kinesis stream itself and,
when there are new records, invokes our function with a batch of them.

**Nodes:**

- **Lambda Context `counter:live`**: AWS accepts the invocation. `live` is the alias pointing at
  the current version of the function.
- **Lambda Function**: the function's environment. On the first invocation it restores a ready JVM
  from the SnapStart snapshot, which is why Java starts quickly here.
- **Gear `nd-counter`**: our code, `DemandCounterHandler`.

**What our code does for every record in the batch:**

1. Reads the event. Skips `price_changed` (that is not demand but the announcement of a price
   change from flow 2). Also skips broken records, so one bad record cannot block the stream.
2. Runs **one DynamoDB transaction** (the arrow to DynamoDB):
   - writes "eventId Y already counted" to the `processed-events` table, **only if it is not there
     yet**,
   - and in the same step adds 1 to the counter in the `demand` table (product + minute: views,
     carts, orders).

   If the same event arrives a second time (the shop retried), the transaction does not go through
   and nothing is counted twice. This is our "exactly once".
3. If something fails (for example DynamoDB throttles), the function reports which record to
   retry from. AWS retries up to 3 times and then moves the record to the DLQ queue (there is an
   alarm for that, step 21a).

Demand counters expire after 2 hours and "already counted" markers after 24 hours, so the tables
do not grow forever.

## Flow 2: pricing changes prices every minute

`Client → np-pricing (Lambda Context) → np-pricing (Lambda Function) → np-pricing (gear) → DynamoDB and Kinesis`

On the map: middle Client → λ `np-pricing` Lambda Context (middle, 2nd column) → up to
λ `np-pricing` Lambda Function (top, 3rd column) → diagonally down to gear `np-pricing`
(bottom right) → two arrows: to **DynamoDB** (price write) and to **Kinesis** (`price_changed`).

**Purpose:** the heart of the system. It looks at demand and sets new prices.

**Who calls (Client):** EventBridge Scheduler, the AWS alarm clock that runs the function every
minute.

**Nodes:** Lambda Context and Lambda Function mean the same as in flow 3. The gear is our code,
`PricingHandler`.

**What our code does on every run:**

1. Reads all products from DynamoDB (base price, current price, floor, ceiling, version).
2. For each product reads the demand of the last minutes (what flow 3 counted) and computes a
   **demand score**: view = 1 point, cart = 3, order = 10.
3. Compares the score with the product's normal demand level:
   - demand higher than normal → price goes up,
   - lower or none → price slowly goes down.
4. Keeps to the rules: at most 10 % per step (demo mode in np), never below the floor or above the
   ceiling, and not more often than once a minute per product.
5. When the price changes, runs a **DynamoDB transaction**: writes the new price and a price
   history entry. The write succeeds only if nobody changed the product in the meantime (version
   check, optimistic locking).
6. After a change, sends a **`price_changed`** event to Kinesis (the arrow to Kinesis). A shop can
   read it to show the new price, and Firehose stores it in the S3 data lake for Athena.
7. Along the way stores the demand score, which the API uses for the "trending" list.

Right after a deploy the arrow to Kinesis may be missing: it appears with the first price change.

## How the flows connect (real order 1 → 3 → 2)

1. A shopper clicks in the shop → **flow 1** puts the event on Kinesis.
2. A second or two later **flow 3** takes it from the stream and increments the counter in DynamoDB.
3. At the next full minute **flow 2** sees the higher demand and raises the price. The demo UI
   shows it in orange.
4. `price_changed` from flow 2 goes to the same stream, but flow 3 ignores it, so there is no loop.

## What this snapshot does not show yet

Flows 1 and 3 are still separate on the map, each with its own Client, because X-Ray does not know
that the record the API put on the stream is the same one the Lambda later counts. Step 21g carries
the trace id inside each Kinesis record, so a `POST /events` and the batch that counts it will form
one trace and one connected path on the map.
