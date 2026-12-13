# Demo UI

A small React shop page for showing the system to people. It shows live prices, lets you act like
a shopper and explains every price change. It runs locally with Vite.

The browser never talks to the API directly and never holds a secret or a token. It calls
`/api/...` on the Vite dev server, where a small proxy (`dev-server/apiProxy.ts`) adds the access
token of the `demo-ui` Cognito app client and forwards the call (see ADR 0012). The token is
fetched once and kept in the dev server's memory for its hour. The proxy forwards only the calls
the page makes, listens on localhost only and refuses requests from other origins.

Needs Node 20.19+ or 22.12+.

```bash
(cd ui && npm install)          # once
./scripts/run-ui.sh np          # from the repository root: http://localhost:5173
(cd ui && npm run build)        # type check and production build into ui/dist
```

`run-ui.sh` reads the API URL, token URL, client id and secret of the environment and passes them
to the dev server as environment variables (no `VITE_` prefix, so they never reach the bundle).
Plain `npm run dev` starts the page, but every API call then answers `503`. An old
`ui/.env.local` with `VITE_API_URL` is no longer used and can be deleted.

## What is on the page

- **Trending now**: the five products with the highest demand score of the last 15 minutes
  (`GET /products/trending`). Empty when nobody is shopping.
- **Product grid**: every product with its current price (`GET /products` every 5 seconds, paused
  while the browser tab is hidden). A price that changed since the page was opened turns orange
  with an up arrow, or blue with a down arrow, and shows the price it had before.
- **View, Cart, Buy**: each click sends one shopper event to `POST /events` and adds 1, 3 or 10
  to the demand score. The session id is anonymous and kept per browser tab.
- **Product details** (click a product name): price chart with floor, base and ceiling, demand per
  minute, and the reasons the pricing job wrote for the last changes. Refreshes every 10 seconds.
  The charts library loads only when the panel opens.

## Try it

Open one product, click **Buy** five times and watch the demand bar appear. Within a minute or two
the price steps up in orange. Stop clicking and, once the demand leaves the 15 minute window, the
price steps back down in blue towards the floor (90 % of the base price).
