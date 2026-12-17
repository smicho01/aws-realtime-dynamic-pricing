#!/usr/bin/env python3
"""Simulates shoppers against the Dynamic Pricing API, like browsers would.

Each session lands on one product, picked by a Zipf-like popularity (a few products get most of
the attention), sometimes browses related products of the same category, and goes down the
funnel: view, then add to cart, then order. Events are sent in batches to POST /events, the
same way a shop backend would, and retried with the same event ids when the API asks for it.

Every request carries an OAuth2 access token of the traffic-generator app client (client
credentials grant against Cognito). The token is fetched once and reused until shortly before
it expires: Cognito charges per token, never per request. The client id, secret and token URL
come from the environment (COGNITO_TOKEN_URL, COGNITO_CLIENT_ID, COGNITO_CLIENT_SECRET), never
from the command line, where any process list would show them; scripts/generate-traffic.sh
sets them from the stack.

Only the Python standard library is used, so it runs with any Python 3.9+ without a virtualenv.

Bot mode adds fake demand on top of the shoppers: views of one product, no carts and no orders,
like a script trying to push its price up. From one session, the demand-counter counts one view
per 15 minutes; with --bot-rotate-sessions every view has a new session, the anomaly guard of the
pricing engine holds the price and the fake-demand alarms fire (ADR 0015).

Usage:
    ./scripts/generate-traffic.sh np --sessions-per-minute 120 --duration 20
    ./scripts/generate-traffic.sh np --hot-product p-007    # one product goes viral
    ./scripts/generate-traffic.sh np --bot-product p-019 --bot-rate 300 --bot-rotate-sessions
    python3 traffic/generate.py --dry-run --duration 1      # print the plan, send nothing
"""

from __future__ import annotations

import argparse
import base64
import http.client
import json
import os
import random
import signal
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections import Counter
from dataclasses import dataclass, field
from datetime import datetime, timezone

MAX_EVENTS_PER_REQUEST = 500
SEND_INTERVAL_SECONDS = 5
MAX_RETRY_AFTER_SECONDS = 30
RETRY_DELAYS_SECONDS = (1, 2, 4)
REQUEST_TIMEOUT_SECONDS = 10
TOKEN_REFRESH_MARGIN_SECONDS = 300


@dataclass(frozen=True)
class Product:
    product_id: str
    category: str


@dataclass(frozen=True)
class Funnel:
    """Chances that move a session one step further. Defaults: 8 % of views add to cart, a quarter
    of those order, so about 2 % of views end in an order, typical for online shops."""

    cart_rate: float = 0.08
    order_rate: float = 0.25
    related_view_rate: float = 0.35
    max_related_views: int = 3


@dataclass
class MinuteStats:
    sessions: int = 0
    events_by_type: Counter = field(default_factory=Counter)
    events_by_product: Counter = field(default_factory=Counter)
    requests: int = 0
    retries: int = 0
    rejected_events: int = 0
    rate_limited: int = 0
    bot_views: int = 0


def zipf_weights(count: int, exponent: float) -> list[float]:
    """Weight of rank r is 1 / r^exponent: rank 1 is the most popular product."""
    return [1.0 / (rank ** exponent) for rank in range(1, count + 1)]


class ShopperSimulator:
    def __init__(self, products: list[Product], funnel: Funnel, rng: random.Random,
                 hot_product_id: str | None = None, hot_share: float = 0.3, zipf_exponent: float = 1.1):
        if not products:
            raise ValueError("No products to simulate")
        self.funnel = funnel
        self.rng = rng
        self.hot_product = next((p for p in products if p.product_id == hot_product_id), None)
        if hot_product_id and self.hot_product is None:
            raise ValueError(f"Hot product {hot_product_id} is not in the catalogue")
        self.hot_share = hot_share
        self.by_popularity = rng.sample(products, len(products))
        self.weights = zipf_weights(len(products), zipf_exponent)
        self.by_category: dict[str, list[Product]] = {}
        for product in products:
            self.by_category.setdefault(product.category, []).append(product)

    def landing_product(self) -> Product:
        if self.hot_product is not None and self.rng.random() < self.hot_share:
            return self.hot_product
        return self.rng.choices(self.by_popularity, weights=self.weights, k=1)[0]

    def session_events(self, now: datetime) -> list[dict]:
        """All events of one shopper session: views, maybe a cart, maybe an order."""
        session_id = f"s-{uuid.uuid4().hex[:12]}"
        landing = self.landing_product()
        viewed = [landing] + self._related_views(landing)
        events = [shopper_event("view", product, session_id, now) for product in viewed]

        if self.rng.random() < self.funnel.cart_rate:
            events.append(shopper_event("cart", landing, session_id, now))
            if self.rng.random() < self.funnel.order_rate:
                events.append(shopper_event("order", landing, session_id, now))
        return events

    def _related_views(self, landing: Product) -> list[Product]:
        if self.rng.random() >= self.funnel.related_view_rate:
            return []
        same_category = [p for p in self.by_category[landing.category] if p != landing]
        count = min(len(same_category), self.rng.randint(1, self.funnel.max_related_views))
        return self.rng.sample(same_category, count)


