"""Offline B proposal validation. No runtime launch, quote, provider request or activation."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
from urllib.parse import parse_qs, urlsplit
import zipfile


def validate_properties(state):
    p = state["proposedProperties"]
    expected = {
        "spring.profiles.active": "staging", "server.address": "127.0.0.1", "server.port": 8081,
        "spring.datasource.username": "taxido_app", "spring.flyway.enabled": False, "spring.jpa.hibernate.ddl-auto": "validate",
        "taxido.payments.gopay.environment": "SANDBOX", "taxido.payments.gopay.production-approved": False,
        "taxido.payments.gopay.enabled": True, "taxido.payments.gopay.worker-enabled": True,
        "taxido.payments.gopay.checkout-enabled": True, "taxido.payments.gopay.scenario-a-journal": "",
        "taxido.payments.gopay.approved-quote-id": "", "taxido.payments.demo.enabled": False, "taxido.earnings.demo.enabled": False,
        "taxido.identity.web.development-http": False, "taxido.identity.google.enabled": False,
        "taxido.pricing.quote-ttl": "PT5M", "taxido.pricing.routing.provider": "OSRM", "taxido.pricing.osrm.enabled": True,
        "taxido.pricing.osrm.base-url": "http://127.0.0.1:15000", "taxido.pricing.osrm.allowed-addresses": "127.0.0.1", "taxido.pricing.osrm.allow-loopback": True,
        "taxido.pricing.google-routes.api-key": "", "taxido.pricing.google-routes.isolated-test": False,
        "taxido.dispatch.automatic.enabled": True, "taxido.dispatch.automatic.provider": "OSRM", "taxido.dispatch.automatic.worker-enabled": True,
        "taxido.dispatch.automatic.api-key": "", "taxido.dispatch.automatic.isolated-test": False,
        "taxido.dispatch.automatic.osrm.base-url": "http://127.0.0.1:15000", "taxido.dispatch.automatic.osrm.allowed-addresses": "127.0.0.1", "taxido.dispatch.automatic.osrm.allow-loopback": True,
        "taxido.dispatch.offers.enabled": True, "taxido.dispatch.offers.worker-enabled": True,
        "taxido.bookings.search.enabled": True, "taxido.bookings.search.worker-enabled": True, "taxido.bookings.search.timeout": "PT3M",
        "taxido.dispatch.automatic.response-window": "PT15S", "taxido.dispatch.automatic.lease-duration": "PT8S",
        "taxido.drivers.location.freshness": "PT30S", "taxido.drivers.location.min-interval": "PT2S",
        "taxido.drivers.location.future-skew": "PT2S", "taxido.drivers.location.max-accuracy-meters": 100,
    }
    checks = {key: p.get(key) == value for key, value in expected.items()}
    uri = urlsplit(p.get("spring.datasource.url", "").removeprefix("jdbc:"))
    query = parse_qs(uri.query)
    checks["PRESERVED_VERIFY_FULL_DB"] = (uri.scheme == "postgresql" and uri.netloc == "localhost:18543"
        and uri.path == "/taxido_gopay_f6b9cea1_local" and query.get("sslmode") == ["verify-full"]
        and query.get("sslrootcert") == ["C:/Temp/taxido-gopay-sandbox-f6b9cea152014bf6b0eb63ec8a131b11/cert.pem"]
        and set(query) == {"sslmode", "sslrootcert"})
    journal = p.get("taxido.payments.gopay.scenario-b-journal", "")
    checks["NEW_PRIVATE_B_JOURNAL"] = bool(re.fullmatch(r"C:/Temp/taxido-gopay05b-[a-f0-9]{32}/scenario-b-intent\.json", journal))
    checks["NOT_ACTIVATED"] = state.get("financialSession") is False and state.get("workerEnabled") is False and state.get("checkoutEnabled") is False and state.get("publicOrigin") is None
    checks["NO_FINANCIAL_APPROVAL_IMPLIED"] = state.get("financialScenarioBApproved") is False and state.get("preCaptureVoidCleanupApproved") is False and state.get("paidDisposition") == "RETAIN_NO_AUTO_REFUND"
    return checks


def validate_archive(path, expected_sha):
    jar = Path(path)
    if hashlib.sha256(jar.read_bytes()).hexdigest().lower() != expected_sha.lower():
        return False
    with zipfile.ZipFile(jar) as archive:
        names = archive.namelist()
    versions = sorted(int(match[1]) for name in names if (match := re.fullmatch(r"BOOT-INF/classes/db/migration/V(\d+)__[^/]+\.sql", name)))
    return (versions == list(range(1, 41)) and
        "BOOT-INF/classes/eu/taxido/backend/payments/infrastructure/GoPayPaymentGateway.class" in names and
        "BOOT-INF/classes/eu/taxido/backend/dispatch/infrastructure/OsrmTableEtaProvider.class" in names and
        not any(name.startswith("BOOT-INF/classes/") and any(marker in name for marker in ("GoPayTestConfiguration", "GoPayBReadinessIT", "TestConfiguration")) for name in names))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", required=True)
    args = parser.parse_args()
    try:
        state = json.loads(Path(args.manifest).read_text(encoding="utf-8-sig"))
        checks = validate_properties(state)
        checks["PRODUCTION_ARCHIVE_V1_V40_NO_TEST_PROVIDER"] = validate_archive(state["backendJar"], state["backendJarSha256"])
        passed = all(checks.values())
        print(json.dumps({"status": "PASS_B_PREPARATION_STRUCTURE_PENDING_APPROVALS" if passed else "BLOCKED_B_PREPARATION_STRUCTURE",
                          "activation": "BLOCKED_PENDING_OWNER_APPROVAL", "checks": checks,
                          "pendingApprovals": state["pendingApprovals"], "providerTransport": "NOT_RUN", "quoteCreated": False}))
        sys.exit(0 if passed else 1)
    except Exception:
        print("BLOCKED_B_PREPARATION_STRUCTURE", file=sys.stderr)
        sys.exit(1)
