"""Closed, loopback-only Scenario A preparation. The general staging policy stays separate."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import parse_qs, urlsplit
import zipfile

from preflight import HERE, ROOT, InvalidConfig, coverage_valid, decoded_size, private_external_file, read_pairs

DB = "taxido_gopay_f6b9cea1_local"
DB_RUN = Path("C:/Temp/taxido-gopay-sandbox-f6b9cea152014bf6b0eb63ec8a131b11")
RUN = Path("C:/Temp/taxido-gopay04a-prep")
JAR = ROOT / "backend/target/taxido-backend-0.1.0-SNAPSHOT.jar"
JAR_SHA = "051d6a696e0ba75b57e0652ca42552c8a34e85bfd19c9b5bd2dadb7b726ba795"
APPROVAL = "TAXIDO-GOPAY-04A/owner-sandbox-a-2026-11-15"
CELL = {"regionCode": "BRATISLAVA", "municipalityCode": "528595", "minLatitude": 48.145,
        "maxLatitude": 48.153, "minLongitude": 17.108, "maxLongitude": 17.120}


def closed_config():
    env = read_pairs(HERE / "backend.env.example")
    env.update(read_pairs(HERE / "gopay-scenario-a.env.example"))
    env.update(TAXIDO_IDENTITY_DELIVERY_ENABLED="true",
               TAXIDO_IDENTITY_MAIL_FROM="gopay04a@example.test", TAXIDO_SMTP_HOST="127.0.0.1",
               TAXIDO_SMTP_PORT="11035", TAXIDO_SMTP_AUTH="false", TAXIDO_SMTP_STARTTLS_ENABLED="false",
               TAXIDO_SMTP_STARTTLS_REQUIRED="false", TAXIDO_GOPAY_WORKER_ENABLED="true")
    return env


def valid_db_url(value):
    url = urlsplit(value.removeprefix("jdbc:"))
    query = parse_qs(url.query, strict_parsing=True)
    cert = query.get("sslrootcert", [])
    return (value.startswith("jdbc:postgresql://") and url.netloc == "localhost:18543"
            and url.path == "/" + DB and not url.fragment and set(query) == {"sslmode", "sslrootcert"}
            and query["sslmode"] == ["verify-full"] and len(cert) == 1
            and Path(cert[0]).resolve() == (DB_RUN / "cert.pem").resolve()
            and private_external_file(cert[0]))


def valid_coverage(path):
    if Path(path).resolve() != (RUN / "coverage.json").resolve():
        return False
    return (private_external_file(path) and coverage_valid(path)
            and json.loads(Path(path).read_text(encoding="utf-8")) == {"approvalReference": APPROVAL, "cells": [CELL]})


def verified_jar():
    with JAR.open("rb") as jar:
        if hashlib.file_digest(jar, "sha256").hexdigest() != JAR_SHA:
            return False
    with zipfile.ZipFile(JAR) as jar:
        names = jar.namelist()
        versions = [int(m[1]) for name in names
                    if (m := re.fullmatch(r"BOOT-INF/classes/db/migration/V([0-9]+)__[^/]+\.sql", name))]
        return sorted(versions) == list(range(1, 41)) and not any("DeviceFixture" in n or "GoPayTestConfiguration" in n for n in names)


def validate(env):
    expected = closed_config()
    private = {"SPRING_CONFIG_ADDITIONAL_LOCATION", "TAXIDO_DB_URL", "TAXIDO_DB_APP_PASSWORD",
               "TAXIDO_VERIFICATION_HMAC_SECRET", "TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE"}
    return {
        "EXACT_CLOSED_SCENARIO_A_ENV": env.keys() == expected.keys()
        and all(env.get(k) == v for k, v in expected.items() if k not in private),
        "EXACT_STAGING_CONFIG": env["SPRING_CONFIG_ADDITIONAL_LOCATION"] == "file:" + (RUN / "application-staging.properties").as_posix()
        and (RUN / "application-staging.properties").read_bytes() == (HERE / "application-staging.properties").read_bytes(),
        "PRESERVED_DB_VERIFY_FULL_TARGET": valid_db_url(env["TAXIDO_DB_URL"]),
        "PRIVATE_RUNTIME_SECRETS": len(env["TAXIDO_DB_APP_PASSWORD"]) >= 24
        and decoded_size(env["TAXIDO_VERIFICATION_HMAC_SECRET"], True) >= 32,
        "APPROVED_GOOGLE_ROUTES_COVERAGE_ONLY": valid_coverage(env["TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE"]),
        "VERIFIED_JAR_V1_V40": verified_jar(),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env-file", required=True, type=Path)
    args = parser.parse_args()
    try:
        checks = validate(read_pairs(args.env_file))
        checks["PRIVATE_EXTERNAL_ENV_FILE"] = (args.env_file.resolve() == (RUN / "backend.env").resolve()
                                                and private_external_file(args.env_file))
    except (OSError, ValueError, TypeError, KeyError, InvalidConfig, zipfile.BadZipFile, subprocess.SubprocessError):
        checks = {"INPUT_OR_LOCAL_CHECK_FAILED": False}
    ok = all(checks.values())
    print(json.dumps({"configuration": "PASS_CLOSED_SCENARIO_A" if ok else "BLOCKED",
                      "checks": {k: "PASS" if v else "BLOCKED" for k, v in checks.items()},
                      "publicHttps": "OFF", "goPayTransport": "OFF", "checkout": "OFF"}, indent=2))
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(main())