class Bot:
    """Fake demand for one product: views only. Without rotation all views share one session, the
    simplest bot; with rotation each view gets a new session id, the bot that dedup alone cannot
    stop."""

    def __init__(self, products: list[Product], product_id: str, rotate_sessions: bool):
        self.product = next((p for p in products if p.product_id == product_id), None)
        if self.product is None:
            raise ValueError(f"Bot product {product_id} is not in the catalogue")
        self.rotate_sessions = rotate_sessions
        self.session_id = f"s-bot-{uuid.uuid4().hex[:12]}"

    def views(self, count: int, now: datetime) -> list[dict]:
        return [shopper_event("view", self.product, self._session(), now) for _ in range(count)]

    def _session(self) -> str:
        return f"s-bot-{uuid.uuid4().hex[:12]}" if self.rotate_sessions else self.session_id


def shopper_event(event_type: str, product: Product, session_id: str, now: datetime) -> dict:
    return {
        "eventId": str(uuid.uuid4()),
        "type": event_type,
        "productId": product.product_id,
        "sessionId": session_id,
        "occurredAt": now.isoformat(timespec="milliseconds").replace("+00:00", "Z"),
    }


class AccessTokens:
    """Access tokens of one app client, OAuth2 client credentials grant.

    One token serves every request until TOKEN_REFRESH_MARGIN_SECONDS before it expires, so an
    hour of traffic costs one token. The secret is kept in memory only and never printed."""

    def __init__(self, token_url: str, client_id: str, client_secret: str, clock=time.monotonic):
        self.token_url = token_url
        self._basic_credentials = base64.b64encode(f"{client_id}:{client_secret}".encode()).decode()
        self._clock = clock
        self._token: str | None = None
        self._expires_at = 0.0
        self.fetched = 0

    @classmethod
    def from_environment(cls) -> AccessTokens:
        names = ("COGNITO_TOKEN_URL", "COGNITO_CLIENT_ID", "COGNITO_CLIENT_SECRET")
        missing = [name for name in names if not os.environ.get(name)]
        if missing:
            raise SystemExit(f"Missing {', '.join(missing)}. Start the generator with scripts/generate-traffic.sh.")
        return cls(*(os.environ[name] for name in names))

    def token(self) -> str:
        if self._token is None or self._clock() >= self._expires_at:
            self._fetch()
        return self._token

    def invalidate(self) -> None:
        self._token = None

    def _fetch(self) -> None:
        request = urllib.request.Request(
            self.token_url, method="POST",
            data=urllib.parse.urlencode({"grant_type": "client_credentials"}).encode(),
            headers={"Content-Type": "application/x-www-form-urlencoded",
                     "Authorization": f"Basic {self._basic_credentials}"})
        with urllib.request.urlopen(request, timeout=REQUEST_TIMEOUT_SECONDS) as response:
            body = json.load(response)
        self._token = body["access_token"]
        self._expires_at = self._clock() + int(body["expires_in"]) - TOKEN_REFRESH_MARGIN_SECONDS
        self.fetched += 1


