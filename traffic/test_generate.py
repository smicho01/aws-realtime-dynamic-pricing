"""Tests of the traffic generator. Run: python3 -m unittest discover -s traffic -v"""

from __future__ import annotations

import base64
import json
import random
import threading
import unittest
from collections import Counter
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, HTTPServer
from unittest import mock

import generate
from generate import AccessTokens, ApiClient, Funnel, MinuteStats, Product, ShopperSimulator

NOW = datetime(2026, 12, 12, 20, 15, 30, 123000, tzinfo=timezone.utc)
PRODUCTS = generate.dry_run_products()


def simulator(hot_product_id: str | None = None, funnel: Funnel = Funnel()) -> ShopperSimulator:
    return ShopperSimulator(PRODUCTS, funnel, random.Random(7), hot_product_id)


def many_sessions(sim: ShopperSimulator, count: int = 20000) -> list[dict]:
    return [event for _ in range(count) for event in sim.session_events(NOW)]


class PopularityTest(unittest.TestCase):

    def test_first_ranks_are_the_most_popular(self):
        weights = generate.zipf_weights(30, 1.1)
        self.assertEqual(weights, sorted(weights, reverse=True))
        self.assertGreater(weights[0], 10 * weights[-1])

    def test_a_few_products_get_most_of_the_views(self):
        views = Counter(e["productId"] for e in many_sessions(simulator()) if e["type"] == "view")
        top_five = sum(count for _, count in views.most_common(5))
        self.assertGreater(top_five / sum(views.values()), 0.4)

    def test_hot_product_gets_its_share_of_landings(self):
        sim = simulator("p-007")
        landings = Counter(sim.landing_product().product_id for _ in range(20000))
        self.assertGreater(landings["p-007"] / 20000, 0.3)

    def test_unknown_hot_product_is_refused(self):
        with self.assertRaises(ValueError):
            simulator("p-999")


class BotTest(unittest.TestCase):

    def test_sends_only_views_of_its_product(self):
        events = generate.Bot(PRODUCTS, "p-019", rotate_sessions=False).views(50, NOW)
        self.assertEqual({(e["type"], e["productId"]) for e in events}, {("view", "p-019")})
        self.assertEqual(len({e["eventId"] for e in events}), 50)

    def test_uses_one_session_by_default(self):
        events = generate.Bot(PRODUCTS, "p-019", rotate_sessions=False).views(50, NOW)
        self.assertEqual(len({e["sessionId"] for e in events}), 1)

    def test_rotates_sessions_on_request(self):
        events = generate.Bot(PRODUCTS, "p-019", rotate_sessions=True).views(50, NOW)
        self.assertEqual(len({e["sessionId"] for e in events}), 50)

    def test_unknown_bot_product_is_refused(self):
        with self.assertRaises(ValueError):
            generate.Bot(PRODUCTS, "p-999", rotate_sessions=True)

    def test_rotation_without_a_bot_product_is_refused(self):
        with self.assertRaises(SystemExit), mock.patch("sys.stderr"):
            generate.parse_args(["--dry-run", "--bot-rotate-sessions"])

    def test_plain_http_api_url_is_refused(self):
        with self.assertRaises(SystemExit), mock.patch("sys.stderr"):
            generate.parse_args(["--api-url", "http://api.np.example.com"])

    def test_https_and_local_http_api_urls_are_accepted(self):
        for url in ("https://api.np.example.com", "http://localhost:8080", "http://127.0.0.1:8080"):
            self.assertEqual(url, generate.parse_args(["--api-url", url]).api_url)

    def test_bot_rate_must_be_positive(self):
        with self.assertRaises(SystemExit), mock.patch("sys.stderr"):
            generate.parse_args(["--dry-run", "--bot-product", "p-019", "--bot-rate", "0"])

    def test_dry_run_shows_the_bot_views(self):
        args = generate.parse_args(["--dry-run", "--sessions-per-minute", "1", "--bot-product", "p-019",
                                    "--bot-rate", "40"])
        with mock.patch("builtins.print") as printed:
            generate.run(args)
        summary = printed.call_args_list[-1].args[0]
        self.assertIn("'view'", summary)
        self.assertGreaterEqual(int(summary.split("... ")[1].split(" events")[0]), 41)


