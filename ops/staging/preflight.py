"""Offline staging configuration checks. Never starts the app or contacts a provider.

Only --check-db opens a connection, using psql and a read-only SQL transaction.
Output contains fixed check codes, never input values, paths or exception text.
"""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from urllib.parse import parse_qs, urlsplit
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent


class InvalidConfig(Exception):
    pass


def read_pairs(path, android=False):
    """Deliberately restricted env/properties subset shared with the runbook.

    Android's Java Properties escaping is supported for colon/backslash only;
    reject continuation/Unicode escapes rather than misread a credential.
    """
    result = {}
    for line in Path(path).read_text(encoding="utf-8-sig").splitlines():
        line = line.strip()
        if not line or line.startswith(("#", "!")):
            continue
        key, sep, value = line.partition("=")
        key, value = key.strip(), value.strip()
        pattern = r"[A-Za-z0-9_.-]+" if android else r"[A-Z][A-Z0-9_]*"
        if not sep or not re.fullmatch(pattern, key) or key in result:
            raise InvalidConfig()
        if any(ord(c) < 32 for c in value) or value.startswith(("'", '"')) or "${" in value:
            raise InvalidConfig()
        if android:
            value = value.replace("\\:", ":").replace("\\\\", "\\")
            if "\\" in value and key != "sdk.dir":
                raise InvalidConfig()
        result[key] = value
    return result


def https_origin(value):
    try:
        u = urlsplit(value)
        return (u.scheme == "https" and bool(u.hostname) and "." in u.hostname
                and u.hostname not in {"localhost", "127.0.0.1"} and not u.hostname.endswith(".invalid")
                and not u.username and not u.password and u.path in {"", "/"}
                and not u.query and not u.fragment and u.port in {None, 443})
    except ValueError:
        return False


def decoded_size(value, urlsafe=False):
    try:
        if urlsafe and not re.fullmatch(r"[A-Za-z0-9_-]+={0,2}", value):
            return 0
        return len(base64.b64decode(value + "=" * (-len(value) % 4),
                                   altchars=b"-_" if urlsafe else None, validate=True))
    except (ValueError, base64.binascii.Error):
        return 0


def coverage_valid(path):
    file = Path(path)
    if file.stat().st_size > 262144:
        return False
    value = json.loads(file.read_text(encoding="utf-8"))
    if set(value) != {"approvalReference", "cells"} or not re.fullmatch(r"[A-Za-z0-9_./-]{1,160}", value["approvalReference"]):
        return False
    cells = value["cells"]
    if not isinstance(cells, list) or not 1 <= len(cells) <= 128:
        return False
    for c in cells:
        if set(c) != {"regionCode", "municipalityCode", "minLatitude", "maxLatitude", "minLongitude", "maxLongitude"}:
            return False
        if not all(re.fullmatch(r"[A-Z0-9_-]{1,32}", c[k]) for k in ("regionCode", "municipalityCode")):
            return False
        if not (-90 <= c["minLatitude"] < c["maxLatitude"] <= 90 and -180 <= c["minLongitude"] < c["maxLongitude"] <= 180):
            return False
    return not any(a["minLatitude"] < b["maxLatitude"] and a["maxLatitude"] > b["minLatitude"]
                   and a["minLongitude"] < b["maxLongitude"] and a["maxLongitude"] > b["minLongitude"]
                   for i, a in enumerate(cells) for b in cells[i + 1:])


def jdbc_parts(value):
    u = urlsplit(value.removeprefix("jdbc:"))
    q = parse_qs(u.query, strict_parsing=True)
    if (not value.startswith("jdbc:postgresql://") or not u.hostname or u.username or u.password
            or not 1 <= (u.port or 5432) <= 65535
            or u.fragment or not re.fullmatch(r"/[a-z][a-z0-9_]*staging[a-z0-9_]*", u.path)
            or set(q) != {"sslmode", "sslrootcert"} or q["sslmode"] != ["verify-full"]
            or len(q["sslrootcert"]) != 1 or not Path(q["sslrootcert"][0]).is_file()):
        raise InvalidConfig()
    return u, q


