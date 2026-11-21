"""B preflight contracts: controlled HTTP only, including a nonempty historical ledger."""
from email.message import Message
import json
from pathlib import Path
import unittest
import gopay05b_closed_ingress as preflight


class Peer:
    def __init__(self):
        self.calls = []
        self.card = False
        self.secure = True
        self.owner = "customer-account"
        self.quote_exists = True
        self.location = "/jazda/potvrdenie"
        self.expose_private = False

    def __call__(self, method, path, expected, headers=None, body=None, private=False):
        self.calls.append((method, path, private))
        response = Message()
        data = {}
        status = expected
        if path.endswith("/csrf"):
            data = {"cookieName": "XSRF-TOKEN", "headerName": "X-XSRF-TOKEN"}
            response.add_header("Set-Cookie", "XSRF-TOKEN=controlled-csrf; Secure; SameSite=Lax; Path=/")
        elif path == "/api/v1/web/auth/login" and expected == 204:
            response.add_header("Set-Cookie", "session=controlled-session; HttpOnly; SameSite=Lax; Path=/" + ("; Secure" if self.secure else ""))
        elif path == "/api/v1/web/auth/me" and expected == 200:
            data = {"email": "customer@example.test", "accountId": "customer-account", "roles": ["CUSTOMER"]}
        elif path == "/api/v1/payments/methods":
            data = {"card": self.card, "cash": False, "provider": "GOPAY"}
        elif path.startswith("/api/v1/quotes/") and not private:
            data = {"quoteId": path.rsplit("/", 1)[1], "ownerAccountId": self.owner}
            if not self.quote_exists:
                status = 404
        elif path == "/api/v1/auth/login":
            data = {"accessToken": "controlled-driver-token"}
        elif path == "/api/v1/auth/me":
            data = {"accountId": "driver-account", "roles": ["CUSTOMER", "DRIVER"]}
        elif path.startswith("/platba/navrat"):
            response.add_header("Location", self.location)
        elif self.expose_private and path == "/api/v1/drivers/me":
            status = 200
        if status != expected:
            raise RuntimeError("Controlled HTTP status mismatch")
        return response, json.dumps(data).encode()


class ClosedIngressTest(unittest.TestCase):
    def setUp(self):
        self.session = {"publicOrigin": "https://controlled-b.trycloudflare.com", "customerEmail": "customer@example.test",
                        "driverEmail": "driver@example.test", "ownershipQuoteId": "10000000-0000-4000-8000-000000000001"}
        self.identities = {"customer@example.test": "controlled-customer-password", "driver@example.test": "controlled-driver-password"}

    def test_existing_quote_with_nonempty_history_never_posts_quote_intent_or_finance(self):
        peer = Peer()
        report = preflight.verify(self.session, self.identities, peer)
        self.assertEqual(report["status"], "PASS_B_CLOSED_INGRESS")
        self.assertFalse(report["assumesEmptyFinancialDatabase"])
        self.assertFalse(report["quoteCreated"])
        self.assertFalse(report["intentCreated"])
        self.assertFalse(report["financialPostSent"])
        self.assertEqual(report["callbackProvenance"], "NOT_VERIFIED")
        for method, path, _ in peer.calls:
            if method == "POST":
                self.assertIn(path, ("/api/v1/web/auth/login", "/api/v1/web/auth/logout", "/api/v1/auth/login"))
        encoded = json.dumps(report)
        for private in ("controlled-session", "controlled-csrf", "controlled-driver-token", *self.identities.values()):
            self.assertNotIn(private, encoded)

    def test_example_placeholder_is_nonoperational_before_any_http(self):
        example = json.loads(Path(__file__).with_name("gopay-scenario-b.session.example.json").read_text(encoding="utf-8"))
        for field in ("financialSession", "financialScenarioBApproved", "workerEnabled", "checkoutEnabled"):
            self.assertIs(example[field], False)
        peer = Peer()
        with self.assertRaises(ValueError):
            preflight.verify({**self.session, "ownershipQuoteId": example["ownershipQuoteId"]}, self.identities, peer)
        self.assertEqual(peer.calls, [])

    def test_missing_or_invalid_quote_never_falls_back_or_contacts_a_peer(self):
        sessions = [{**self.session, "ownershipQuoteId": value} for value in ("", "not-a-uuid", None)]
        sessions.append({key: value for key, value in self.session.items() if key != "ownershipQuoteId"})
        for session in sessions:
            peer = Peer()
            with self.subTest(session=session), self.assertRaises((ValueError, TypeError, KeyError)):
                preflight.verify(session, self.identities, peer)
            self.assertEqual(peer.calls, [])

    def test_transport_refuses_all_business_posts_before_any_connection(self):
        transport = preflight.Transport(self.session["publicOrigin"])
        for path in ("/api/v1/quotes", "/api/v1/payment-intents", "/api/v1/drivers/me/bookings/id/complete",
                     "/api/v1/admin/bookings/id/refund", "/api/payments/payment/id/capture"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                transport("POST", path, 200)

    def test_secure_cookie_checkout_ownership_return_and_private_route_fail_closed(self):
        for field, value in (("secure", False), ("card", True), ("owner", "other-account"), ("quote_exists", False),
                             ("location", "/jazda/potvrdenie?id=untrusted"), ("expose_private", True)):
            peer = Peer()
            setattr(peer, field, value)
            with self.subTest(field=field), self.assertRaises((RuntimeError, preflight.CheckFailed)):
                preflight.verify(self.session, self.identities, peer)

    def test_only_exact_quick_https_origin_is_accepted(self):
        for origin in ("http://controlled-b.trycloudflare.com", "https://taxido.eu", "https://controlled-b.trycloudflare.com/path",
                       "https://user@controlled-b.trycloudflare.com", "https://controlled-b.trycloudflare.com?x=1"):
            with self.subTest(origin=origin), self.assertRaises(ValueError):
                preflight.Transport(origin)


if __name__ == "__main__":
    unittest.main()