class ApiClient:
    def __init__(self, api_url: str, tokens: AccessTokens | None = None):
        self.api_url = api_url.rstrip("/")
        self.tokens = tokens

    def _open(self, request: urllib.request.Request):
        """Sends the request with the current token. A 401 means the token was revoked or the
        pool was recreated: fetch a new token once and try again."""
        for attempt in (1, 2):
            if self.tokens is not None:
                request.add_unredirected_header("Authorization", f"Bearer {self.tokens.token()}")
            try:
                return urllib.request.urlopen(request, timeout=REQUEST_TIMEOUT_SECONDS)
            except urllib.error.HTTPError as error:
                if error.code != 401 or self.tokens is None or attempt == 2:
                    raise
                error.close()
                self.tokens.invalidate()

    def products(self) -> list[Product]:
        with self._open(urllib.request.Request(f"{self.api_url}/products")) as response:
            return [Product(item["productId"], item["category"]) for item in json.load(response)]

    def current_price(self, product_id: str) -> str:
        with self._open(urllib.request.Request(f"{self.api_url}/products/{product_id}")) as response:
            return str(json.load(response)["currentPrice"])

    def send_events(self, events: list[dict], stats: MinuteStats) -> None:
        """Sends one batch. 503 and network errors are retried with the same event ids, so a
        retry never counts twice; 429 waits for its Retry-After first; 400 means the batch itself
        is wrong and is not retried."""
        body = json.dumps(events).encode()
        for attempt, delay in enumerate((0,) + RETRY_DELAYS_SECONDS):
            if delay:
                stats.retries += 1
                time.sleep(delay)
            request = urllib.request.Request(f"{self.api_url}/events", data=body, method="POST",
                                             headers={"Content-Type": "application/json"})
            stats.requests += 1
            try:
                with self._open(request):
                    return
            except urllib.error.HTTPError as error:
                with error:
                    if error.code == 429:
                        stats.rate_limited += 1
                        time.sleep(min(int(error.headers.get("Retry-After") or 1), MAX_RETRY_AFTER_SECONDS))
                        continue
                    if error.code != 503:
                        print(f"  ! {error.code} for a batch of {len(events)}: {error.read().decode()[:200]}",
                              file=sys.stderr)
                        stats.rejected_events += len(events)
                        return
            except (urllib.error.URLError, http.client.HTTPException, OSError) as error:
                print(f"  ! attempt {attempt + 1}: {error}", file=sys.stderr)
        stats.rejected_events += len(events)


def in_batches(events: list[dict]) -> list[list[dict]]:
    return [events[start:start + MAX_EVENTS_PER_REQUEST] for start in range(0, len(events), MAX_EVENTS_PER_REQUEST)]


def print_minute(minute_start: datetime, stats: MinuteStats, watched: str | None, watched_price: str | None) -> None:
    types = stats.events_by_type
    top = ", ".join(f"{product} {count}" for product, count in stats.events_by_product.most_common(3))
    line = (f"{minute_start:%H:%M} | sessions {stats.sessions:4d} | view {types['view']:5d} "
            f"cart {types['cart']:4d} order {types['order']:3d} | requests {stats.requests:3d} "
            f"retries {stats.retries} rate-limited {stats.rate_limited} rejected {stats.rejected_events} | top: {top}")
    if stats.bot_views:
        line += f" | bot views {stats.bot_views}"
    if watched_price is not None:
        line += f" | {watched} price {watched_price}"
    print(line, flush=True)


def is_safe_api_url(url: str) -> bool:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme == "https":
        return True
    return parsed.scheme == "http" and parsed.hostname in ("localhost", "127.0.0.1")


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Simulate shoppers against the Dynamic Pricing API.")
    parser.add_argument("--api-url", default=os.environ.get("API_URL"),
                        help="API base URL, default: $API_URL")
    parser.add_argument("--sessions-per-minute", type=int, default=60)
    parser.add_argument("--duration", type=float, default=10, help="minutes, 0 runs until Ctrl+C")
    parser.add_argument("--hot-product", help="product id that gets a share of all sessions, e.g. p-007")
    parser.add_argument("--hot-share", type=float, default=0.3, help="share of sessions for the hot product")
    parser.add_argument("--bot-product", help="product id a bot sends fake views for, e.g. p-019")
    parser.add_argument("--bot-rate", type=int, default=300, help="bot views per minute, default 300")
    parser.add_argument("--bot-rotate-sessions", action="store_true",
                        help="a new session id for every bot view, instead of one session")
    parser.add_argument("--seed", type=int, help="fixed seed for a repeatable popularity ranking")
    parser.add_argument("--dry-run", action="store_true", help="print the first minute of events, send nothing")
    args = parser.parse_args(argv)
    if not args.api_url and not args.dry_run:
        parser.error("--api-url is required (or export API_URL)")
    if args.api_url and not is_safe_api_url(args.api_url):
        parser.error("--api-url must start with https:// (plain http only for localhost): "
                     "the access token must never travel unencrypted")
    if args.sessions_per_minute < 1:
        parser.error("--sessions-per-minute must be at least 1")
    if not 0 <= args.hot_share <= 1:
        parser.error("--hot-share must be between 0 and 1")
    if args.bot_rate < 1:
        parser.error("--bot-rate must be at least 1")
    if args.bot_rotate_sessions and not args.bot_product:
        parser.error("--bot-rotate-sessions needs --bot-product")
    return args


