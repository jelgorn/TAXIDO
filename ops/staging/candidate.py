"""Verify GitHub-built closed candidates. This command never starts or deploys TAXIDO."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from threading import Timer
from xml.etree import ElementTree

import preflight
import candidate_archive as archives
import candidate_osrm as osrm

REPO = "jelgorn/TAXIDO"
ROOT = preflight.ROOT
ORIGIN = "https://taxido-candidate.test"
PROFILE = "staging"
RUNNER = "CURRENT_CLOSED_V1"
HOSTED_RUNNER = "HOSTED_DEMO_PROVIDER_OFF_V2"
HOSTED_ENVIRONMENT = "HOSTED_DEMO"
WEB_UPSTREAM = "http://127.0.0.1:8081"
MIGRATIONS = "backend/src/main/resources/db/migration/"
APP_IDS = {"customer": "eu.taxido.customer.debug", "driver": "eu.taxido.mobile.debug"}
PAYLOADS = {"backend": "backend.jar", "customer": "customer-debug.apk",
            "driver": "driver-debug.apk", "web": "web-build.tar.gz"}
SIDECARS = {
    "backend": {"SHA256SUMS", "provenance.txt"},
    "customer": {"SHA256SUMS", "provenance.txt", "signer.txt", "unit-test-summary.txt", "customer-debug-androidTest.apk"},
    "driver": {"SHA256SUMS", "provenance.txt", "signer.txt", "unit-test-summary.txt", "driver-debug-androidTest.apk"},
    "web": set(),
}
FULL_SHA = re.compile(r"[a-f0-9]{40}")
SHA256 = re.compile(r"[a-f0-9]{64}")
VERSION = re.compile(r"[0-9]+(?:\.[0-9]+){0,3}(?:-SNAPSHOT)?")
ANDROID_OFF_FLAGS = {
    "customer": ("CUSTOMER_SSE_ENABLED", "CUSTOMER_TRACKING_SSE_ENABLED", "RIDE_TRACKING_ENABLED", "CONTROLLED_PUSH"),
    "driver": ("DRIVER_SSE_ENABLED", "TRACKING_GRANT_ENABLED", "RIDE_TRACKING_ENABLED", "ADAPTIVE_GPS_ENABLED"),
}
HOSTED_CONTRACT_FILES = (
    "backend/pom.xml", "backend/config/google-routing-demo.properties", "backend/src/main/resources/application.yaml",
    "ops/staging/backend.env.example", "ops/staging/application-staging.properties",
    "ops/staging/deploy_backend.py", "ops/staging/preflight.py", "ops/staging/runtime-check.sql",
    "ops/staging/candidate.py", "ops/staging/candidate_archive.py", "ops/staging/candidate_diagnostics.py",
    "ops/staging/private_config.py", "ops/staging/windows_private_acl.py", "backend/docker/postgres/bootstrap.sql",
    "ops/staging/nginx-android.conf.example", "ops/staging/nginx-next.conf.example",
    "ops/staging/nginx-gopay-sandbox.conf.example", "ops/staging/taxido-next.service.example",
    "ops/staging/taxido-staging.service.example", ".github/workflows/ci.yml",
    ".github/workflows/backend-ci.yml", ".github/workflows/frontend-ci.yml", ".github/workflows/android-ci.yml",
    ".github/scripts/candidate_receipt.py", ".github/scripts/ci_scope.py", ".github/scripts/package_backend.py",
    "mobile/customer-android/app/build.gradle.kts", "mobile/driver-android/app/build.gradle.kts", "web/next.config.ts",
)
FLAGS = {
    "payment_transport": "TAXIDO_GOPAY_ENABLED",
    "payment_worker": "TAXIDO_GOPAY_WORKER_ENABLED",
    "checkout": "TAXIDO_GOPAY_CHECKOUT_ENABLED",
    "production_approval": "TAXIDO_GOPAY_PRODUCTION_APPROVED",
    "sandbox_earnings": "TAXIDO_EARNINGS_SANDBOX_ENABLED",
    "paid_google": "TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED",
    "automatic_dispatch": "TAXIDO_DISPATCH_AUTOMATIC_ENABLED",
    "dispatch_worker": "TAXIDO_DISPATCH_WORKER_ENABLED",
    "push_delivery": "TAXIDO_PUSH_ENABLED",
    "identity_delivery": "TAXIDO_IDENTITY_DELIVERY_ENABLED",
    "realtime_delivery": "TAXIDO_REALTIME_DELIVERY_ENABLED",
}
DETAIL = {
    "MANIFEST_SCHEMA": "Expected manifest schema version 1 and its mandatory fields.",
    "SOURCE_IDENTITY_VERIFIED": "Git tree and build receipts must agree with the selected GitHub CI checkout.",
    "SOURCE_CONFIGURATION_CONTRACT": "The reviewed staging files must match the candidate checkout.",
    "BUILD_PROVENANCE": "Required evidence is a successful TAXIDO CI run and its immutable artifact digests.",
    "RUNNER_CONTRACT": "This candidate requires the current closed validator. Historical runners are session-specific.",
    "PACKAGED_FLYWAY_INVENTORY": "Packaged migration names, versions and bytes must match the source tree.",
    "ARTIFACT_INTEGRITY_VERIFIED": "Every payload must match its authenticated CI digest and the selected manifest.",
    "RUNTIME_IDENTITY_VERIFIED": "Effective configuration and running instances have not been observed.",
    "DATABASE_SCHEMA_VERSION": "Disposable database schema history has not been observed by this check.",
    "FLYWAY_CHECKSUM_VALIDATION": "Flyway validate evidence must come from an actual database.",
    "RESTORE_COMPATIBILITY": "Restore compatibility is tracked in #66.",
    "CLOSED_FLAGS": "The declared file must match the reviewed provider-OFF template except for local DB inputs.",
    "CLOSED_CONFIGURATION_DRIFT": "The allowlisted declared configuration differs from the selected manifest.",
    "ROUTING_PROVIDER": "The closed artifact envelope requires disabled routing. Use the separate OSRM overlay with verify.",
    "OSRM_CONFIGURATION": "Verify the closed staging envelope and supply a private OSRM-only overlay with loopback origin and coverage.",
    "INPUT_OR_LOCAL_CHECK_FAILED": "An input was malformed, inaccessible or a local check could not run.",
    "ARCHIVE_INVALID": "An archive is malformed or contains an unexpected, conflicting or unsafe entry.",
    "ARCHIVE_LIMIT": "An archive exceeded its bounded input, inventory or read budget.",
    "PRIVATE_EXTERNAL_ENV_FILE": "The external file must satisfy the local privacy policy before it is read.",
}


class CheckError(Exception):
    def __init__(self, code, status="FAIL"):
        self.code = code
        self.status = status


def require(condition, code, status="FAIL"):
    if not condition:
        raise CheckError(code, status)


def unique(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("duplicate key")
    return fields


def parse(data):
    return json.loads(data, object_pairs_hook=unique)


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def git(*args):
    return subprocess.check_output(["git", "--no-replace-objects", *args], cwd=ROOT, stderr=subprocess.DEVNULL, timeout=30)


def source_file(source, path):
    return git("show", f"{source}:{path}")


def source_tree(source):
    require(isinstance(source, str) and FULL_SHA.fullmatch(source), "SOURCE_IDENTITY_VERIFIED")
    try:
        require(git("cat-file", "-t", source).strip() == b"commit", "SOURCE_IDENTITY_VERIFIED", "NOT_VERIFIED")
        return git("rev-parse", f"{source}^{{tree}}").decode("ascii").strip()
    except (OSError, subprocess.SubprocessError):
        raise CheckError("SOURCE_IDENTITY_VERIFIED", "NOT_VERIFIED") from None


def hosted_origins(android, web):
    # Require explicit DNS origins. DNS, certificate and ownership are separate host gates.
    for origin in (android, web):
        require(isinstance(origin, str) and len(origin) <= 261 and re.fullmatch(
            r"https://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}", origin)
            and not origin.endswith((".test", ".example", ".invalid", ".localhost", ".local",
                                     ".example.com", ".example.net", ".example.org"))
            and origin not in {"https://example.com", "https://example.net", "https://example.org"},
            "HOSTED_HTTPS_ORIGINS", "BLOCKED")
    require(android != web, "HOSTED_HTTPS_ORIGINS", "BLOCKED")
    return {"android": android, "web": web}


def hosted_ci(run, run_id, source, attempt):
    require(run["event"] == "workflow_dispatch" and run["head_branch"] == "main"
            and run["head_sha"] == source and type(attempt) is int and attempt > 0
            and run["run_attempt"] == attempt, "HOSTED_MAIN_DISPATCH", "NOT_VERIFIED")
    main = gh_json("git/ref/heads/main")["object"]["sha"]
    require(FULL_SHA.fullmatch(main), "HOSTED_MAIN_SOURCE", "NOT_VERIFIED")
    comparison = gh_json(f"compare/{source}...{main}")
    require(comparison["merge_base_commit"]["sha"] == source, "HOSTED_MAIN_SOURCE", "NOT_VERIFIED")
    jobs = [job for page in gh_json(f"actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100",
                                   "--paginate", "--slurp") for job in page["jobs"]]
    required_jobs = {"CI gate", "CI scope", "Infra and policy"}
    for lane in ("backend", "web", "customer", "driver"):
        matching = [job for job in jobs if job["name"].startswith(lane + " / ")]
        require(len(matching) == 1 and matching[0]["conclusion"] == "success", "HOSTED_FULL_CI", "NOT_VERIFIED")
    for name in required_jobs:
        require([job["conclusion"] for job in jobs if job["name"] == name] == ["success"],
                "HOSTED_FULL_CI", "NOT_VERIFIED")


def inventory(entries):
    versions, result = set(), []
    for name, content in entries:
        if match := re.fullmatch(r"V([0-9]+(?:[._][0-9]+)*)__[A-Za-z0-9_][A-Za-z0-9_.-]*\.sql", name):
            parts = [int(part) for part in re.split(r"[._]", match[1])]
            while len(parts) > 1 and parts[-1] == 0:
                parts.pop()
            version = ".".join(map(str, parts))
        else:
            require(re.fullmatch(r"R__[A-Za-z0-9_][A-Za-z0-9_.-]*\.sql", name),
                    "PACKAGED_FLYWAY_INVENTORY")
            version = None
        key = version if version is not None else name
        require(key not in versions, "PACKAGED_FLYWAY_INVENTORY")
        versions.add(key)
        result.append({"name": name, "version": version, "sha256": hashlib.sha256(content()).hexdigest()})
    require(any(row["version"] is not None for row in result), "PACKAGED_FLYWAY_INVENTORY")
    return sorted(result, key=lambda row: row["name"])


def source_inventory(source):
    files = git("ls-tree", "-r", "--name-only", "-z", source, "--", MIGRATIONS).decode("ascii").split("\0")
    return inventory((name[len(MIGRATIONS):], lambda name=name: source_file(source, name))
                     for name in files if name)


def jar_identity(path):
    with path.open("rb") as stream, archives.checked_zip(stream) as (jar, files):
        require(preflight.runtime_jar_structure(files)
                and "BOOT-INF/classes/eu/taxido/backend/TaxidoApplication.class" in files
                and "META-INF/MANIFEST.MF" in files,
                "BACKEND_ARTIFACT_IDENTITY")
        archives.check_zip_content(jar)
        item = files["META-INF/MANIFEST.MF"]
        manifest = archives.read(jar.open(item), item.file_size).decode("ascii")
        require("Start-Class: eu.taxido.backend.TaxidoApplication" in manifest, "BACKEND_ARTIFACT_IDENTITY")
        version = re.search(r"^Implementation-Version: (\S+)\r?$", manifest, re.M)
        require(version is not None and VERSION.fullmatch(version[1]), "BACKEND_ARTIFACT_IDENTITY")
        prefix = "BOOT-INF/classes/db/migration/"
        packaged = inventory((name[len(prefix):], lambda item=item: archives.read(jar.open(item), item.file_size))
                             for name, item in files.items() if name.startswith(prefix))
    return {"application_version": version[1], "migration_inventory": packaged}


def gh_json(endpoint, *options):
    return parse(subprocess.check_output(
        ["gh", "api", "--hostname", "github.com", *options, f"repos/{REPO}/{endpoint}"],
        stderr=subprocess.DEVNULL, timeout=60))


def ci_run(run_id, source, origins=None, expected_attempt=None):
    try:
        run = gh_json(f"actions/runs/{run_id}")
        workflow = gh_json("actions/workflows/ci.yml")
        require(run["repository"]["full_name"] == REPO and run["head_repository"]["full_name"] == REPO
                and run["path"] == ".github/workflows/ci.yml" and run["workflow_id"] == workflow["id"]
                and run["status"] == "completed" and run["conclusion"] == "success"
                and run["event"] in {"pull_request", "workflow_dispatch"} and run["id"] == run_id,
                "BUILD_PROVENANCE", "NOT_VERIFIED")
        if run["event"] == "pull_request":
            parents = git("show", "-s", "--format=%P", source).decode("ascii").split()
            require(len(parents) == 2 and parents[1] == run["head_sha"], "SOURCE_IDENTITY_VERIFIED")
        else:
            require(source == run["head_sha"], "SOURCE_IDENTITY_VERIFIED")
        if origins:
            hosted_ci(run, run_id, source, expected_attempt)
        attempt = run["run_attempt"]
        rows = [row for page in gh_json(f"actions/runs/{run_id}/artifacts?per_page=100", "--paginate", "--slurp")
                for row in page["artifacts"]]
        selected = {}
        for component in PAYLOADS:
            label = {"backend": "backend-jar", "web": "candidate-web"}.get(component, f"android-{component}")
            name = f"{label}-{source}-{run_id}-{attempt}"
            matches = [row for row in rows if row["name"] == name and not row["expired"]]
            require(len(matches) == 1 and re.fullmatch(r"sha256:[a-f0-9]{64}", matches[0].get("digest") or ""),
                    f"{component.upper()}_BUILD_PROVENANCE", "NOT_VERIFIED")
            selected[component] = matches[0]
        return attempt, selected
    except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError):
        raise CheckError("BUILD_PROVENANCE", "NOT_VERIFIED") from None


def download_archive(artifact, destination):
    if "size_in_bytes" in artifact:
        archives.limit(artifact["size_in_bytes"], archives.ZIP_INPUT)
    command = ["gh", "api", "--hostname", "github.com", f"repos/{REPO}/actions/artifacts/{artifact['id']}/zip"]
    with destination.open("xb") as target, subprocess.Popen(
            command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as process:
        timer = Timer(300, process.kill)
        timer.start()
        try:
            archives.copy(process.stdout, target.write, archives.ZIP_INPUT)
            if process.wait():
                raise subprocess.CalledProcessError(process.returncode, command)
        finally:
            timer.cancel()
            if process.poll() is None:
                process.kill()


def artifact_identity(component, archive_path, artifact, payload, expected_source, source_tree, run_id, attempt,
                      origins=None):
    code = component.upper()
    require(archive_path.is_file(), f"{code}_ARTIFACT_MISSING", "NOT_VERIFIED")
    with archive_path.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        archives.limit(size, archives.ZIP_INPUT)
        digest = hashlib.sha256()
        archives.copy(stream, digest.update, archives.ZIP_INPUT, size)
        require(artifact["digest"] == "sha256:" + digest.hexdigest(),
                f"{code}_ARCHIVE_INTEGRITY")
        expected = SIDECARS[component] | {"candidate-build.json", PAYLOADS[component]}
        with archives.checked_zip(stream, count_limit=16) as (archive, files):
            require("candidate-build.json" in files, f"{code}_BUILD_PROVENANCE", "NOT_VERIFIED")
            require(PAYLOADS[component] in files, f"{code}_ARTIFACT_MISSING", "NOT_VERIFIED")
            archives.require(set(files) == expected and len(archive.infolist()) == len(expected))
            item = files["candidate-build.json"]
            receipt = parse(archives.read(archive.open(item), item.file_size, archives.RECEIPT))
            version = receipt["schema_version"]
            require(type(version) is int and version in (
                {1} if component == "backend" else {2} if origins else {1, 2})
                    and receipt["component"] == component, f"{code}_ARTIFACT_IDENTITY")
            require(receipt["source"] == {"repository": REPO, "sha": expected_source, "tree": source_tree}
                    and receipt["run"] == {"id": run_id, "attempt": attempt}, "SOURCE_IDENTITY_VERIFIED")
            for name in SIDECARS[component]:
                sidecar = files[name]
                cap = 8 * archives.MIB if name.endswith(".apk") else archives.RECEIPT
                archives.limit(sidecar.file_size, cap)
                with archive.open(sidecar) as source:
                    archives.copy(source, None, cap, sidecar.file_size)
            item = files[PAYLOADS[component]]
            cap = archives.WEB_INPUT if component == "web" else archives.ZIP_MEMBER
            archives.limit(item.file_size, cap)
            with archive.open(item) as source, payload.open("xb") as target:
                archives.copy(source, target.write, cap, item.file_size)
    require(receipt["sha256"] == sha(payload) and receipt["size"] == payload.stat().st_size,
            f"{code}_ARTIFACT_INTEGRITY")
    built_at = receipt["built_at"]
    require(re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", built_at)
            and datetime.fromisoformat(built_at) <= datetime.now(timezone.utc), f"{code}_BUILD_PROVENANCE")
    tool_names = {"backend": {"java", "maven"}, "customer": {"java", "gradle"},
                  "driver": {"java", "gradle"}, "web": {"node", "npm"}}[component]
    require(set(receipt["tools"]) == tool_names and all(
        isinstance(v, str) and VERSION.fullmatch(v) for v in receipt["tools"].values()), f"{code}_BUILD_PROVENANCE")
    identity = receipt["identity"]
    if component == "backend":
        observed = jar_identity(payload)
        require(observed["migration_inventory"] == source_inventory(expected_source), "PACKAGED_FLYWAY_INVENTORY")
        require(not origins or (len(observed["migration_inventory"]) == preflight.SCHEMA_VERSION
                                and preflight.packaged_jar_valid(payload)),
                "PACKAGED_FLYWAY_INVENTORY")
        pom = ElementTree.fromstring(source_file(expected_source, "backend/pom.xml"))
        require(identity == {"application_version": pom.findtext("{*}version")}
                and identity["application_version"] == observed["application_version"], f"{code}_ARTIFACT_IDENTITY")
        identity = observed
    elif component in APP_IDS:
        gradle = source_file(expected_source, f"mobile/{component}-android/app/build.gradle.kts").decode("utf-8")
        expected = {"application_id": APP_IDS[component], "variant": "debug",
                    "version_name": re.search(r'versionName = "([^"]+)"', gradle)[1],
                    "version_code": int(re.search(r"versionCode = (\d+)", gradle)[1]),
                    "environment": HOSTED_ENVIRONMENT if origins else "CLOSED_STAGING", "providers": "OFF"}
        if version == 2:
            origin = origins["android"] if origins else ORIGIN
            require(identity.get("api_origin") == origin, f"{code}_APK_ORIGIN")
            certificate = identity.get("signing_certificate_sha256", "")
            require(isinstance(certificate, str) and SHA256.fullmatch(certificate), f"{code}_APK_SIGNER")
            expected.update(api_origin=origin, signing_certificate_sha256=certificate, fcm="OFF",
                            google_sdk="OFF", gps="EXISTING_FGS" if component == "driver" else "DEVICE_LOCATION",
                            flags=dict.fromkeys(ANDROID_OFF_FLAGS[component], "OFF"))
            if component == "customer":
                expected["auth_link_host"] = (origins["web"] if origins else ORIGIN).removeprefix("https://")
        require(identity == expected, f"{code}_ARTIFACT_IDENTITY")
        require(VERSION.fullmatch(identity["version_name"]), f"{code}_ARTIFACT_IDENTITY")
        with payload.open("rb") as stream, archives.checked_zip(stream) as (apk, files):
            require({"AndroidManifest.xml", "classes.dex"} <= files.keys(), f"{code}_ARTIFACT_IDENTITY")
            archives.check_zip_content(apk)
    else:
        package = parse(source_file(expected_source, "web/package.json"))
        upstream = WEB_UPSTREAM if origins else ORIGIN
        expected = {"application_version": package["version"], "next_version": package["dependencies"]["next"],
                    "environment": HOSTED_ENVIRONMENT if origins else "CLOSED_STAGING",
                    "backend_origin": upstream if version == 2 else "CLOSED_STAGING_HTTPS", "format": "NEXT_START_BUNDLE"}
        if version == 2:
            expected.update(google_sdk="OFF", customer_sse="OFF", customer_tracking_sse="OFF")
        require(identity == expected and all(VERSION.fullmatch(identity[k]) for k in ("application_version", "next_version")),
                "WEB_ARTIFACT_IDENTITY")
        with archives.checked_web(payload) as (web, files):
            root_files = {"package.json", "package-lock.json", "next.config.ts", "tsconfig.json"}
            archives.require(all(name in root_files or name.startswith((".next/", "public/")) for name in files))

            def metadata(name):
                archives.require(name in files)
                item = files[name]
                return archives.read(web.extractfile(item), item.size)

            for name in sorted(root_files | {"public/map-config.json"}):
                require(metadata(name) == source_file(expected_source, "web/" + name),
                        "WEB_ARTIFACT_IDENTITY")
            build_id = metadata(".next/BUILD_ID").decode("ascii").strip()
            require(re.fullmatch(r"[A-Za-z0-9_-]{1,80}", build_id), "WEB_ARTIFACT_IDENTITY")
            routes = parse(metadata(".next/routes-manifest.json"))["rewrites"]
            require(web_rewrites_match(routes, upstream), "WEB_ARTIFACT_IDENTITY")
            if version == 2:
                maps = parse(metadata("public/map-config.json"))
                require(maps["enabled"] is False and maps["browserApiKey"] == maps["mapId"] == "",
                        "WEB_ARTIFACT_IDENTITY")
        identity = identity | {"build_id": build_id}
    return {"file": PAYLOADS[component], "sha256": receipt["sha256"], "size": receipt["size"],
            "source_sha": expected_source, "built_at": built_at, "tools": receipt["tools"], "identity": identity,
            "ci_artifact_id": artifact["id"], "ci_archive_sha256": artifact["digest"][7:]}


def closed_configuration(env_file, origins=None):
    env = preflight.read_private_pairs(env_file)
    contract = preflight.read_pairs(preflight.HERE / "backend.env.example")
    private = {"SPRING_CONFIG_ADDITIONAL_LOCATION", "TAXIDO_DB_URL",
               "TAXIDO_DB_APP_PASSWORD", "TAXIDO_VERIFICATION_HMAC_SECRET"}
    if origins:
        contract["TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN"] = origins["web"]
    checks = preflight.validate(env)
    checks += [
        check("PRIVATE_EXTERNAL_ENV_FILE"),
        check("CLOSED_FLAGS", "PASS" if all(env.get(k) == v for k, v in contract.items() if k not in private)
              else "BLOCKED"),
    ]
    statuses = {row["code"]: row["status"] for row in checks}
    flags = {label: {"true": "ON", "false": "OFF"}.get(env.get(key, contract.get(key, "false")), "INVALID")
             for label, key in FLAGS.items()}
    snapshot = {
        "kind": "DECLARED_CONFIGURATION",
        "reference": "ops/staging/backend.env.example",
        "profile": PROFILE if env.get("SPRING_PROFILES_ACTIVE") == PROFILE else "INVALID",
        "provider_mode": "OFF" if all(flags[label] == "OFF" for label in (
            "payment_transport", "payment_worker", "checkout", "production_approval", "sandbox_earnings",
            "paid_google", "push_delivery", "identity_delivery")) and statuses["GOPAY_SANDBOX_ONLY"] == "PASS" else "INVALID",
        "provider_environment": env.get("TAXIDO_GOPAY_ENVIRONMENT") if env.get("TAXIDO_GOPAY_ENVIRONMENT")
        in {"SANDBOX", "PRODUCTION"} else "INVALID",
        "routing_mode": env.get("TAXIDO_ROUTING_PROVIDER") if env.get("TAXIDO_ROUTING_PROVIDER")
        in {"DISABLED", "GOOGLE", "OSRM"} else "INVALID",
        "dispatch_mode": "OFF" if env.get("TAXIDO_DISPATCH_AUTOMATIC_ENABLED") == "false" else "INVALID",
        "flags": flags,
        "client_environment": HOSTED_ENVIRONMENT if origins else "CLOSED_STAGING",
        "backend_origin": origins["android"] if origins else "CLOSED_STAGING_HTTPS",
        "database": "STAGING_NAME_TLS_CONFIGURED" if statuses["DB_TLS_AND_STAGING_NAME"] == "PASS" else "INVALID",
        "dependencies": {"database": "NOT_VERIFIED", "backend_https": "NOT_VERIFIED"},
    }
    if origins:
        snapshot.update(preset="STAGING_PROVIDER_OFF", web_origin=origins["web"], web_upstream=WEB_UPSTREAM)
        flags["tracking_grant"] = "OFF"
    # Never hash secret material or propagate raw values or local paths.
    snapshot["sha256"] = hashlib.sha256(canonical(snapshot)).hexdigest()
    secret_checks = {"db_password": ("TAXIDO_DB_APP_PASSWORD", "DB_RUNTIME_SECRET"),
                     "verification_hmac": ("TAXIDO_VERIFICATION_HMAC_SECRET", "VERIFICATION_HMAC")}
    secrets = {label: ("MISSING" if not env.get(key) else "PRESENT" if statuses[code] == "PASS" else "INVALID")
               for label, (key, code) in secret_checks.items()}
    return snapshot, secrets, [check(row["code"], row["status"]) for row in checks]


def web_rewrites_match(routes, origin):
    rewrites = [row for group in routes.values() for row in group] if isinstance(routes, dict) else routes
    return bool(rewrites) and all(row["destination"].startswith(origin + "/api/v1/") for row in rewrites)


def check(code, status="PASS"):
    return {"code": code, "status": status, "detail": DETAIL.get(code, code.replace("_", " ").capitalize() + ".")}


def assemble(bundle, run_id, source, archive_dir, env_file, report, origins=None, expected_attempt=None, payload_dir=None):
    tree = source_tree(source)
    require(all((preflight.HERE / name).read_bytes() == source_file(source, "ops/staging/" + name)
                for name in ("backend.env.example", "application-staging.properties")),
            "SOURCE_CONFIGURATION_CONTRACT", "NOT_VERIFIED")
    config, secrets, checks = closed_configuration(env_file, origins)
    report["configuration"] = config
    report["secret_classifications"] = secrets
    report["filesystem_acl"] = "PASS"
    report["checks"].extend(checks)
    if any(row["status"] != "PASS" for row in checks):
        raise CheckError("CLOSED_CONFIGURATION", "BLOCKED")
    attempt, evidence = ci_run(run_id, source, origins, expected_attempt)
    artifacts = {}
    with tempfile.TemporaryDirectory() as work:
        for component, artifact in evidence.items():
            path = archive_dir / f"{component}.zip"
            if bundle is None or origins:
                # Hosted approval depends on the archive still being downloadable in this attempt.
                remote = path if bundle is None else Path(work) / path.name
                try:
                    download_archive(artifact, remote)
                except (OSError, subprocess.SubprocessError):
                    raise CheckError(f"{component.upper()}_ARTIFACT_DOWNLOAD", "NOT_VERIFIED") from None
                if remote != path:
                    require(sha(remote) == artifact["digest"][7:], f"{component.upper()}_CI_ARCHIVE_HASH")
                    remote.unlink()
            artifacts[component] = artifact_identity(
                component, path, artifact, Path(work) / PAYLOADS[component], source, tree, run_id, attempt, origins)
            if payload_dir is not None:
                local = payload_dir / PAYLOADS[component]
                require(local.is_file(), f"{component.upper()}_HOST_PAYLOAD", "NOT_VERIFIED")
                with local.open("rb") as stream:
                    size = os.fstat(stream.fileno()).st_size
                    require(size == artifacts[component]["size"], f"{component.upper()}_HOST_PAYLOAD")
                    digest = hashlib.sha256()
                    archives.copy(stream, digest.update, size, size)
                    require(digest.hexdigest() == artifacts[component]["sha256"], f"{component.upper()}_HOST_PAYLOAD")
            report["checks"].append(check(f"{component.upper()}_ARTIFACT_IDENTITY"))
    report["checks"].extend(check(code) for code in (
        "RUNNER_CONTRACT", "SOURCE_IDENTITY_VERIFIED", "ARCHIVE_VALIDATION", "PACKAGED_FLYWAY_INVENTORY"))
    manifest = {"schema_version": 2 if origins else 1, "runner_contract": HOSTED_RUNNER if origins else RUNNER,
                "environment": HOSTED_ENVIRONMENT if origins else "CLOSED_STAGING",
                "source": {"repository": REPO, "sha": source, "tree": tree},
                "build_provenance": {"kind": "GITHUB_ACTIONS", "run_id": run_id, "attempt": attempt},
                "built_at": max(a["built_at"] for a in artifacts.values()), "artifacts": artifacts,
                "runtime_requirements": {"configuration": config, "api_contract": "/api/v1",
                                         "schema": "EXACT_SOURCE_AND_PACKAGED_INVENTORY"}}
    if origins:
        manifest["build_provenance"].update(event="workflow_dispatch", branch="main", checkout_sha=source, full_ci=True)
        manifest["runtime_requirements"].update(schema_version=preflight.SCHEMA_VERSION, delivery="OFF",
                                                configuration_files={path: hashlib.sha256(source_file(source, path)).hexdigest()
                                                                     for path in HOSTED_CONTRACT_FILES})
    manifest["candidate_id"] = "taxido-" + hashlib.sha256(canonical(manifest)).hexdigest()
    return manifest


def run(mode, bundle, run_id, source, env_file, osrm_env_file=None, *, origins=None, expected_attempt=None,
        payload_dir=None, host_pom=None):
    report = {"schema_version": 1, "status": "NOT_VERIFIED", "candidate_id": None, "checks": [],
              "provider_calls": 0, "deployment": "NOT_REQUESTED", "effective_runtime": "NOT_VERIFIED",
              "filesystem_acl": "NOT_VERIFIED"}
    if osrm_env_file is not None:
        report["routing_probe"] = {
            "provider": "OSRM", "scope": "ISOLATED_LOOPBACK", "status": "NOT_RUN",
            "dns": "NOT_APPLICABLE", "unauthorized_google_calls": 0,
        }
    try:
        if origins:
            origins = hosted_origins(origins["android"], origins["web"])
            require(type(expected_attempt) is int and expected_attempt > 0, "BUILD_PROVENANCE", "BLOCKED")
            require(osrm_env_file is None, "HOSTED_PROVIDER_OFF_ONLY", "BLOCKED")
        if mode == "verify":
            require((bundle / "manifest.json").is_file(), "MANIFEST_SCHEMA", "NOT_VERIFIED")
            with (bundle / "manifest.json").open("rb") as stream:
                existing = parse(archives.read(stream, os.fstat(stream.fileno()).st_size))
            expected_keys = {"schema_version", "runner_contract", "environment", "source", "build_provenance",
                             "built_at", "artifacts", "runtime_requirements", "candidate_id"}
            require(isinstance(existing, dict) and type(existing.get("schema_version")) is int
                    and existing["schema_version"] == (2 if origins else 1) and set(existing) == expected_keys
                    and isinstance(existing["artifacts"], dict) and set(existing["artifacts"]) == set(PAYLOADS)
                    and isinstance(existing["build_provenance"], dict)
                    and isinstance(existing["runtime_requirements"], dict), "MANIFEST_SCHEMA")
            require(existing["runner_contract"] == (HOSTED_RUNNER if origins else RUNNER), "RUNNER_CONTRACT", "BLOCKED")
            require(existing["source"] == {"repository": REPO, "sha": source,
                                           "tree": source_tree(source)},
                    "SOURCE_IDENTITY_VERIFIED")
            require(existing["build_provenance"].get("run_id") == run_id, "BUILD_PROVENANCE")
            if origins:
                require(existing["build_provenance"].get("attempt") == expected_attempt, "BUILD_PROVENANCE")
            report["checks"].append(check("MANIFEST_SCHEMA"))
            expected = assemble(bundle, run_id, source, bundle, env_file, report, origins, expected_attempt, payload_dir)
            require(existing["runtime_requirements"] == expected["runtime_requirements"], "CLOSED_CONFIGURATION_DRIFT")
            require(canonical(existing) == canonical(expected), "ARTIFACT_INTEGRITY_VERIFIED")
        else:
            # Exclusive destination; a failed check leaves no selected manifest.
            bundle.mkdir()
            expected = assemble(None, run_id, source, bundle, env_file, report, origins, expected_attempt)
            with (bundle / "manifest.json").open("x", encoding="ascii") as output:
                json.dump(expected, output, indent=2)
            report["checks"].append(check("MANIFEST_SCHEMA"))
        report["checks"].append(check("ARTIFACT_INTEGRITY_VERIFIED"))
        if payload_dir is not None:
            report["checks"].append(check("HOST_PAYLOADS_VERIFIED"))
        if host_pom is not None:
            versioned_pom = source_file(source, "backend/pom.xml")
            with host_pom.open("rb") as stream:
                require(stream.read(len(versioned_pom) + 1) == versioned_pom, "HOST_MIGRATION_POM")
            report["checks"].append(check("HOST_MIGRATION_POM"))
        report.update(status="PASS", candidate_id=expected["candidate_id"])
        if osrm_env_file is not None and mode == "verify":
            config = osrm.configuration(osrm_env_file)
            require(config is not None, "OSRM_CONFIGURATION", "BLOCKED")
            report["checks"].append(check("OSRM_CONFIGURATION"))
            code = osrm.probe(config)
            status, detail = osrm.RESULTS[code]
            report["provider_calls"] = int(code != "OSRM_PROBE_WORKER")
            report["checks"].append({"code": code, "status": status, "detail": detail})
            report["routing_probe"]["status"] = status
            report["status"] = status
    except CheckError as error:
        report["checks"].append(check(error.code, error.status))
        report["status"] = error.status
    except preflight.PrivateFileError as error:
        report["checks"].append(check("PRIVATE_EXTERNAL_ENV_FILE", error.status))
        report.update(status=error.status, filesystem_acl=error.status)
    except archives.ArchiveError as error:
        report["checks"].append(check(error.code, "FAIL"))
        report["status"] = "FAIL"
    except (OSError, ValueError, TypeError, AttributeError, KeyError, IndexError, subprocess.SubprocessError,
            preflight.InvalidConfig, ElementTree.ParseError, RecursionError):
        report["checks"].append(check("INPUT_OR_LOCAL_CHECK_FAILED", "BLOCKED"))
        report["status"] = "BLOCKED"
    report["checks"].extend(check(code, "NOT_VERIFIED") for code in (
        "RUNTIME_IDENTITY_VERIFIED", "DATABASE_SCHEMA_VERSION", "FLYWAY_CHECKSUM_VALIDATION", "RESTORE_COMPATIBILITY"))
    return report


def main():
    from candidate_diagnostics import diagnostic_report, utc_now

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("generate", "verify"))
    parser.add_argument("--run", required=True, type=int)
    parser.add_argument("--source", required=True, help="Full expected CI checkout SHA")
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--osrm-env-file", type=Path, help="Verify-only isolated OSRM overlay, after artifact verification")
    parser.add_argument("--observations", type=Path, help="Private JSONL or selected payment boundary log lines")
    parser.add_argument("--android-origin", help="Hosted mobile HTTPS origin")
    parser.add_argument("--web-origin", help="Hosted Web HTTPS origin and Customer App Links host")
    parser.add_argument("--attempt", type=int, help="Pinned full CI attempt for hosted candidates")
    parser.add_argument("--payload-dir", type=Path, help="Verify-only directory of actual payloads selected for installation")
    parser.add_argument("--host-pom", type=Path, help="Verify the installed Flyway Maven POM against the CI source")
    args = parser.parse_args()
    if not FULL_SHA.fullmatch(args.source) or args.run < 1:
        parser.error("A full lowercase Git SHA and positive CI run ID are required")
    if args.osrm_env_file and args.mode != "verify":
        parser.error("--osrm-env-file requires verify")
    origins = None
    if args.android_origin is not None or args.web_origin is not None or args.attempt is not None:
        if not (args.android_origin and args.web_origin and args.attempt and args.attempt > 0) or args.osrm_env_file:
            parser.error("Hosted mode requires both HTTPS origins, a positive --attempt and provider OFF")
        origins = {"android": args.android_origin, "web": args.web_origin}
    if args.payload_dir is not None and args.mode != "verify":
        parser.error("--payload-dir requires verify")
    if args.host_pom is not None and (not origins or args.mode != "verify"):
        parser.error("--host-pom requires hosted verify")
    started_at = utc_now()
    result = run(args.mode, args.bundle, args.run, args.source, args.env_file, args.osrm_env_file, origins=origins,
                 expected_attempt=args.attempt, payload_dir=args.payload_dir, host_pom=args.host_pom)
    result["diagnostic"] = diagnostic_report(result, args.observations, started_at)
    print(json.dumps(result, indent=2))
    return 0 if result["status"] == "PASS" and result["diagnostic"]["observations"] != "INVALID" else 2


if __name__ == "__main__":
    sys.exit(main())