def private_external_file(path):
    file = Path(path).resolve()
    return (file.is_file() and not any(parent.samefile(ROOT) for parent in file.parents)
            and (os.name == "nt" or file.stat().st_mode & 0o077 == 0))


def validate(env, android=None, allow_live=False, jar=None):
    checks = []

    def check(code, predicate):
        try:
            ok = bool(predicate())
        except (ValueError, TypeError, KeyError, OSError, InvalidConfig, AttributeError):
            ok = False
        checks.append({"code": code, "status": "PASS" if ok else "BLOCKED"})

    contract = read_pairs(HERE / "backend.env.example")
    check("ENV_CONTRACT", lambda: set(env) == set(contract))
    check("STAGING_PROFILE", lambda: env["SPRING_PROFILES_ACTIVE"] == "staging")
    check("NO_UNREVIEWED_PROCESS_OVERRIDES", lambda: not any(
        k.startswith(("TAXIDO_", "SPRING_", "GOOGLE_")) and v and env.get(k) != v
        or k in {"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"} and v
        for k, v in os.environ.items()))
    check("EXTERNAL_CONFIG", lambda: env["SPRING_CONFIG_ADDITIONAL_LOCATION"].startswith("file:")
          and Path(env["SPRING_CONFIG_ADDITIONAL_LOCATION"][5:]).read_bytes() == (HERE / "application-staging.properties").read_bytes())
    check("DB_TLS_AND_STAGING_NAME", lambda: jdbc_parts(env["TAXIDO_DB_URL"]))
    check("DB_RUNTIME_SECRET", lambda: len(env["TAXIDO_DB_APP_PASSWORD"]) >= 24)
    check("VERIFICATION_HMAC", lambda: decoded_size(env["TAXIDO_VERIFICATION_HMAC_SECRET"], True) >= 32)
    # Freeze the reviewed two-driver smoke envelope, including zero transport retries.
    mutable = {"TAXIDO_DB_URL", "TAXIDO_DB_APP_PASSWORD", "TAXIDO_VERIFICATION_HMAC_SECRET",
               "TAXIDO_IDENTITY_MAIL_FROM", "TAXIDO_SMTP_HOST", "TAXIDO_SMTP_USERNAME", "TAXIDO_SMTP_PASSWORD",
               "TAXIDO_GOOGLE_ROUTES_API_KEY", "TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE",
               "TAXIDO_DISPATCH_AUTOMATIC_APIKEY", "TAXIDO_PUSH_PROJECT_ID", "TAXIDO_PUSH_ENCRYPTION_KEY",
               "GOOGLE_APPLICATION_CREDENTIALS", "SPRING_CONFIG_ADDITIONAL_LOCATION", "TAXIDO_ROUTING_PROVIDER",
               "TAXIDO_GOPAY_SANDBOX_GOID", "TAXIDO_GOPAY_SANDBOX_CLIENT_ID", "TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET",
               "TAXIDO_GOPAY_RETURN_URL", "TAXIDO_GOPAY_NOTIFICATION_URL", "TAXIDO_GOPAY_VERIFICATION_REFERENCE"}
    flags = {k for k, v in contract.items() if v in {"true", "false"}}
    check("STRICT_BOOLEANS", lambda: all(env[k] in {"true", "false"} for k in flags))
    check("REVIEWED_SMOKE_LIMITS", lambda: all(env[k] == v for k, v in contract.items() if k not in mutable | flags))
    check("NO_TEST_OR_OIDC_BYPASS", lambda: all(env[k] == "false" for k in (
        "TAXIDO_GOOGLE_ROUTES_ISOLATED_TEST", "TAXIDO_DISPATCH_AUTOMATIC_ISOLATEDTEST",
        "TAXIDO_OSRM_ENABLED", "TAXIDO_GOOGLE_ENABLED")))
    enabling = {"TAXIDO_IDENTITY_DELIVERY_ENABLED", "TAXIDO_DISPATCH_OFFERS_ENABLED", "TAXIDO_DISPATCH_WORKER_ENABLED",
                "TAXIDO_BOOKING_SEARCH_ENABLED", "TAXIDO_BOOKING_EXPIRATION_WORKER_ENABLED",
                "TAXIDO_DISPATCH_AUTOMATIC_ENABLED", "TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED",
                "TAXIDO_PUSH_ENABLED", "TAXIDO_PUSH_REGISTRATION_ENABLED", "TAXIDO_GOPAY_ENABLED",
                "TAXIDO_GOPAY_WORKER_ENABLED", "TAXIDO_GOPAY_CHECKOUT_ENABLED"}
    check("DEFAULT_OFF_OR_EXPLICIT_CONFIG_REVIEW", lambda: allow_live or (
        all(env[k] == "false" for k in enabling) and env["TAXIDO_ROUTING_PROVIDER"] == "DISABLED"))
    gopay = env.get("TAXIDO_GOPAY_ENABLED") == "true"
    worker = env.get("TAXIDO_GOPAY_WORKER_ENABLED") == "true"
    checkout = env.get("TAXIDO_GOPAY_CHECKOUT_ENABLED") == "true"
    check("GOPAY_SANDBOX_ONLY", lambda: env["TAXIDO_GOPAY_ENVIRONMENT"] == "SANDBOX"
          and env["TAXIDO_GOPAY_PRODUCTION_APPROVED"] == "false"
          and not any(env[k] for k in ("TAXIDO_GOPAY_PRODUCTION_GOID", "TAXIDO_GOPAY_PRODUCTION_CLIENT_ID", "TAXIDO_GOPAY_PRODUCTION_CLIENT_SECRET")))
    check("GOPAY_CREDENTIALS", lambda: not gopay or (re.fullmatch(r"[1-9][0-9]{0,17}", env["TAXIDO_GOPAY_SANDBOX_GOID"])
          and env["TAXIDO_GOPAY_SANDBOX_CLIENT_ID"] and ":" not in env["TAXIDO_GOPAY_SANDBOX_CLIENT_ID"] and env["TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET"]))
    check("GOPAY_WORKER_DEPENDENCIES", lambda: not worker or gopay)
    check("GOPAY_V3_CAPABILITY", lambda: not gopay or env["TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED"] == "true")
    check("GOPAY_CHECKOUT_GATE", lambda: not checkout or (gopay and worker
          and env["TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED"] == "true"
          and re.fullmatch(r"[A-Za-z0-9_./:-]{8,150}", env["TAXIDO_GOPAY_VERIFICATION_REFERENCE"])))
    def callbacks():
        urls = [urlsplit(env[k]) for k in ("TAXIDO_GOPAY_RETURN_URL", "TAXIDO_GOPAY_NOTIFICATION_URL")]
        return all(https_origin(u._replace(path="", query="", fragment="").geturl()) and not u.query and not u.fragment for u in urls) \
            and urls[0].netloc == urls[1].netloc and urls[1].path == "/api/v1/payments/gopay/notifications"
    check("GOPAY_CALLBACKS", lambda: not gopay or callbacks())
    check("ROUTING_PROVIDER", lambda: env["TAXIDO_ROUTING_PROVIDER"] in {"DISABLED", "GOOGLE"})
    routes = env.get("TAXIDO_ROUTING_PROVIDER") == "GOOGLE"
    matrix = env.get("TAXIDO_DISPATCH_AUTOMATIC_ENABLED") == "true"
    for name, enabled, key in (("ROUTES", routes, "TAXIDO_GOOGLE_ROUTES_API_KEY"),
                               ("MATRIX", matrix, "TAXIDO_DISPATCH_AUTOMATIC_APIKEY")):
        check(name + "_KEY", lambda enabled=enabled, key=key: not enabled or re.fullmatch(r"[A-Za-z0-9_-]{20,200}", env[key]))
    check("APPROVED_COVERAGE_FORMAT", lambda: not routes or coverage_valid(env["TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE"]))
    check("AD03_DEPENDENCIES", lambda: env["TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED"] != "true" or (
        matrix and all(env[k] == "true" for k in ("TAXIDO_DISPATCH_OFFERS_ENABLED", "TAXIDO_DISPATCH_WORKER_ENABLED",
            "TAXIDO_BOOKING_SEARCH_ENABLED", "TAXIDO_BOOKING_EXPIRATION_WORKER_ENABLED"))))
    push = any(env.get(k) == "true" for k in ("TAXIDO_PUSH_ENABLED", "TAXIDO_PUSH_REGISTRATION_ENABLED"))
    check("PUSH_REGISTRATION_BEFORE_SEND", lambda: env["TAXIDO_PUSH_ENABLED"] != "true" or env["TAXIDO_PUSH_REGISTRATION_ENABLED"] == "true")
    check("PUSH_SECRETS", lambda: not push or (re.fullmatch(r"[a-z][a-z0-9-]{4,62}", env["TAXIDO_PUSH_PROJECT_ID"])
          and decoded_size(env["TAXIDO_PUSH_ENCRYPTION_KEY"]) == 32))
    check("INDEPENDENT_KEYS", lambda: not push or base64.b64decode(env["TAXIDO_PUSH_ENCRYPTION_KEY"], validate=True)
          != base64.b64decode(env["TAXIDO_VERIFICATION_HMAC_SECRET"] + "=" * (-len(env["TAXIDO_VERIFICATION_HMAC_SECRET"]) % 4),
                              altchars=b"-_", validate=True))
    if env.get("TAXIDO_PUSH_ENABLED") == "true":
        # This checks readable ADC shape, not token minting, IAM or provider access.
        check("ADC_READABLE_SHAPE", lambda: private_external_file(env["GOOGLE_APPLICATION_CREDENTIALS"])
              and json.loads(Path(env["GOOGLE_APPLICATION_CREDENTIALS"]).read_text(encoding="utf-8"))["type"]
              in {"external_account", "service_account", "impersonated_service_account"})
    smtp = env.get("TAXIDO_IDENTITY_DELIVERY_ENABLED") == "true"
    check("SMTP_TLS_AUTH", lambda: not smtp or (env["TAXIDO_SMTP_HOST"] not in {"", "localhost", "127.0.0.1"}
          and re.fullmatch(r"[^\s@]+@[^\s@]+\.[^\s@]+", env["TAXIDO_IDENTITY_MAIL_FROM"])
          and env["TAXIDO_SMTP_USERNAME"] and env["TAXIDO_SMTP_PASSWORD"] and env["TAXIDO_SMTP_AUTH"] == "true"
          and env["TAXIDO_SMTP_STARTTLS_ENABLED"] == env["TAXIDO_SMTP_STARTTLS_REQUIRED"] == "true"
          and env["TAXIDO_SMTP_SSL_ENABLED"] == "false"))
    if android is not None:
        expected = read_pairs(HERE / "android.properties.example", android=True)
        check("ANDROID_KEYS", lambda: set(android) - {"sdk.dir"} == set(expected))
        check("ANDROID_HTTPS", lambda: https_origin(android["taxido.debug.baseUrl"]))
        check("ANDROID_ENVIRONMENT_SEPARATION", lambda: android["taxido.debug.firebase.environment"] == "staging"
              and android["taxido.release.firebase.environment"] == "production"
              and not any(v for k, v in android.items() if k.startswith("taxido.release.") and not k.endswith("environment")))
        check("ANDROID_PROVIDER_OPT_IN", lambda: allow_live or not any(v for k, v in android.items()
              if k.startswith("taxido.debug.") and k not in {"taxido.debug.baseUrl", "taxido.debug.firebase.environment"}))
        check("ANDROID_FIREBASE", lambda: not push or (
            android["taxido.debug.firebase.projectId"] == env["TAXIDO_PUSH_PROJECT_ID"]
            and re.fullmatch(r"1:[0-9]+:android:[a-f0-9]+", android["taxido.debug.firebase.appId"])
            and re.fullmatch(r"[0-9]+", android["taxido.debug.firebase.senderId"])
            and android["taxido.debug.firebase.appId"].split(":")[1] == android["taxido.debug.firebase.senderId"]
            and re.fullmatch(r"[A-Za-z0-9_-]{20,200}", android["taxido.debug.firebase.apiKey"])))
        check("ANDROID_KEY_SEPARATION", lambda: not any(
            android.get(k) and android[k] == env.get(s) for k in ("taxido.debug.navigation.apiKey", "taxido.debug.firebase.apiKey")
            for s in ("TAXIDO_GOOGLE_ROUTES_API_KEY", "TAXIDO_DISPATCH_AUTOMATIC_APIKEY")))
        check("ANDROID_NAVIGATION_KEY_FORMAT", lambda: not android["taxido.debug.navigation.apiKey"]
              or re.fullmatch(r"[A-Za-z0-9_-]{20,200}", android["taxido.debug.navigation.apiKey"]))
        check("ANDROID_CLIENT_KEY_SEPARATION", lambda: not android["taxido.debug.navigation.apiKey"]
              or android["taxido.debug.navigation.apiKey"] != android["taxido.debug.firebase.apiKey"])
    if jar:
        def libraries():
            with zipfile.ZipFile(jar) as z:
                names = z.namelist()
                return (all(any(n.startswith("BOOT-INF/lib/" + lib) for n in names) for lib in (
                    "postgresql-", "google-auth-library-oauth2-http-", "spring-boot-mail-"))
                    and len([n for n in names if n.startswith("BOOT-INF/classes/db/migration/V")]) == 26
                    and not any("DeviceFixture" in n or "D1ProviderConfiguration" in n for n in names))
        check("PACKAGED_LIBRARIES_AND_V1_V26", libraries)
    return checks