def dry_run_products() -> list[Product]:
    categories = ("electronics", "home", "sports")
    return [Product(f"p-{number:03d}", categories[(number - 1) // 10]) for number in range(1, 31)]


def run(args: argparse.Namespace) -> int:
    rng = random.Random(args.seed)
    client = None if args.dry_run else ApiClient(args.api_url, AccessTokens.from_environment())
    products = dry_run_products() if client is None else client.products()
    simulator = ShopperSimulator(products, Funnel(), rng, args.hot_product, args.hot_share)
    bot = Bot(products, args.bot_product, args.bot_rotate_sessions) if args.bot_product else None
    watched = args.bot_product or args.hot_product

    if client is None:
        now = datetime.now(timezone.utc)
        events = [event for _ in range(args.sessions_per_minute) for event in simulator.session_events(now)]
        if bot is not None:
            events += bot.views(args.bot_rate, now)
        print(json.dumps(events[:5], indent=2))
        print(f"... {len(events)} events in one minute: {dict(Counter(e['type'] for e in events))}")
        return 0

    stopping = False

    def stop(_signal, _frame):
        nonlocal stopping
        if not stopping:
            print("Stopping after the current batch...", flush=True)
        stopping = True

    signal.signal(signal.SIGINT, stop)
    print(f"{len(products)} products, {args.sessions_per_minute} sessions per minute"
          + (f", hot product {args.hot_product} ({args.hot_share:.0%} of sessions)" if args.hot_product else "")
          + (f", bot on {args.bot_product}: {args.bot_rate} views per minute from "
             + ("rotating sessions" if args.bot_rotate_sessions else "one session") if bot else "")
          + ". Ctrl+C to stop.", flush=True)

    started = time.monotonic()
    end = None if args.duration == 0 else started + args.duration * 60
    sessions_per_tick = args.sessions_per_minute * SEND_INTERVAL_SECONDS / 60
    bot_views_per_tick = args.bot_rate * SEND_INTERVAL_SECONDS / 60
    session_credit = 0.0
    bot_credit = 0.0
    minute_start = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    stats = MinuteStats()
    total = Counter()

    while not stopping and (end is None or time.monotonic() < end):
        tick_started = time.monotonic()
        now = datetime.now(timezone.utc)
        if now.replace(second=0, microsecond=0) != minute_start:
            watched_price = client.current_price(watched) if watched else None
            print_minute(minute_start, stats, watched, watched_price)
            minute_start, stats = now.replace(second=0, microsecond=0), MinuteStats()

        session_credit += sessions_per_tick
        sessions, session_credit = int(session_credit), session_credit - int(session_credit)
        events = [event for _ in range(sessions) for event in simulator.session_events(now)]
        stats.sessions += sessions
        if bot is not None:
            bot_credit += bot_views_per_tick
            bot_views, bot_credit = int(bot_credit), bot_credit - int(bot_credit)
            events += bot.views(bot_views, now)
            stats.bot_views += bot_views
        for event in events:
            stats.events_by_type[event["type"]] += 1
            stats.events_by_product[event["productId"]] += 1
            total[event["type"]] += 1
        for batch in in_batches(events):
            client.send_events(batch, stats)

        next_tick = tick_started + SEND_INTERVAL_SECONDS
        while not stopping and time.monotonic() < next_tick:
            time.sleep(min(0.2, next_tick - time.monotonic()))

    print_minute(minute_start, stats, watched, client.current_price(watched) if watched else None)
    print(f"Done. Sent view {total['view']}, cart {total['cart']}, order {total['order']}. "
          f"Access tokens fetched: {client.tokens.fetched}.")
    return 0


if __name__ == "__main__":
    sys.exit(run(parse_args(sys.argv[1:])))
