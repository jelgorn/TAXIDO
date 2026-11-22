"""Provision isolated test identities and tariff, then exercise the closed local Scenario A stack."""
import argparse
import datetime as dt
from decimal import Decimal
import http.client
from http.cookies import SimpleCookie
import json
from pathlib import Path
import re
import secrets
import socket
import ssl
import subprocess
import sys
import time
import uuid

from preflight_gopay04a import DB, DB_RUN, ROOT, RUN, read_pairs, validate

CONTAINER = DB_RUN.name
HOST = "sandbox.taxido.eu"
API = "/api/v1"
TARIFF_API = API + "/admin/pricing/tariffs"
CUSTOMER = "customer04a@example.test"
ADMIN = "admin04a@example.test"


class Edge(http.client.HTTPSConnection):
    def __init__(self):
        super().__init__(HOST, 8180, timeout=8, context=ssl.create_default_context(cafile=RUN / "edge-local.pem"))

    def connect(self):
        conn = socket.create_connection(("127.0.0.1", 8180), self.timeout)
        self.sock = self._context.wrap_socket(conn, server_hostname=HOST)


def request(method, path, expect, payload=None, headers=None, *, edge=False, port=8081):
    connection = Edge() if edge else http.client.HTTPConnection("127.0.0.1", port, timeout=8)
    hdrs = dict(headers or {})
    if edge:
        hdrs["Host"] = "gopay-tunnel.internal"
    if payload is not None:
        hdrs["Content-Type"] = "application/json"
    try:
        connection.request(method, path, json.dumps(payload).encode() if payload is not None else None, hdrs)
        response = connection.getresponse()
        body = response.read(1048577)
        if len(body) > 1048576 or response.status != expect:
            raise RuntimeError(f"{method} {path.split('?')[0]} returned {response.status}, expected {expect}")
        return response.headers, body
    finally:
        connection.close()


def get_json(method, path, expect, payload=None, headers=None, **kwargs):
    return json.loads(request(method, path, expect, payload, headers, **kwargs)[1])


def sql(statement, username="bootstrap", password=None):
    args = ["docker", "exec", "-i", CONTAINER]
    if password is None:
        args += ["psql", "-U", username, "-d", DB]
    else:
        args += ["sh", "-c", 'IFS= read -r PGPASSWORD; export PGPASSWORD; exec psql "$1" -X -qAt -v ON_ERROR_STOP=1',
                 "sh", f"host=localhost dbname={DB} user={username} sslmode=verify-full sslrootcert=/tls/cert.pem"]
        statement = password + "\n" + statement
    if password is None:
        args += ["-X", "-qAt", "-v", "ON_ERROR_STOP=1"]
    result = subprocess.run(args, input=statement, text=True, capture_output=True, timeout=10)
    if result.returncode:
        raise RuntimeError("Isolated database audit or provisioning failed")
    return result.stdout.strip()


def bootstrap_admin():
    role = "taxido_04a_provisioner_" + secrets.token_hex(8)
    password = secrets.token_urlsafe(32)
    sql(f"BEGIN; CREATE ROLE {role} LOGIN PASSWORD '{password}' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;"
        f" GRANT taxido_admin_provisioner TO {role} WITH ADMIN FALSE; COMMIT;")
    try:
        value = sql(f"SELECT taxido.bootstrap_initial_admin('{ADMIN}');", role, password)
        return uuid.UUID(value)
    finally:
        sql(f"DROP ROLE {role};")


def register(email, password):
    request("POST", API + "/auth/register", 202, {"email": email, "password": password})
    until = time.monotonic() + 20
    while time.monotonic() < until:
        messages = get_json("GET", "/api/v1/messages", 200, port=18035)["messages"]
        for message in messages:
            if email in {person["Address"] for person in message["To"]}:
                mid = message["ID"]
                if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", mid):
                    raise RuntimeError("Invalid isolated mailbox message identifier")
                content = get_json("GET", "/api/v1/message/" + mid, 200, port=18035)["Text"]
                match = re.search(r"(?m)^([0-9]{6})\r?$", content)
                if match:
                    request("POST", API + "/auth/verify-email", 204, {"email": email, "code": match[1]})
                    return
        time.sleep(.2)
    raise RuntimeError("Isolated verification mail did not arrive")


def login(email, password):
    return {"Authorization": "Bearer " + get_json("POST", API + "/auth/login", 200,
                                                   {"email": email, "password": password})["accessToken"]}


