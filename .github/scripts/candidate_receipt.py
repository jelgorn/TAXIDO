"""Build-job companion receipts. The consumer trusts only GitHub-authenticated artifact ZIPs."""
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ops" / "staging"))
from candidate import (ANDROID_OFF_FLAGS, APP_IDS, HOSTED_ENVIRONMENT, ORIGIN, PAYLOADS, REPO,
                       SHA256, WEB_UPSTREAM, CheckError, git, hosted_origins, jar_identity, sha, web_rewrites_match)
from candidate_archive import ArchiveError, ZIP_MEMBER, checked_web, checked_zip, read


class ReceiptError(Exception):
    pass


def require(condition, code):
    if not condition:
        raise ReceiptError(code)


def command(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True, timeout=60)


def selected_origins():
    android, web = (os.environ.get(key, "") for key in ("DEMO_ANDROID_ORIGIN", "DEMO_WEB_ORIGIN"))
    if not (android or web):
        return None
    require(os.environ.get("GITHUB_EVENT_NAME") == "workflow_dispatch"
            and os.environ.get("GITHUB_REF") == "refs/heads/main", "HOSTED_MAIN_DISPATCH")
    return hosted_origins(android, web)


def android_config(component, origins):
    android, web = (origins["android"], origins["web"]) if origins else (ORIGIN, ORIGIN)
    properties = f"taxido.debug.baseUrl={android}\ntaxido.debug.firebase.environment=staging\n"
    if component == "customer":
        properties += f"taxido.auth.linkHost={web.removeprefix('https://')}\n"
    return properties


def source():
    revision = git("rev-parse", "HEAD").decode("ascii").strip()
    require(revision == os.environ["GITHUB_SHA"] and os.environ["GITHUB_REPOSITORY"] == REPO, "CHECKOUT_SOURCE")
    require(not git("status", "--porcelain", "--untracked-files=all").strip(), "CHECKOUT_CHANGED")
    return {"repository": REPO, "sha": revision, "tree": git("rev-parse", "HEAD^{tree}").decode("ascii").strip()}


def prepare(component, marker):
    origins = selected_origins()
    require(not {"backend": Path("target"), "web": Path(".next/BUILD_ID")}.get(
        component, Path("app/build")).exists(), "BUILD_OUTPUT_ALREADY_EXISTS")
    with marker.open("x", encoding="ascii") as output:
        json.dump(source(), output)
    if component in APP_IDS:
        with Path("local.properties").open("x", encoding="ascii", newline="\n") as output:
            output.write(android_config(component, origins))
    elif component == "web":
        require(not any(p.name != ".env.example" for p in Path.cwd().glob(".env*")), "WEB_ENV_FILE")


