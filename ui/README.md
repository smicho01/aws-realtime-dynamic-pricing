# Demo UI

A small React shop page that shows live prices from the API. It runs locally with Vite and talks
to the API of an environment directly, so the API must allow `http://localhost:5173` (CORS, set in
`api/src/main/resources/environments/np.yml`).

Needs Node 20.19+ or 22.12+.

```bash
cd ui
cp .env.example .env.local      # then set VITE_API_URL, for example the np API on EC2
npm install
npm run dev                     # http://localhost:5173
npm run build                   # type check and production build into ui/dist
```

The product grid asks `GET /products` every 5 seconds and pauses while the browser tab is hidden.
A price that changed since the page was opened turns orange with an up arrow, or blue with a down
arrow, and shows the price it had before.