def audit():
    return json.loads(sql("""BEGIN READ ONLY;
    SELECT json_build_object(
      'accounts',(SELECT count(*) FROM taxido.identity_account),
      'admins',(SELECT count(*) FROM taxido.identity_account_role WHERE role='ADMIN'),
      'localAdminAudits',(SELECT count(*) FROM taxido.identity_role_grant_audit WHERE role='ADMIN' AND source='LOCAL_BOOTSTRAP'),
      'temporaryProvisioners',(SELECT count(*) FROM pg_roles WHERE rolname LIKE 'taxido_04a_provisioner_%'),
      'tariffs',(SELECT count(*) FROM taxido.pricing_tariff_version),
      'quotes',(SELECT count(*) FROM taxido.pricing_quote),
      'intents',(SELECT count(*) FROM taxido.payment_intent),
      'payments',(SELECT count(*) FROM taxido.gopay_payment),
      'operations',(SELECT count(*) FROM taxido.gopay_operation),
      'notifications',(SELECT count(*) FROM taxido.gopay_notification),
      'bookings',(SELECT count(*) FROM taxido.booking)
    ); ROLLBACK;"""))


def no_financial_records(snapshot):
    if any(snapshot[k] != 0 for k in ("intents", "payments", "operations", "notifications", "bookings")):
        raise RuntimeError("Unexpected financial or booking state in preserved preparation database")


def browser_checks(password):
    origin = "https://" + HOST
    cookie_header, body = request("GET", API + "/web/auth/csrf", 200, edge=True)
    metadata = json.loads(body)
    cookies = SimpleCookie()
    for c in cookie_header.get_all("Set-Cookie", []):
        cookies.load(c)
    name = metadata["cookieName"]
    if not cookies[name]["secure"]:
        raise RuntimeError("CSRF cookie is missing Secure")
    csrf = metadata["headerName"]
    login_body = {"email": CUSTOMER, "password": password}
    headers = {"Origin": origin, "Cookie": f"{name}={cookies[name].value}"}
    request("POST", API + "/web/auth/login", 403, login_body, headers, edge=True)
    headers[csrf] = cookies[name].value
    request("POST", API + "/web/auth/login", 403, login_body, {**headers, "Origin": "https://cross-origin.invalid"}, edge=True)
    session_headers, _ = request("POST", API + "/web/auth/login", 204, login_body, headers, edge=True)
    session = SimpleCookie()
    for c in session_headers.get_all("Set-Cookie", []):
        session.load(c)
    auth_cookies = [c for c in session.values() if c.value and c["httponly"]]
    if not auth_cookies or not all(c["secure"] for c in auth_cookies):
        raise RuntimeError("Browser session cookies are missing Secure or HttpOnly")
    account = get_json("GET", API + "/web/auth/me", 200,
                       headers={"Cookie": "; ".join(f"{c.key}={c.value}" for c in auth_cookies)}, edge=True)
    if account["email"] != CUSTOMER or "CUSTOMER" not in account["roles"]:
        raise RuntimeError("Unexpected browser session identity")
    for path in (API + "/admin/payments/gopay/backlog", API + "/drivers/me", API + "/auth/register", "/actuator/health"):
        request("GET", path, 404, edge=True)
    callback = API + "/payments/gopay/notifications"
    request("POST", callback, 405, edge=True)
    request("GET", callback + "?id=1&id=2", 400, edge=True)
    request("GET", callback + "?id=1", 503, edge=True)
    request("POST", API + "/payment-intents", 503, edge=True)
    result, _ = request("GET", "/platba/navrat?id=1&parent_id=2", 307, edge=True)
    if result["Location"] != "/jazda/potvrdenie":
        raise RuntimeError("Return URL leaked provider parameters or selected an unexpected destination")
    request("GET", result["Location"], 200, edge=True)


def quote(customer, admin):
    request("GET", API + "/quotes/" + str(uuid.uuid4()), 401)
    route = json.loads((ROOT / "backend/config/gopay-04a-route.draft.json").read_text())
    value = get_json("POST", API + "/quotes", 201, route, customer, edge=True)
    qid = str(uuid.UUID(value["quoteId"]))
    owned = get_json("GET", API + "/quotes/" + qid, 200, headers=customer)
    request("GET", API + "/quotes/" + qid, 404, headers=admin)
    created, expires = (dt.datetime.fromisoformat(value[k]) for k in ("createdAt", "expiresAt"))
    fare = Decimal(str(value["breakdown"]["grossTotal"]))
    if (owned != value or value["currency"] != "EUR" or not fare.is_finite() or fare <= 0
            or value["route"]["distanceMeters"] != 1376.2 or value["route"]["durationSeconds"] != 217.7
            or not value["route"]["provider"].startswith("osrm_") or value["tariff"]["versionNumber"] != 2026111501
            or expires - created != dt.timedelta(minutes=5)):
        raise RuntimeError("Unexpected authoritative quote or TTL")
    return {"quoteId": qid, "amountEur": format(fare, ".2f"), "currency": value["currency"],
            "createdAt": value["createdAt"], "expiresAt": value["expiresAt"],
            "distanceMeters": value["route"]["distanceMeters"], "durationSeconds": value["route"]["durationSeconds"],
            "tariffVersion": value["tariff"]["versionNumber"], "tariffId": value["tariff"]["id"]}