class FunnelTest(unittest.TestCase):

    def test_about_two_percent_of_sessions_end_in_an_order(self):
        types = Counter(e["type"] for e in many_sessions(simulator()))
        self.assertAlmostEqual(types["cart"] / 20000, 0.08, delta=0.01)
        self.assertAlmostEqual(types["order"] / 20000, 0.02, delta=0.005)

    def test_an_order_always_follows_a_cart_of_the_same_product_and_session(self):
        sim = simulator(funnel=Funnel(cart_rate=1.0, order_rate=1.0, related_view_rate=0.0))
        events = sim.session_events(NOW)
        self.assertEqual([e["type"] for e in events], ["view", "cart", "order"])
        self.assertEqual(len({(e["productId"], e["sessionId"]) for e in events}), 1)

    def test_related_views_stay_in_the_category(self):
        sim = simulator(funnel=Funnel(cart_rate=0.0, related_view_rate=1.0))
        categories = {p.product_id: p.category for p in PRODUCTS}
        for _ in range(200):
            events = sim.session_events(NOW)
            self.assertEqual(len({categories[e["productId"]] for e in events}), 1)
            self.assertEqual(len({e["productId"] for e in events}), len(events))


class EventFormatTest(unittest.TestCase):

    def test_event_has_the_fields_of_the_contract(self):
        event = generate.shopper_event("view", Product("p-005", "electronics"), "s-1", NOW)
        self.assertEqual(set(event), {"eventId", "type", "productId", "sessionId", "occurredAt"})
        self.assertEqual(event["occurredAt"], "2026-12-12T20:15:30.123Z")

    def test_large_batches_are_split_at_500(self):
        sizes = [len(batch) for batch in generate.in_batches([{}] * 1200)]
        self.assertEqual(sizes, [500, 500, 200])


class FakeApi(BaseHTTPRequestHandler):
    """The API on /events, the Cognito token endpoint on /oauth2/token."""
    planned_statuses: list[int] = []
    bodies: list[list[dict]] = []
    authorizations: list[str | None] = []
    token_requests: list[tuple[str, str]] = []

    def do_POST(self):
        if self.path == "/oauth2/token":
            self._issue_token()
            return
        FakeApi.authorizations.append(self.headers.get("Authorization"))
        FakeApi.bodies.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
        status = FakeApi.planned_statuses.pop(0)
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(b"{}")

    def _issue_token(self):
        body = self.rfile.read(int(self.headers["Content-Length"])).decode()
        FakeApi.token_requests.append((self.headers["Authorization"], body))
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        token = f"token-{len(FakeApi.token_requests)}"
        self.wfile.write(json.dumps({"access_token": token, "expires_in": 3600, "token_type": "Bearer"}).encode())

    def log_message(self, *args):
        pass


