"""Build-job companion receipts. The consumer trusts only GitHub-authenticated artifact ZIPs."""
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ops" / "staging"))
from candidate import APP_IDS, ORIGIN, PAYLOADS, REPO, CheckError, closed_web_rewrites, git, jar_identity, sha
from candidate_archive import ArchiveError


class ReceiptError(Exception):
    pass


def require(condition, code):
    if not condition:
        raise ReceiptError(code)


def command(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True, timeout=60)


def android_config(component):
    properties = f"taxido.debug.baseUrl={ORIGIN}\ntaxido.debug.firebase.environment=staging\n"
    if component == "customer":
        properties += f"taxido.auth.linkHost={ORIGIN.removeprefix('https://')}\n"
    return properties


def source():
    revision = git("rev-parse", "HEAD").decode("ascii").strip()
    require(revision == os.environ["GITHUB_SHA"] and os.environ["GITHUB_REPOSITORY"] == REPO, "CHECKOUT_SOURCE")
    require(not git("status", "--porcelain", "--untracked-files=all").strip(), "CHECKOUT_CHANGED")
    return {"repository": REPO, "sha": revision, "tree": git("rev-parse", "HEAD^{tree}").decode("ascii").strip()}


def prepare(component, marker):
    require(not {"backend": Path("target"), "web": Path(".next/BUILD_ID")}.get(
        component, Path("app/build")).exists(), "BUILD_OUTPUT_ALREADY_EXISTS")
    with marker.open("x", encoding="ascii") as output:
        json.dump(source(), output)
    if component in APP_IDS:
        with Path("local.properties").open("x", encoding="ascii", newline="\n") as output:
            output.write(android_config(component))
    elif component == "web":
        require(not any(p.name != ".env.example" for p in Path.cwd().glob(".env*")), "WEB_ENV_FILE")


def android_identity(component, payload):
    require(Path("local.properties").read_text(encoding="ascii") == android_config(component), "ANDROID_PROPERTIES")
    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"
    badging = command(str(sdk / "aapt"), "dump", "badging", str(payload))
    application_id, code, name = re.search(
        r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M).groups()
    require(application_id == APP_IDS[component] and "application-debuggable" in badging.splitlines(), "APK_IDENTITY")
    files = list(Path("app/build/generated/source/buildConfig/debug").rglob("BuildConfig.java"))
    require(len(files) == 1, "ANDROID_BUILD_CONFIG")
    constants = dict(re.findall(r"public static final (?:String|boolean) (\w+) = ([^;\n]+);",
                                files[0].read_text(encoding="utf-8")))
    require(constants["API_BASE_URL"] == json.dumps(ORIGIN) and constants["PUSH_ENVIRONMENT"] == '"staging"',
            "ANDROID_BUILD_ORIGIN")
    closed_values = {"PUSH_APPID": '""', "PUSH_APIKEY": '""', "PUSH_PROJECTID": '""', "PUSH_SENDERID": '""',
                     "RIDE_TRACKING_ENABLED": "false"}
    if component == "customer":
        closed_values.update(GOOGLE_KEY='""', AUTH_LINK_HOST=json.dumps(ORIGIN.removeprefix("https://")),
                             CUSTOMER_SSE_ENABLED="false", CUSTOMER_TRACKING_SSE_ENABLED="false",
                             CONTROLLED_PUSH="false")
    else:
        closed_values.update(NAVIGATION_API_KEY='""', DRIVER_SSE_ENABLED="false",
                             TRACKING_GRANT_ENABLED="false", ADAPTIVE_GPS_ENABLED="false")
    require(all(constants.get(key) == value for key, value in closed_values.items()), "ANDROID_BUILD_FLAGS")
    return {"application_id": application_id, "version_name": name, "version_code": int(code), "variant": "debug",
            "environment": "CLOSED_STAGING", "providers": "OFF"}


def web_identity(payload):
    require(os.environ.get("TAXIDO_BACKEND_ORIGIN") == ORIGIN and
            os.environ.get("NEXT_PUBLIC_BACKEND_ENABLED") == "true" and all(os.environ.get(key) == "false" for key in
            ("NEXT_PUBLIC_CUSTOMER_SSE_ENABLED", "NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED", "TAXIDO_WEB_PREVIEW")),
            "WEB_BUILD_FLAGS")
    routes = json.loads(Path(".next/routes-manifest.json").read_text(encoding="utf-8"))["rewrites"]
    require(closed_web_rewrites(routes), "WEB_BUILD_ORIGIN")
    require(Path(".next/BUILD_ID").read_text(encoding="ascii").strip(), "WEB_BUILD_ID")
    maps = json.loads(Path("public/map-config.json").read_text(encoding="utf-8"))
    require(maps["enabled"] is False and maps["browserApiKey"] == maps["mapId"] == "", "WEB_GOOGLE_FLAGS")
    package = json.loads(Path("package.json").read_text(encoding="utf-8"))
    next_package = json.loads(Path("node_modules/next/package.json").read_text(encoding="utf-8"))
    require(next_package["version"] == package["dependencies"]["next"], "WEB_NEXT_VERSION")
    with tarfile.open(payload, "x:gz") as archive:
        for path in (".next", "public", "package.json", "package-lock.json", "next.config.ts", "tsconfig.json"):
            archive.add(path, filter=lambda entry: None if entry.name.split("/")[:2] in (
                [".next", "cache"], [".next", "diagnostics"], [".next", "trace"], [".next", "trace-build"])
                        else entry)
    return {"application_version": package["version"], "next_version": next_package["version"],
            "environment": "CLOSED_STAGING", "backend_origin": "CLOSED_STAGING_HTTPS",
            "format": "NEXT_START_BUNDLE"}


def record(component, marker, directory):
    checkout = source()
    require(json.loads(marker.read_text(encoding="ascii")) == checkout, "CHECKOUT_CHANGED")
    payload = directory / PAYLOADS[component]
    if component == "web":
        directory.mkdir()
        identity = web_identity(payload)
        tools = {"node": command("node", "--version").strip().removeprefix("v"),
                 "npm": command("npm", "--version").strip()}
    else:
        java = re.search(r'version "([0-9.]+)', command("java", "-version"))[1]
        if component == "backend":
            identity = {"application_version": jar_identity(payload)["application_version"]}
            tools = {"java": java, "maven": re.search(r"Apache Maven ([0-9.]+)", command("bash", "./mvnw", "-v"))[1]}
        else:
            identity = android_identity(component, payload)
            tools = {"java": java, "gradle": re.search(r"^Gradle ([0-9.]+)", command("bash", "./gradlew", "--version"), re.M)[1]}
    receipt = {"schema_version": 1, "component": component, "source": checkout, "identity": identity,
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
