"""Closed, loopback-only Scenario A preparation. The general staging policy stays separate."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import urllib.request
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
ROUTE_PATH = "/route/v1/driving/17.1112,48.1486;17.1170,48.1465?alternatives=false&overview=false&steps=false&generate_hints=false"


def closed_config():
    env = read_pairs(HERE / "backend.env.example")
    env.update(read_pairs(HERE / "gopay-scenario-a.env.example"))
    env.update(TAXIDO_ROUTING_PROVIDER="OSRM", TAXIDO_IDENTITY_DELIVERY_ENABLED="true",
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


def live_route():
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None

    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    origin = closed_config()["TAXIDO_OSRM_BASE_URL"]
    with opener.open(origin + ROUTE_PATH, timeout=5) as response:
        if response.status != 200 or response.headers.get_content_type() != "application/json":
            return False
        payload = response.read(262145)
    if len(payload) > 262144:
        return False
    value = json.loads(payload)
    return (value["code"] == "Ok" and len(value["routes"]) == 1 and len(value["waypoints"]) == 2
            and value["routes"][0]["distance"] == 1376.2 and value["routes"][0]["duration"] == 217.7
            and all(0 <= point["distance"] <= 100 for point in value["waypoints"]))


def isolated_osrm():
    result = subprocess.run(["docker", "inspect", "taxido-gopay04a-osrm-router-1", "taxido-gopay04a-osrm-proxy-1"],
                            capture_output=True, text=True, check=True, timeout=10)
    router, proxy = json.loads(result.stdout)
    return (all(c["State"]["Running"] and c["HostConfig"]["ReadonlyRootfs"]
                and c["Config"]["Labels"]["com.docker.compose.project"] == "taxido-gopay04a-osrm"
                for c in (router, proxy))
            and router["Config"]["Image"] == "ghcr.io/project-osrm/osrm-backend@sha256:641770fc71eb46209353a547143b13237bb63bd984cc38ddaa20f6c666bda8dd"
            and proxy["Config"]["Image"] == "nginx@sha256:a8b39bd9cf0f83869a2162827a0caf6137ddf759d50a171451b335cecc87d236"
            and not router["HostConfig"]["PortBindings"]
            and list(router["NetworkSettings"]["Networks"]) == ["taxido-gopay04a-osrm_osrm-private"]
            and proxy["NetworkSettings"]["Ports"] == {"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "15000"}]}
            and sum(c["HostConfig"]["NanoCpus"] for c in (router, proxy)) <= 1_000_000_000
            and sum(c["HostConfig"]["Memory"] for c in (router, proxy)) <= 2 * 1024**3)


def validate(env):
    expected = closed_config()
    private = {"SPRING_CONFIG_ADDITIONAL_LOCATION", "TAXIDO_DB_URL", "TAXIDO_DB_APP_PASSWORD",
               "TAXIDO_VERIFICATION_HMAC_SECRET", "TAXIDO_OSRM_COVERAGE_FILE"}
    return {
        "EXACT_CLOSED_SCENARIO_A_ENV": env.keys() == expected.keys()
        and all(env.get(k) == v for k, v in expected.items() if k not in private),
        "EXACT_STAGING_CONFIG": env["SPRING_CONFIG_ADDITIONAL_LOCATION"] == "file:" + (RUN / "application-staging.properties").as_posix()
        and (RUN / "application-staging.properties").read_bytes() == (HERE / "application-staging.properties").read_bytes(),
        "PRESERVED_DB_VERIFY_FULL_TARGET": valid_db_url(env["TAXIDO_DB_URL"]),
        "PRIVATE_RUNTIME_SECRETS": len(env["TAXIDO_DB_APP_PASSWORD"]) >= 24
        and decoded_size(env["TAXIDO_VERIFICATION_HMAC_SECRET"], True) >= 32,
        "APPROVED_OSRM_COVERAGE_ONLY": valid_coverage(env["TAXIDO_OSRM_COVERAGE_FILE"]),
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
        checks["PINNED_LOCAL_OSRM_CONTAINERS"] = all(checks.values()) and isolated_osrm()
        checks["REAL_LOOPBACK_OSRM_ROUTE"] = all(checks.values()) and live_route()
    except (OSError, ValueError, TypeError, KeyError, InvalidConfig, zipfile.BadZipFile, subprocess.SubprocessError):
        checks = {"INPUT_OR_LOCAL_CHECK_FAILED": False}
    ok = all(checks.values())
    print(json.dumps({"configuration": "PASS_CLOSED_SCENARIO_A" if ok else "BLOCKED",
                      "checks": {k: "PASS" if v else "BLOCKED" for k, v in checks.items()},
                      "publicHttps": "OFF", "goPayTransport": "OFF", "checkout": "OFF"}, indent=2))
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(main())
