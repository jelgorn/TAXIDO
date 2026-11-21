"""B-only closed ingress checks. Auth writes only; never submits a quote or payment intent."""
import argparse
import datetime as dt
import hashlib
import http.client
from http.cookies import SimpleCookie
import json
from pathlib import Path
import re
import ssl
import sys
import uuid


class CheckFailed(Exception):
    pass


class Transport:
    def __init__(self, origin):
        if not re.fullmatch(r"https://[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com", origin):
            raise ValueError("Approved fresh Quick Tunnel HTTPS origin required")
        self.origin = origin
        self.hostname = origin.removeprefix("https://")
        self.context = ssl.create_default_context()
        self.certificate_sha256 = None

    def __call__(self, method, path, expected, headers=None, body=None, private=False):
        # A failed CSRF check must never accidentally create a quote or a financial operation.
        if method not in ("GET", "POST") or (method == "POST" and path not in (
                "/api/v1/web/auth/login", "/api/v1/web/auth/logout", "/api/v1/auth/login")):
            raise ValueError("Preflight permits authentication POSTs only")
        if private and not path.startswith(("/api/v1/auth/", "/api/v1/quotes/")):
            raise ValueError("Private preflight path is not a read/authentication endpoint")
        connection = (http.client.HTTPConnection("127.0.0.1", 8081, timeout=8) if private else
                      http.client.HTTPSConnection(self.hostname, timeout=8, context=self.context))
        try:
            request_headers = dict(headers or {})
            if body is not None:
                request_headers["Content-Type"] = "application/json"
            connection.connect()
            if not private:
                self.certificate_sha256 = hashlib.sha256(connection.sock.getpeercert(binary_form=True)).hexdigest()
            connection.request(method, path, json.dumps(body) if body is not None else None, request_headers)
            response = connection.getresponse()
            data = response.read(1048577)
            if len(data) > 1048576 or response.status != expected:
                raise RuntimeError("Closed ingress contract failed")
            return response.headers, data
        finally:
            connection.close()


def cookies(headers):
    jar = SimpleCookie()
    for value in headers.get_all("Set-Cookie", []):
        jar.load(value)
    return jar