def run(quote_only):
    if not all(validate(read_pairs(RUN / "backend.env")).values()):
        raise RuntimeError("Closed environment validation failed")
    if not (RUN / "checkout.closed").is_file() or json.loads((RUN / "runtime.json").read_text())["publicOrigin"] is not None:
        raise RuntimeError("Local checkout or public tunnel boundary failed")
    snapshot = audit()
    no_financial_records(snapshot)
    credentials = RUN / "test-identities.json"
    if quote_only:
        passwords = json.loads(credentials.read_text())
    else:
        if credentials.exists() or any(snapshot[k] != 0 for k in ("accounts", "admins", "tariffs", "temporaryProvisioners")):
            raise RuntimeError("Expected an unprovisioned database. Existing identities and tariff were retained.")
        tariff = json.loads((ROOT / "backend/config/gopay-04a-tariff.draft.json").read_text())
        if (tariff != {"versionNumber": 2026111501, "regionCode": "BRATISLAVA", "serviceType": "TAXI",
                      "vehicleCategory": "ECONOMY", "currency": "EUR", "perKmNet": 1, "outsidePerKmNet": 1,
                      "minimumNet": 2, "vatPercent": 0, "validFrom": "2026-11-15T00:00:00Z",
                      "validUntil": "2026-11-16T00:00:00Z"}):
            raise RuntimeError("Tariff differs from owner approval")
        now = dt.datetime.now(dt.timezone.utc)
        if not dt.datetime.fromisoformat(tariff["validFrom"]) <= now < dt.datetime.fromisoformat(tariff["validUntil"]) - dt.timedelta(minutes=5):
            raise RuntimeError("Approved tariff interval needs a new owner-approved validity window")
        passwords = {email: secrets.token_urlsafe(30) for email in (CUSTOMER, ADMIN)}
        with credentials.open("x", encoding="utf-8") as out:
            json.dump(passwords, out)
        for email, password in passwords.items():
            register(email, password)
        bootstrap_admin()
    customer, admin = (login(email, passwords[email]) for email in (CUSTOMER, ADMIN))
    if not quote_only:
        me = get_json("GET", API + "/auth/me", 200, headers=admin)
        if "ADMIN" not in me["roles"]:
            raise RuntimeError("New isolated admin role is missing")
        request("POST", TARIFF_API, 403, tariff, customer)
        request("POST", API + "/customers/me", 201,
                {"firstName": "Scenario", "lastName": "Customer", "phoneNumber": "+12025550104"}, customer)
        draft = get_json("POST", TARIFF_API, 201, tariff, admin)
        tariff_id = str(uuid.UUID(draft["id"]))
        active = get_json("POST", f"{TARIFF_API}/{tariff_id}/activate", 200, headers=admin)
        if active["status"] != "ACTIVE" or not all(active[k] == v for k, v in tariff.items()):
            raise RuntimeError("Activated tariff differs from approved values")
        browser_checks(passwords[CUSTOMER])
        caps = get_json("GET", API + "/payments/methods", 200, headers=customer, edge=True)
        if caps.get("card") is not False or caps.get("cash") is not False:
            raise RuntimeError("Checkout capability must remain off")
    result = quote(customer, admin)
    final = audit()
    no_financial_records(final)
    if final["accounts"] != 2 or final["admins"] != 1 or final["localAdminAudits"] != 1 or final["temporaryProvisioners"] != 0 or final["tariffs"] != 1:
        raise RuntimeError("Unexpected isolated database identity or tariff count")
    return {"status": "PASS_AUTHENTICATED_LOCAL_QUOTE" if quote_only else "PASS_CLOSED_LOCAL_REHEARSAL",
            "quote": result, "database": final, "tariff": active if not quote_only else None,
            "verifiedTestIdentities": ["CUSTOMER", "ADMIN"],
            "ingress": ["local TLS", "customer login", "CSRF denied and accepted", "secure session cookies",
                        "private paths denied", "callback validation", "return query stripped", "new checkout denied"] if not quote_only else [],
            "quoteOwnership": "PASS", "providerTransport": "OFF", "checkout": "OFF", "realScenarioA": "NOT_RUN"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--quote-only", action="store_true")
    args = parser.parse_args()
    try:
        print(json.dumps(run(args.quote_only), indent=2))
    except RuntimeError as exc:
        print(str(exc), file=sys.stderr)
        sys.exit(1)
    except Exception as exc:
        print("Local Scenario A rehearsal failed: " + type(exc).__name__, file=sys.stderr)
        sys.exit(1)
