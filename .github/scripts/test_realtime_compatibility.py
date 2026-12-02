"""API-02 reference decisions and RT-01 v1 wire compatibility fixtures."""
import json
import re
import unittest
from datetime import datetime
from pathlib import Path
from uuid import UUID


FIXTURE = Path(__file__).resolve().parents[2] / "contracts/fixtures/realtime/booking-changed.json"
ACCOUNT = "10000000-0000-4000-8000-000000000001"
BOOKING = "30000000-0000-4000-8000-000000000002"
NOW = datetime.fromisoformat("2026-11-26T12:00:00Z")


def unique_object(pairs):
    value = dict(pairs)
    if len(value) != len(pairs):
        raise ValueError("Repeated JSON member")
    return value


def canonical_uuid(value):
    if type(value) is not str or str(UUID(value)) != value:
        raise ValueError("Noncanonical identity")
    return value


def reject_non_json_number(value):
    raise ValueError("Non-JSON numeric token")


def receive(body, *, bound_epoch=7, current_epoch=7, owned_booking=BOOKING,
            last_revision=3, recovery_used=False, sse_enabled=True):
    if not sse_enabled:
        return "REST_ONLY", None
    if current_epoch != bound_epoch:
        return "REJECT_SCOPE", None
    recovery = ("REST_ONLY" if recovery_used else "RESYNC"), None
    try:
        event = json.loads(body, object_pairs_hook=unique_object, parse_constant=reject_non_json_number)
        if canonical_uuid(event["recipient"]["accountId"]) != ACCOUNT:
            return "REJECT_SCOPE", None
        canonical_uuid(event["eventId"])
        if type(event["schemaVersion"]) is not int or event["schemaVersion"] != 1:
            return recovery
        if event["eventType"] != "booking.changed":
            return recovery
        aggregate = canonical_uuid(event["aggregateId"])
        if aggregate != owned_booking or canonical_uuid(event["payload"]["bookingId"]) != aggregate:
            return "REJECT_SCOPE", None
        revision = event["aggregateRevision"]
        cursor = event["cursor"]
        expires = event["expiresAt"]
        if (type(revision) is not int or not 1 <= revision <= 2**53 - 1
                or not re.fullmatch(r"[!-~]{1,256}", cursor)
                or not re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,6})?Z", expires)
                or datetime.fromisoformat(expires) <= NOW):
            return recovery
        if revision <= last_revision:
            return "ALREADY_RECONCILED", None
        if revision != last_revision + 1:
            return recovery
        # A caller commits this candidate cursor only after an owned REST snapshot at this
        # revision or later is successfully reconciled in the current epoch.
        return "READ_OWNED_SNAPSHOT", cursor
    except (KeyError, TypeError, ValueError):
        return recovery


def reconcile_cursor(decision, previous, *, required_revision, snapshot_revision,
                     still_owned, bound_epoch, current_epoch):
    action, cursor = decision
    if (action == "READ_OWNED_SNAPSHOT" and still_owned and current_epoch == bound_epoch
            and type(snapshot_revision) is int and snapshot_revision >= required_revision):
        return cursor
    return previous