def sdk_tool(name):
    suffix = (".bat" if name == "apksigner" else ".exe") if os.name == "nt" else ""
    return str(Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0" / (name + suffix))


def dex_constants(payload, namespace):
    descriptor = "L" + namespace.replace(".", "/") + "/BuildConfig;"
    classes = []
    with payload.open("rb") as stream, checked_zip(stream) as (apk, files), tempfile.TemporaryDirectory() as work:
        for name, item in files.items():
            if not re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", name):
                continue
            with apk.open(item) as source:
                data = read(source, item.file_size, ZIP_MEMBER)
            if descriptor.encode("ascii") not in data:
                continue
            dex = Path(work) / name
            dex.write_bytes(data)
            dump = command(sdk_tool("dexdump"), str(dex))
            classes.extend(re.findall(
                rf"^  Class descriptor\s+: '{re.escape(descriptor)}'\n(.*?)(?=^Class #|\Z)", dump, re.M | re.S))
    require(len(classes) == 1, "APK_BUILD_CONFIG")
    fields = re.findall(r"^      name\s+: '(\w+)'\n      type[^\n]+\n"
                        r"      access[^\n]+\n      value\s+: ([^\n]+)$",
                        classes[0].split("  Instance fields", 1)[0], re.M)
    require(len(dict(fields)) == len(fields), "APK_BUILD_CONFIG")
    return dict(fields)


def android_identity(component, payload, origins):
    android, web = (origins["android"], origins["web"]) if origins else (ORIGIN, ORIGIN)
    badging = command(sdk_tool("aapt"), "dump", "badging", str(payload))
    application_id, code, name = re.search(
        r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M).groups()
    require(application_id == APP_IDS[component] and "application-debuggable" in badging.splitlines(), "APK_IDENTITY")
    constants = dex_constants(payload, application_id.removesuffix(".debug"))
    require(constants.get("API_BASE_URL") == json.dumps(android),
            "ANDROID_BUILD_ORIGIN")
    require(constants.get("BUILD_TYPE") == '"debug"' and constants.get("APPLICATION_ID") == json.dumps(application_id),
            "APK_IDENTITY")
    closed_values = dict.fromkeys(ANDROID_OFF_FLAGS[component], "false")
    closed_values.update(PUSH_APPID='""', PUSH_APIKEY='""', PUSH_PROJECTID='""', PUSH_SENDERID='""',
                         PUSH_ENVIRONMENT='"staging"')
    manifest = command(sdk_tool("aapt"), "dump", "xmltree", str(payload), "AndroidManifest.xml")
    maps = re.findall(r'^\s*A: android:name\([^\n]+="com\.google\.android\.geo\.API_KEY"[^\n]*\n'
                      r'\s*A: android:value\([^\n]+="([^"]*)" \(Raw: "[^"]*"\)$', manifest, re.M)
    require(maps == [""], "APK_GOOGLE_FLAGS")
    if component == "customer":
        link_host = web.removeprefix("https://")
        closed_values.update(GOOGLE_KEY='""', AUTH_LINK_HOST=json.dumps(link_host))
        require(re.findall(r'^\s*A: android:host\([^\n]+="([^"]+)" \(Raw: "[^"]*"\)$', manifest, re.M)
                == [link_host], "APK_AUTH_LINK_HOST")
    else:
        closed_values.update(NAVIGATION_API_KEY='""')
        require("android.permission.FOREGROUND_SERVICE_LOCATION" in manifest
                and "eu.taxido.mobile.core.location.DriverLocationService" in manifest, "APK_GPS_SERVICE")
    require("android.permission.ACCESS_FINE_LOCATION" in manifest, "APK_DEVICE_LOCATION")
    require(all(constants.get(key) == value for key, value in closed_values.items()), "ANDROID_BUILD_FLAGS")
    signers = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: (\S+)$",
                         command(sdk_tool("apksigner"), "verify", "--print-certs", str(payload)), re.M)
    require(len(signers) == 1 and SHA256.fullmatch(signers[0]), "APK_SIGNER")
    identity = {"application_id": application_id, "version_name": name, "version_code": int(code), "variant": "debug",
                "environment": HOSTED_ENVIRONMENT if origins else "CLOSED_STAGING", "providers": "OFF",
                "api_origin": android, "signing_certificate_sha256": signers[0], "fcm": "OFF", "google_sdk": "OFF",
                "gps": "EXISTING_FGS" if component == "driver" else "DEVICE_LOCATION",
                "flags": dict.fromkeys(ANDROID_OFF_FLAGS[component], "OFF")}
    if component == "customer":
        identity["auth_link_host"] = link_host
    return identity