def verify(session, identities, request):
    quote = str(uuid.UUID(session["ownershipQuoteId"]))
    origin = session["publicOrigin"]
    checks = []

    def call(method, path, expected, headers=None, body=None, private=False, name=None):
        try:
            result = request(method, path, expected, headers, body, private)
        except Exception:
            raise CheckFailed(name or "authentication/read contract") from None
        if name:
            checks.append({"check": name, "status": expected})
        return result

    def value(*args, **kwargs):
        return json.loads(call(*args, **kwargs)[1])

    api = "/api/v1"
    header, raw = call("GET", api + "/web/auth/csrf", 200, name="active public HTTPS")
    metadata = json.loads(raw)
    csrf_name, csrf_header = metadata["cookieName"], metadata["headerName"]
    initial = cookies(header)
    csrf_cookie = initial[csrf_name]
    if not csrf_cookie["secure"] or csrf_cookie["samesite"].lower() not in ("lax", "strict"):
        raise RuntimeError("Insecure CSRF cookie")
    origin_headers = {"Origin": origin, "Cookie": f"{csrf_name}={csrf_cookie.value}"}
    login = {"email": session["customerEmail"], "password": identities[session["customerEmail"]]}
    call("GET", api + "/web/auth/me", 401, name="anonymous session denied")
    call("POST", api + "/web/auth/login", 403, origin_headers, login, name="missing CSRF denied")
    call("POST", api + "/web/auth/login", 403,
         {**origin_headers, csrf_header: csrf_cookie.value, "Origin": "https://foreign.invalid"}, login, name="foreign Origin denied")
    response, _ = call("POST", api + "/web/auth/login", 204,
                       {**origin_headers, csrf_header: csrf_cookie.value}, login, name="Customer login")
    authenticated = [cookie for cookie in cookies(response).values() if cookie.value and cookie["httponly"]]
    if not authenticated or any(not c["secure"] or c["samesite"].lower() not in ("lax", "strict") for c in authenticated):
        raise RuntimeError("Insecure Customer session cookie")
    owned_headers = {"Cookie": "; ".join(f"{c.key}={c.value}" for c in authenticated)}
    customer = value("GET", api + "/web/auth/me", 200, owned_headers, name="owned Customer identity")
    if customer["email"] != session["customerEmail"] or "CUSTOMER" not in customer["roles"]:
        raise RuntimeError("Customer identity mismatch")
    methods = value("GET", api + "/payments/methods", 200, owned_headers, name="checkout hard closed")
    if methods.get("card") is not False or methods.get("cash") is not False or methods.get("provider") != "GOPAY":
        raise RuntimeError("Checkout is not closed")
    # Ownership uses an existing immutable quote, including an expired historical quote.
    owned = value("GET", api + "/quotes/" + quote, 200, owned_headers, name="existing quote owner read")
    if owned["quoteId"] != quote or owned["ownerAccountId"] != customer["accountId"]:
        raise RuntimeError("Existing quote ownership mismatch")
    driver_login = {"email": session["driverEmail"], "password": identities[session["driverEmail"]]}
    driver = value("POST", api + "/auth/login", 200, body=driver_login, private=True)
    driver_headers = {"Authorization": "Bearer " + driver["accessToken"]}
    me = value("GET", api + "/auth/me", 200, driver_headers, private=True)
    if me["accountId"] == customer["accountId"] or not {"CUSTOMER", "DRIVER"}.issubset(me["roles"]):
        raise RuntimeError("Separate cross-owner Driver/Customer identity required")
    call("GET", api + "/quotes/" + quote, 404, driver_headers, private=True, name="cross-owner quote denied")
    for path in (api + "/admin/payments/gopay/backlog", api + "/drivers/me", api + "/auth/register",
                 api + "/auth/verification/resend", "/actuator/health", "/metrics", "/debug/pprof",
                 "/v3/api-docs", "/api/v1/messages", "/route/v1/driving/1,2;3,4", "/table/v1/driving/1,2;3,4", "/postgresql"):
        call("GET", path, 404, owned_headers, name="private route " + path)
    callback = api + "/payments/gopay/notifications"
    call("GET", callback, 400, name="callback missing id denied")
    call("GET", callback + "?id=1&id=2", 400, name="callback duplicate id denied")
    call("GET", callback + "?id=9223372036854775807", 200, name="unknown callback id accepted without financial target")
    returned, _ = call("GET", "/platba/navrat?id=1&parent_id=2&state=PAID", 307, name="return URL strips query")
    if returned.get("Location") != "/jazda/potvrdenie":
        raise RuntimeError("Return query was not discarded")
    call("GET", "/jazda/potvrdenie", 200, name="confirmation route")
    call("POST", api + "/web/auth/logout", 403, {**owned_headers, "Origin": origin}, name="authenticated mutation CSRF enforced")
    fresh, raw = call("GET", api + "/web/auth/csrf", 200, owned_headers)
    metadata = json.loads(raw)
    refreshed = cookies(fresh)
    if metadata["cookieName"] not in refreshed:
        raise RuntimeError("Authenticated CSRF token unavailable")
    token = refreshed[metadata["cookieName"]]
    logout_headers = {**owned_headers, "Origin": origin, metadata["headerName"]: token.value}
    logout_headers["Cookie"] += f"; {token.key}={token.value}"
    call("POST", api + "/web/auth/logout", 204, logout_headers, name="authenticated CSRF accepted")
    return {"status": "PASS_B_CLOSED_INGRESS", "origin": origin, "checkedUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
            "checks": checks, "quoteCreated": False, "intentCreated": False, "financialPostSent": False,
            "assumesEmptyFinancialDatabase": False, "callbackProvenance": "NOT_VERIFIED"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-directory", required=True)
    args = parser.parse_args()
    try:
        directory = Path(args.run_directory)
        session = json.loads((directory / "runtime.json").read_text(encoding="utf-8-sig"))
        if session["scenario"] != "B" or (directory / "checkout.closed").read_text().strip() != "CLOSED":
            raise ValueError("Closed B session required")
        identities = json.loads(Path(session["identitiesFile"]).read_text(encoding="utf-8-sig"))
        transport = Transport(session["publicOrigin"])
        report = verify(session, identities, transport)
        report["tls"] = "PLATFORM_CERTIFICATE_VALIDATION"
        report["certificateSha256"] = transport.certificate_sha256
        print(json.dumps(report))
    except CheckFailed as failure:
        print("B_CLOSED_INGRESS_CHECK_FAILED: " + str(failure), file=sys.stderr)
        sys.exit(1)
    except Exception:
        print("B_CLOSED_INGRESS_BLOCKED_NO_QUOTE_OR_FINANCIAL_SUBMISSION", file=sys.stderr)
        sys.exit(1)