def check_database(env):
    u, q = jdbc_parts(env["TAXIDO_DB_URL"])
    child = {k: v for k, v in os.environ.items() if not k.startswith("PG")}
    child.update(PGHOST=u.hostname, PGPORT=str(u.port or 5432), PGDATABASE=u.path[1:], PGUSER="taxido_app",
                 PGPASSWORD=env["TAXIDO_DB_APP_PASSWORD"], PGSSLMODE="verify-full", PGSSLROOTCERT=q["sslrootcert"][0],
                 PGCONNECT_TIMEOUT="5", PGOPTIONS="-c default_transaction_read_only=on -c statement_timeout=5000")
    result = subprocess.run([shutil.which("psql") or "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1"],
                            input=(HERE / "runtime-check.sql").read_text(encoding="utf-8"),
                            env=child, text=True, capture_output=True, timeout=15)
    return result.returncode == 0 and result.stdout.strip() == "D2_DB_PASS"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env-file", required=True)
    parser.add_argument("--android-properties")
    parser.add_argument("--jar")
    parser.add_argument("--allow-live-config", action="store_true", help="Validate enabled configuration; makes no provider calls")
    parser.add_argument("--check-db", action="store_true", help="Read-only connection to the explicitly supplied staging DB")
    args = parser.parse_args()
    try:
        env = read_pairs(args.env_file)
        android = read_pairs(args.android_properties, True) if args.android_properties else None
        checks = validate(env, android, args.allow_live_config, args.jar)
        checks.append({"code": "PRIVATE_EXTERNAL_ENV_FILE", "status": "PASS" if private_external_file(args.env_file) else "BLOCKED"})
        if args.check_db:
            # Never connect if any offline check failed.
            ok = all(c["status"] == "PASS" for c in checks) and check_database(env)
            checks.append({"code": "DB_RUNTIME_IDENTITY_AND_GRANTS", "status": "PASS" if ok else "BLOCKED"})
        ok = all(c["status"] == "PASS" for c in checks)
        result = {"configuration": "VALID_OFFLINE" if ok else "BLOCKED", "checks": checks,
                  "provider_calls": 0, "cloud_iam": "UNVERIFIED", "tls_endpoint": "UNVERIFIED",
                  "android_artifact": "UNVERIFIED", "D2B": "BLOCKED"}
        result["filesystem_acl"] = "UNVERIFIED_WINDOWS_ACL" if os.name == "nt" else "POSIX_MODE_ONLY"
    except (OSError, ValueError, InvalidConfig, subprocess.SubprocessError, zipfile.BadZipFile):
        ok = False
        result = {"configuration": "BLOCKED", "code": "INPUT_OR_LOCAL_CHECK_FAILED", "provider_calls": 0, "D2B": "BLOCKED"}
    print(json.dumps(result, indent=2))
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(main())