def web_identity(payload, origins):
    upstream = WEB_UPSTREAM if origins else ORIGIN
    require(os.environ.get("TAXIDO_BACKEND_ORIGIN") == upstream and
            os.environ.get("NEXT_PUBLIC_BACKEND_ENABLED") == "true" and all(os.environ.get(key) == "false" for key in
            ("NEXT_PUBLIC_CUSTOMER_SSE_ENABLED", "NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED", "TAXIDO_WEB_PREVIEW")),
            "WEB_BUILD_FLAGS")
    routes = json.loads(Path(".next/routes-manifest.json").read_text(encoding="utf-8"))["rewrites"]
    require(web_rewrites_match(routes, upstream), "WEB_BUILD_ORIGIN")
    require(Path(".next/BUILD_ID").read_text(encoding="ascii").strip(), "WEB_BUILD_ID")
    maps = json.loads(Path("public/map-config.json").read_text(encoding="utf-8"))
    require(maps["enabled"] is False and maps["browserApiKey"] == maps["mapId"] == "", "WEB_GOOGLE_FLAGS")
    package = json.loads(Path("package.json").read_text(encoding="utf-8"))
    next_package = json.loads(Path("node_modules/next/package.json").read_text(encoding="utf-8"))
    require(next_package["version"] == package["dependencies"]["next"], "WEB_NEXT_VERSION")
    with tarfile.open(payload, "x:gz") as archive:
        for path in (".next", "public", "package.json", "package-lock.json", "next.config.ts", "tsconfig.json"):
            archive.add(path, filter=lambda entry: None if entry.name.split("/")[:2] in (
                [".next", "dev"], [".next", "cache"], [".next", "diagnostics"], [".next", "trace"], [".next", "trace-build"])
                        else entry)
    with checked_web(payload) as (_, files):
        require({".next/BUILD_ID", ".next/routes-manifest.json", "public/map-config.json"} <= files.keys(), "WEB_BUILD_FILES")
    return {"application_version": package["version"], "next_version": next_package["version"],
            "environment": HOSTED_ENVIRONMENT if origins else "CLOSED_STAGING", "backend_origin": upstream,
            "format": "NEXT_START_BUNDLE", "google_sdk": "OFF", "customer_sse": "OFF", "customer_tracking_sse": "OFF"}


def record(component, marker, directory):
    origins = selected_origins()
    checkout = source()
    require(json.loads(marker.read_text(encoding="ascii")) == checkout, "CHECKOUT_CHANGED")
    payload = directory / PAYLOADS[component]
    if component == "web":
        directory.mkdir()
        identity = web_identity(payload, origins)
        tools = {"node": command("node", "--version").strip().removeprefix("v"),
                 "npm": command("npm", "--version").strip()}
    else:
        java = re.search(r'version "([0-9.]+)', command("java", "-version"))[1]
        if component == "backend":
            identity = {"application_version": jar_identity(payload)["application_version"]}
            tools = {"java": java, "maven": re.search(r"Apache Maven ([0-9.]+)", command("bash", "./mvnw", "-v"))[1]}
        else:
            require(Path("local.properties").read_text(encoding="ascii") == android_config(component, origins),
                    "ANDROID_PROPERTIES")
            identity = android_identity(component, payload, origins)
            tools = {"java": java, "gradle": re.search(r"^Gradle ([0-9.]+)", command("bash", "./gradlew", "--version"), re.M)[1]}
    receipt = {"schema_version": 1 if component == "backend" else 2, "component": component, "source": checkout,
               "identity": identity,
               "built_at": datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z"),
               "size": payload.stat().st_size, "sha256": sha(payload), "tools": tools,
               "run": {"id": int(os.environ["GITHUB_RUN_ID"]), "attempt": int(os.environ["GITHUB_RUN_ATTEMPT"])}}
    with (directory / "candidate-build.json").open("x", encoding="ascii") as output:
        json.dump(receipt, output, indent=2)
    print(f"Candidate {component} {checkout['sha']} tree={checkout['tree']} sha256={receipt['sha256']}")


if __name__ == "__main__":
    operation, component, *args = sys.argv[1:]
    try:
        marker = Path(os.environ["RUNNER_TEMP"]) / f"taxido-candidate-{component}.json"
        if operation == "prepare":
            prepare(component, marker)
        else:
            record(component, marker, Path(args[0]))
    except ReceiptError as error:
        raise SystemExit(f"Candidate build evidence validation failed: {error}.") from None
    except (ArchiveError, CheckError) as error:
        raise SystemExit(f"Candidate build evidence validation failed: {error.code}.") from None
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError, tarfile.TarError):
        raise SystemExit("Candidate build evidence validation failed: BUILD_INPUT_OR_TOOL.") from None
