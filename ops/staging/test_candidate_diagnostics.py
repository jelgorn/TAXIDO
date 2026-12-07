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


    def test_TS01_TS02_TS04_TS05_TS07_equivalent_offsets_use_canonical_utc(self):
        timestamps = ("2026-12-07T08:01:00Z", "2026-12-07T08:01:00+00:00",
                      "2026-12-07T03:01:00-05:00", "2026-12-08T00:01:00+16:00")
        report = self.report(*(self.event("PROVIDER_STATUS", timestamp=time) for time in timestamps))
        events = report["events"][1:]
        self.assertEqual(len(timestamps), len(events))
        self.assertEqual({"2026-12-07T08:01:00.000Z"}, {event["timestamp"] for event in events})
        self.assertEqual(1, len({event["operation_id"] for event in events}))

    def test_TS03_TS08_TS11_spring_booking_bind_log_across_new_year(self):
        op = hashlib.sha256(self.operation.encode()).hexdigest()
        intent = hashlib.sha256(self.intent.encode()).hexdigest()
        line = (
            "2027-01-01T00:01:00.123+01:00 WARN --- A1_PAYMENT_BOUNDARY phase=BOOKING_BIND operation=STATUS "
            f"operationId={op} intentId={intent} http=null code=BOOKING_BIND_ERROR")
        report = self.report(line)
        self.assertEqual("OPERATOR_SELECTED", report["observations"])
        self.assertEqual("2026-12-31T23:01:00.123Z", report["events"][1]["timestamp"])
        self.assertEqual({"phase": "BOOKING_BIND", "code": "BOOKING_BIND_ERROR"}, report["first_observed_boundary"])

    def test_TS06_mixed_offsets_and_submillisecond_events_sort_by_instant(self):
        report = self.report(
            self.event("BOOKING_BIND", timestamp="2026-12-07T05:01:00.123456002-03:00"),
            self.event("PROVIDER_STATUS", timestamp="2026-12-07T09:01:00.123456001+01:00"),
            self.event("QUOTE", timestamp="2026-12-07T20:01:00+12:01", result="PASS"))
        self.assertEqual(["PREFLIGHT", "QUOTE", "PROVIDER_STATUS", "BOOKING_BIND"],
                         [event["phase"] for event in report["events"]])
        self.assertEqual("PROVIDER_STATUS", report["first_observed_boundary"]["phase"])

    def test_TS09_TS10_missing_or_invalid_offsets_and_dates_are_rejected(self):
        for timestamp in ("2026-12-07T08:01:00", "2026-02-30T08:01:00Z", "2026-12-07T08:01:00+01:60",
                          "2026-12-07T08:01:00+24:00", "2026-12-07T08:01:00-00:00", "0001-01-01T00:00:00+01:00"):
            with self.subTest(timestamp=timestamp):
                report = self.report(self.event("BOOKING_BIND", timestamp=timestamp))
                self.assertEqual("INVALID", report["observations"])
                self.assertEqual(1, len(report["events"]))


if __name__ == "__main__":
    unittest.main()
