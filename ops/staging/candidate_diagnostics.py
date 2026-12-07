"""Export an allowlisted timeline from operator-selected evidence for one attempt."""
from datetime import datetime, timezone
import hashlib
import hmac
import re
import secrets
from uuid import UUID, uuid4

from candidate import parse

PHASES = {
    "PREFLIGHT": "staging", "QUOTE": "pricing", "PAYMENT_INTENT_ADMISSION": "payments",
    "PROVIDER_TOKEN": "gopay_transport", "PROVIDER_CREATE": "gopay_transport",
    "PROVIDER_STATUS": "gopay_transport", "CALLBACK_NOTIFICATION": "payments",
    "AUTHORIZATION_VERIFICATION": "payments", "BOOKING_BIND": "bookings", "DISPATCH": "dispatch",
    "CAPTURE": "gopay_transport", "VOID": "gopay_transport", "REFUND": "gopay_transport",
    "FINANCIAL_PROJECTION": "payments",
}
CODES = {
    "OBSERVED", "GOPAY_CREDENTIALS_REJECTED", "GOPAY_OUTCOME_UNKNOWN", "GOPAY_INVALID_RESPONSE",
    "GOPAY_RESPONSE_MISMATCH", "GOPAY_DISABLED", "BOOKING_BIND_REJECTED", "BOOKING_BIND_ERROR",
    "ROUTING_UNAVAILABLE", "ROUTING_INVALID", "CARD_UNAVAILABLE", "QUOTE_EXPIRED", "DISPATCH_UNAVAILABLE",
}
STATES = {
    "CREATED", "PAYMENT_METHOD_CHOSEN", "PENDING_AUTHORIZATION", "UNKNOWN", "AUTHORIZED",
    "PAID", "CANCELED", "TIMEOUTED", "REFUNDED", "PARTIALLY_REFUNDED", "EXPIRED", "REJECTED",
    "BOOKING_CREATED", "READY", "IN_FLIGHT", "REVIEW", "FINISHED", "FAILED",
    "SEARCHING", "ASSIGNED", "ARRIVED", "IN_PROGRESS", "COMPLETED", "CANCELLED", "ABORTED",
    "CAPTURED", "VOIDED", "RECONCILIATION_REQUIRED", "CONFIRMED",
}
RESULTS = {"PASS", "FAIL", "BLOCKED", "UNKNOWN", "NOT_VERIFIED"}
OPERATIONS = {"CREATE", "STATUS", "CAPTURE", "VOID", "REFUND"}
IDENTITIES = ("correlation_id", "operation_id", "payment_intent_id", "booking_id", "provider_id")
LOG_EVENT = re.compile(
    r".*?\bA1_PAYMENT_BOUNDARY phase=([A-Z_]+) operation=([A-Z]+) "
    r"operationId=([a-f0-9]{64}) intentId=([a-f0-9]{64}) http=(\d{3}|null) code=([A-Z_]+)\s*"
)
TIMESTAMP = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}"
                       r"(?:[.,]([0-9]{1,9}))?(?:Z|[+-](?:[01][0-9]|2[0-3]):[0-5][0-9])")


def utc_now():
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def aliased(key, field, value):
    if not isinstance(value, str):
        return None
    if field == "provider_id":
        if not re.fullmatch(r"[1-9]\d{0,18}", value, re.ASCII):
            return None
    elif not re.fullmatch(r"[a-f0-9]{64}", value):
        try:
            value = hashlib.sha256(str(UUID(value)).encode("ascii")).hexdigest()
        except ValueError:
            return None
    return hmac.digest(key, (field + ":" + value).encode("ascii"), "sha256").hex()[:32]


def parse_boundary(line):
    timestamp = line.split(maxsplit=1)[0]
    match = LOG_EVENT.fullmatch(line)
    if not match:
        raise ValueError
    phase, operation, operation_id, intent_id, http, code = match.groups()
    return {"timestamp": timestamp, "phase": phase, "operation": operation, "operation_id": operation_id,
            "payment_intent_id": intent_id, "http_status": None if http == "null" else int(http),
            "code": code, "result": "FAIL" if phase == "BOOKING_BIND" else "UNKNOWN"}


