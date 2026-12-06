import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from uuid import uuid4

from candidate_diagnostics import diagnostic_report


class DiagnosticTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "private.jsonl"
        self.intent = str(uuid4())
        self.operation = str(uuid4())
        self.preflight = {"candidate_id": "taxido-fixture", "status": "PASS", "checks": []}

    def event(self, phase, **fields):
        return {"timestamp": "2026-12-07T08:01:00Z", "phase": phase, "result": "UNKNOWN",
                "payment_intent_id": self.intent, "operation_id": self.operation} | fields

    def report(self, *rows):
        self.path.write_text("\n".join(row if isinstance(row, str) else json.dumps(row) for row in rows),
                             encoding="utf-8")
        return diagnostic_report(self.preflight, self.path, "2026-12-07T08:00:00Z")

    def test_D01_D03_token_create_and_intent_aliases_share_the_attempt(self):
        intent = hashlib.sha256(self.intent.encode()).hexdigest()
        op = hashlib.sha256(self.operation.encode()).hexdigest()
        log = (f"2026-12-07T08:02:00.001Z WARN A1_PAYMENT_BOUNDARY phase=PROVIDER_TOKEN operation=CREATE "
               f"operationId={op} intentId={intent} http=401 code=GOPAY_CREDENTIALS_REJECTED")
        result = self.report(self.event("PAYMENT_INTENT_ADMISSION", result="PASS"), log,
                             self.event("PROVIDER_CREATE", timestamp="2026-12-07T08:03:00Z"))
        self.assertEqual(result["first_observed_boundary"]["phase"], "PROVIDER_TOKEN")
        self.assertEqual(result["events"][2]["http_status"], 401)
        self.assertEqual(result["events"][1]["payment_intent_id"], result["events"][2]["payment_intent_id"])
        self.assertEqual(result["events"][1]["operation_id"], result["events"][2]["operation_id"])
        self.assertEqual(result["candidate_id"], self.preflight["candidate_id"])
        self.assertTrue(result["diagnostic_run_id"])
        self.assertEqual(0, result["provider_calls_by_reporter"])

    def test_D02_preflight_failure_stops_before_reading_any_payment_observation(self):
        self.preflight.update(status="BLOCKED", checks=[{"code": "ROUTING_PROVIDER", "status": "BLOCKED"}])
        report = self.report(self.event("PROVIDER_CREATE"))
        self.assertEqual(report["first_observed_boundary"], {"phase": "PREFLIGHT", "code": "ROUTING_PROVIDER"})
        self.assertEqual(report["observations"], "NOT_VERIFIED")
        self.assertEqual(len(report["events"]), 1)

    def test_D04_status_and_booking_bind_are_distinct(self):
        for phase in ("PROVIDER_STATUS", "BOOKING_BIND"):
            result = self.report(self.event(phase, result="FAIL"))
            self.assertEqual(result["first_observed_boundary"]["phase"], phase)
            self.assertIn("CAPTURE", result["unobserved_phases"])

    def test_D05_D06_missing_ids_and_arbitrary_secrets_are_redacted(self):
        private = "private-token,person@example.test,https://checkout.test/?card=4111111111111111"
        event = self.event("QUOTE", code=private, state_before=private, provider_id=private, payment_intent_id=None,
                           operation_id=None, correlation_id=private, authorization=private, cookies=private)
        report = self.report(event)
        self.assertEqual(report["events"][1]["correlation"], "NOT_VERIFIED")
        self.assertEqual(report["events"][1]["code"], "DETAIL_NOT_VERIFIED")
        self.assertNotIn("private-token", json.dumps(report))
        self.assertNotIn("person@example.test", json.dumps(report))
        self.assertNotIn("4111111111111111", json.dumps(report))
        self.assertEqual("INVALID", self.report(self.event("QUOTE"), self.event(
            "BOOKING_BIND", payment_intent_id=str(uuid4())))["observations"])


if __name__ == "__main__":
    unittest.main()