class EventCompatibilityTest(unittest.TestCase):
    def setUp(self):
        self.event = json.loads(FIXTURE.read_text(encoding="utf-8"))

    def test_known_notification_preserves_meaning_with_additions_and_reordering(self):
        baseline = receive(json.dumps(self.event))
        self.assertEqual(baseline, ("READ_OWNED_SNAPSHOT", "opaque-fixture-cursor"))
        self.event = dict(reversed(self.event.items()))
        self.event["recipient"]["metadata"] = {"untrusted": True}
        self.event["payload"]["status"] = "COMPLETED"
        self.event["optionalMetadata"] = []
        self.assertEqual(receive(json.dumps(self.event)), baseline)

    def test_malformed_required_enum_version_expiry_and_revision_gap_hold_the_cursor(self):
        for field in self.event:
            with self.subTest(field=field):
                self.assertEqual(receive(json.dumps({k: v for k, v in self.event.items() if k != field})), ("RESYNC", None))
        for patch in (
            {"eventType": "payment.critical-future", "critical": False}, {"schemaVersion": 2},
            {"schemaVersion": "1"}, {"schemaVersion": True}, {"aggregateRevision": 4.0},
            {"aggregateRevision": "4"}, {"aggregateRevision": 6}, {"cursor": None},
            {"expiresAt": "2026-11-26T12:00:00Z"}, {"expiresAt": "2026-11-31T12:01:00Z"},
            {"payload": None}, {"eventId": "bad-id"},
        ):
            with self.subTest(patch=patch):
                self.assertEqual(receive(json.dumps(self.event | patch)), ("RESYNC", None))
        self.assertEqual(receive("{"), ("RESYNC", None))
        self.assertEqual(receive('{"schemaVersion":2,' + json.dumps(self.event)[1:]), ("RESYNC", None))

    def test_refused_scope_and_old_epoch_cannot_publish_or_commit_cursor(self):
        foreign = "90000000-0000-4000-8000-000000000001"
        self.assertEqual(receive(json.dumps(self.event), current_epoch=8), ("REJECT_SCOPE", None))
        self.assertEqual(receive(json.dumps(self.event), owned_booking=foreign), ("REJECT_SCOPE", None))
        for patch in ({"recipient": {"accountId": foreign}}, {"payload": {"bookingId": foreign}}):
            self.assertEqual(receive(json.dumps(self.event | patch)), ("REJECT_SCOPE", None))

    def test_repeated_incompatibility_and_disabled_stream_use_rest_without_advancing(self):
        unknown = json.dumps(self.event | {"schemaVersion": 2})
        self.assertEqual(receive(unknown), ("RESYNC", None))
        self.assertEqual(receive(unknown, recovery_used=True), ("REST_ONLY", None))
        self.assertEqual(receive(json.dumps(self.event), last_revision=4), ("ALREADY_RECONCILED", None))
        self.assertEqual(receive(json.dumps(self.event), sse_enabled=False), ("REST_ONLY", None))

    def test_cursor_commits_only_after_current_owned_snapshot_covers_the_event(self):
        body = json.dumps(self.event)
        decision = receive(body)
        binding = dict(required_revision=self.event["aggregateRevision"], bound_epoch=7, current_epoch=7,
                       snapshot_revision=4, still_owned=True)
        for invalid in ({"current_epoch": 8}, {"snapshot_revision": None}, {"snapshot_revision": 3},
                        {"still_owned": False}):
            with self.subTest(invalid=invalid):
                self.assertEqual(reconcile_cursor(decision, "previous", **(binding | invalid)), "previous")
        committed = reconcile_cursor(decision, "previous", **binding)
        self.assertEqual(committed, self.event["cursor"])
        self.assertEqual(reconcile_cursor(receive(body, last_revision=4), committed, **binding), committed)


class RealtimeV1CompatibilityTest(unittest.TestCase):
    def setUp(self):
        self.event = json.loads(FIXTURE.with_name("v1-booking-changed.json").read_text(encoding="utf-8"))

    def receive_v1(self, event, *, stream_supported=True):
        if not stream_supported:
            return "REST_ONLY", None
        try:
            if event["aggregateType"] != "BOOKING":
                return "RESYNC", None
            stamp = datetime.fromisoformat(event["occurredAt"])
            if not stamp <= NOW < datetime.fromisoformat(event["expiresAt"]):
                return "RESYNC", None
            # Scope has already been checked on the authenticated channel. The old
            # reference reader models the common strict interpretation of the event.
            return receive(json.dumps({
                "eventId": event["eventId"], "eventType": event["eventType"],
                "schemaVersion": event["schemaVersion"], "aggregateId": event["aggregateId"],
                "aggregateRevision": event["aggregateRevision"], "recipient": {"accountId": ACCOUNT},
                "cursor": event["cursor"], "expiresAt": event["expiresAt"],
                "payload": {"bookingId": event["payload"]["snapshotId"]},
            }))
        except (KeyError, TypeError, ValueError):
            return "RESYNC", None

    def test_v1_reader_uses_only_known_fields_with_or_without_additions(self):
        baseline = ("READ_OWNED_SNAPSHOT", "opaque-fixture-cursor")
        self.assertEqual(self.receive_v1(self.event), baseline)
        additive = self.event | {"optional": ["future"], "payload": self.event["payload"] | {"hint": "future"}}
        self.assertEqual(self.receive_v1(additive), baseline)
        self.assertNotIn("recipient", self.event)
        self.assertEqual(set(self.event["payload"]), {"snapshotId"})

    def test_old_rest_client_and_critical_new_type_or_version_hold_cursor(self):
        self.assertEqual(self.receive_v1(self.event, stream_supported=False), ("REST_ONLY", None))
        for patch in ({"schemaVersion": 2}, {"eventType": "payment.critical-future"}, {"aggregateType": "PAYMENT"},
                      {"occurredAt": None}, {"payload": {"snapshotId": ACCOUNT}}, {"aggregateRevision": 6}):
            with self.subTest(patch=patch):
                self.assertIn(self.receive_v1(self.event | patch), [("RESYNC", None), ("REJECT_SCOPE", None)])