def sanitized_event(row, key):
    phase = row["phase"]
    result = row["result"]
    match = TIMESTAMP.fullmatch(row["timestamp"])
    if not match or row["timestamp"].endswith("-00:00") or phase == "PREFLIGHT" or phase not in PHASES or result not in RESULTS:
        raise ValueError
    timestamp = datetime.fromisoformat(row["timestamp"]).astimezone(timezone.utc)
    fractional_tail = (match[1] or "").ljust(9, "0")[6:]
    http = row.get("http_status")
    aliases = {field: aliased(key, field, row.get(field)) for field in IDENTITIES}
    return (timestamp, fractional_tail), {
            "timestamp": timestamp.isoformat(timespec="milliseconds").replace("+00:00", "Z"),
            "phase": phase, "component": PHASES[phase], "result": result,
            "operation": row.get("operation") if row.get("operation") in OPERATIONS else None,
            "http_status": http if type(http) is int and 100 <= http <= 599 else None,
            "code": row.get("code") if row.get("code") in CODES else "DETAIL_NOT_VERIFIED",
            "state_before": row.get("state_before") if row.get("state_before") in STATES else None,
            "state_after": row.get("state_after") if row.get("state_after") in STATES else None,
            **aliases, "correlation": "PRESENT" if any(aliases.values()) else "NOT_VERIFIED"}


def diagnostic_report(preflight, observed=None, checked_at=None):
    first_check = next((row["code"] for row in preflight["checks"]
                        if row["status"] in {"FAIL", "BLOCKED"}), None)
    if any(row["code"] == "ROUTING_PROVIDER" and row["status"] == "BLOCKED" for row in preflight["checks"]):
        first_check = "ROUTING_PROVIDER"
    if preflight["status"] == "NOT_VERIFIED" and first_check is None:
        first_check = next(row["code"] for row in preflight["checks"] if row["status"] != "PASS")
    events = [{"timestamp": checked_at or utc_now(), "phase": "PREFLIGHT", "component": "staging",
               "result": preflight["status"], "code": first_check or "PREFLIGHT_PASS",
               "operation": None, "http_status": None, "state_before": None, "state_after": None,
               **dict.fromkeys(IDENTITIES), "correlation": "NOT_APPLICABLE"}]
    source_status = "NOT_VERIFIED"
    if preflight["status"] == "PASS" and observed is not None:
        secret = secrets.token_bytes(32)
        try:
            captured = []
            with observed.open(encoding="utf-8") as lines:
                for line in lines:
                    if len(line) > 16000 or len(captured) >= 1000:
                        raise ValueError
                    if line.strip():
                        row = parse_boundary(line) if not line.lstrip().startswith("{") else parse(line)
                        captured.append(sanitized_event(row, secret))
            # One selected intent per attempt. Missing identities stay explicitly unknown.
            if len({event["payment_intent_id"] for _, event in captured if event["payment_intent_id"]}) > 1:
                raise ValueError
            events.extend(event for _, event in sorted(captured, key=lambda pair: pair[0]))
            source_status = "OPERATOR_SELECTED" if captured else "NOT_VERIFIED"
        except (ValueError, KeyError, TypeError, IndexError, OSError, OverflowError):
            source_status = "INVALID"
    first = next((row for row in events if row["result"] != "PASS"), None)
    return {"schema_version": 1, "candidate_id": preflight["candidate_id"], "diagnostic_run_id": str(uuid4()),
            "observations": source_status, "events": events,
            "unobserved_phases": [phase for phase in PHASES if all(e["phase"] != phase for e in events)],
            "first_observed_boundary": {"phase": first["phase"], "code": first["code"]} if first else None,
            "provider_calls_by_reporter": 0}