class SendEventsTest(unittest.TestCase):

    def setUp(self):
        self.server = HTTPServer(("127.0.0.1", 0), FakeApi)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.client = ApiClient(f"http://127.0.0.1:{self.server.server_port}")
        FakeApi.bodies = []
        FakeApi.authorizations = []
        FakeApi.token_requests = []
        sleep = mock.patch("generate.time.sleep")
        sleep.start()
        self.addCleanup(sleep.stop)

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def test_503_is_retried_with_the_same_event_ids(self):
        FakeApi.planned_statuses = [503, 503, 202]
        stats = MinuteStats()
        events = [generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)]

        self.client.send_events(events, stats)

        self.assertEqual(stats.requests, 3)
        self.assertEqual(stats.retries, 2)
        self.assertEqual(stats.rejected_events, 0)
        self.assertEqual({batch[0]["eventId"] for batch in FakeApi.bodies}, {events[0]["eventId"]})

    def test_429_waits_for_retry_after_and_sends_the_same_batch_again(self):
        FakeApi.planned_statuses = [429, 202]
        stats = MinuteStats()
        events = [generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)]

        self.client.send_events(events, stats)

        self.assertEqual(stats.requests, 2)
        self.assertEqual(stats.rate_limited, 1)
        self.assertEqual(stats.rejected_events, 0)
        self.assertEqual({batch[0]["eventId"] for batch in FakeApi.bodies}, {events[0]["eventId"]})

    def test_400_is_not_retried(self):
        FakeApi.planned_statuses = [400]
        stats = MinuteStats()

        self.client.send_events([generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)], stats)

        self.assertEqual(stats.requests, 1)
        self.assertEqual(stats.rejected_events, 1)

    def test_gives_up_after_the_last_retry(self):
        FakeApi.planned_statuses = [503, 503, 503, 503]
        stats = MinuteStats()

        self.client.send_events([generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)], stats)

        self.assertEqual(stats.requests, 4)
        self.assertEqual(stats.rejected_events, 1)


class AccessTokenTest(SendEventsTest):
    """The retry tests of SendEventsTest run again here, with tokens."""

    def setUp(self):
        super().setUp()
        self.now = 1000.0
        self.tokens = AccessTokens(f"http://127.0.0.1:{self.server.server_port}/oauth2/token",
                                   "client-1", "secret-1", clock=lambda: self.now)
        self.client = ApiClient(f"http://127.0.0.1:{self.server.server_port}", self.tokens)

    def send_one(self):
        self.client.send_events([generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)], MinuteStats())

    def test_asks_for_a_token_with_client_credentials(self):
        FakeApi.planned_statuses = [202]

        self.send_one()

        authorization, body = FakeApi.token_requests[0]
        self.assertEqual(authorization, "Basic " + base64.b64encode(b"client-1:secret-1").decode())
        self.assertEqual(body, "grant_type=client_credentials")
        self.assertEqual(FakeApi.authorizations, ["Bearer token-1"])

    def test_reuses_the_token_for_many_requests(self):
        FakeApi.planned_statuses = [202, 202, 202]

        for _ in range(3):
            self.send_one()
            self.now += 600

        self.assertEqual(self.tokens.fetched, 1)
        self.assertEqual(FakeApi.authorizations, ["Bearer token-1"] * 3)

    def test_fetches_a_new_token_shortly_before_expiry(self):
        FakeApi.planned_statuses = [202, 202]

        self.send_one()
        self.now += 3600 - generate.TOKEN_REFRESH_MARGIN_SECONDS
        self.send_one()

        self.assertEqual(self.tokens.fetched, 2)
        self.assertEqual(FakeApi.authorizations, ["Bearer token-1", "Bearer token-2"])

    def test_401_fetches_a_new_token_once_and_retries(self):
        FakeApi.planned_statuses = [401, 202]
        stats = MinuteStats()

        self.client.send_events([generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)], stats)

        self.assertEqual(FakeApi.authorizations, ["Bearer token-1", "Bearer token-2"])
        self.assertEqual(stats.rejected_events, 0)

    def test_second_401_rejects_the_batch(self):
        FakeApi.planned_statuses = [401, 401]
        stats = MinuteStats()

        self.client.send_events([generate.shopper_event("view", PRODUCTS[0], "s-1", NOW)], stats)

        self.assertEqual(self.tokens.fetched, 2)
        self.assertEqual(stats.rejected_events, 1)

    def test_missing_credentials_stop_the_generator(self):
        with mock.patch.dict("os.environ", {}, clear=True), self.assertRaises(SystemExit) as stop:
            AccessTokens.from_environment()
        self.assertIn("COGNITO_CLIENT_SECRET", str(stop.exception))


if __name__ == "__main__":
    unittest.main()
