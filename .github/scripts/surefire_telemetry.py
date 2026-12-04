"""Publish allowlisted evidence for one backend CI attempt."""

import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from decimal import Decimal
from pathlib import Path

from sanitize_surefire import write_report


REPORTS = Path("target/surefire-reports")
TEST_CLASSES = Path("target/test-classes")
CLASS = r"eu\.taxido\.[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*"
METHOD = r"[A-Za-z_$][\w$]*"
VERSION = r"[0-9]{1,4}(?:\.[0-9]{1,4}){1,3}(?:\+[0-9]{1,5})?"
SHA = r"[0-9a-f]{40}"
STATUSES = ("passed", "failed", "error", "skipped")
XML_STATUSES = {"failure": "failed", "error": "error", "skipped": "skipped"}
SUREFIRE_VERSION = "3.5.6"
EFFECTIVE_POM_GOAL = "org.apache.maven.plugins:maven-help-plugin:3.5.2:effective-pom"
EFFECTIVE_POM_TIMEOUT = 180
IMAGE_RELEASE = r"[0-9]{1,12}(?:\.[0-9]{1,8}){1,3}"
VERIFY_ARGS = ["--batch-mode", "--no-transfer-progress", "verify"]
MAVEN_LOGGING_FLAGS = {"-B", "--batch-mode", "-ntp", "--no-transfer-progress"}


def checked(value, pattern):
    if not re.fullmatch(pattern, value, re.ASCII):
        raise ValueError("Invalid evidence value")
    return value


def command(*args, timeout=60):
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            encoding="utf-8", errors="replace", timeout=timeout, check=True)
    return result.stdout.strip()


def provenance(env):
    repo = checked(env["GITHUB_REPOSITORY"], r"[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")
    event = checked(env["GITHUB_EVENT_NAME"], r"pull_request|workflow_dispatch")
    workflow = ".github/workflows/ci.yml"
    if env["GITHUB_WORKFLOW_REF"].split("@", 1)[0] != f"{repo}/{workflow}":
        raise ValueError("Unexpected caller workflow")
    checkout = checked(command("git", "rev-parse", "HEAD"), SHA)
    if checkout != env["GITHUB_SHA"]:
        raise ValueError("Unexpected checkout")
    if command("git", "status", "--porcelain"):
        raise ValueError("Unexpected working-tree changes")
    pr_head, pr_base = (env.get(key, "") for key in ("PR_HEAD_SHA", "PR_BASE_SHA"))
    if event == "pull_request":
        checked(pr_head, SHA)
        checked(pr_base, SHA)
    elif pr_head or pr_base:
        raise ValueError("Unexpected PR provenance")
    return {
        "repository": repo, "workflow": workflow, "job": "backend-verify",
        "run_id": int(checked(env["GITHUB_RUN_ID"], r"[1-9][0-9]{0,17}")),
        "run_attempt": int(checked(env["GITHUB_RUN_ATTEMPT"], r"[1-9][0-9]{0,8}")),
        "event": event, "pr_head_sha": pr_head or None, "pr_base_sha": pr_base or None,
        "checkout_sha": checkout, "git_tree_sha": checked(command("git", "rev-parse", "HEAD^{tree}"), SHA),
    }


def prepare(work, identity, reports):
    if reports.exists() or reports.is_symlink():
        raise ValueError("Surefire reports already exist")
    work.mkdir()
    (work / "provenance.json").write_text(json.dumps(identity), encoding="utf-8")


def test_symbols(classes):
    # Only compiled symbols backed by a test source path can authorize XML identities.
    sources = {p.relative_to("src/test/java").with_suffix("").as_posix().replace("/", ".")
               for p in Path("src/test/java").rglob("*.java")}
    names = sorted(
        name for p in classes.rglob("*.class")
        if re.fullmatch(CLASS, name := p.relative_to(classes).with_suffix("").as_posix().replace("/", "."), re.ASCII)
        and name.split("$", 1)[0] in sources
    )
    symbols = {}
    declaration = rf"(?m)^(?!\s)[^\n]*?\b(?:class|interface|enum) ({CLASS})(?=[ <{{])[^\n]*\{{$"
    for offset in range(0, len(names), 75):
        output = command("javap", "-p", "-classpath", str(classes), *names[offset:offset + 75])
        parts = re.split(declaration, output, flags=re.ASCII)
        for name, members in zip(parts[1::2], parts[2::2]):
            symbols[name] = set(re.findall(rf"(?m)^  [^\n]*? ({METHOD})\(", members, re.ASCII))
    return symbols


def count(value):
    return int(checked(value or "", r"[0-9]{1,8}"))


def seconds(value):
    return Decimal(checked(value or "", r"[0-9]{1,8}(?:\.[0-9]{1,8})?"))


def read_report(path, symbols, ordinals=None):
    xml = path.read_text(encoding="utf-8")
    if "<!DOCTYPE" in xml:
        raise ValueError("Unexpected XML doctype")
    root = ET.fromstring(xml)
    suite = checked(root.get("name", ""), CLASS)
    if root.tag != "testsuite" or path.name != f"TEST-{suite}.xml":
        raise ValueError("Unexpected suite or filename")
    totals = {key: count(root.get(key)) for key in ("tests", "failures", "errors", "skipped")}
    elapsed = seconds(root.get("time"))
    if count(root.get("flakes", "0")) or totals["tests"] == 0:
        raise ValueError("Unexpected flakes or empty suite")
    cases = []
    labels = set()
    issues = set()
    for node in root:
        if node.tag in {"properties", "system-out", "system-err"}:
            continue
        if node.tag != "testcase":
            raise ValueError("Unexpected suite element")
        tags = [child.tag for child in node if child.tag not in {"system-out", "system-err"}]
        if len(tags) > 1 or any(tag not in XML_STATUSES for tag in tags):
            raise ValueError("Unexpected test result")
        name = node.get("name", "")
        class_name = node.get("classname", "")
        # Display suffixes can contain parameters. Only a declared method can be exported.
        match = re.fullmatch(rf"({METHOD})(?:\([^\r\n)]*\))?(?:\[[^\r\n]*\])?", name, re.ASCII)
        method = match[1] if match else None
        label = (class_name, name)
        if label in labels:
            issues.add("duplicate_invocation_label")
        labels.add(label)
        if class_name not in symbols:
            class_name = None
        if method not in symbols.get(class_name, ()):
            method = None
            issues.add("unresolved_identity")
        if ordinals is not None and method is not None:
            indexed = re.fullmatch(rf"{METHOD}(?:\([^\r\n)]*\))?(?:\[([1-9][0-9]{{0,7}})\])?", name, re.ASCII)
            if not indexed:
                issues.add("unresolved_invocation_ordinal")
            else:
                ordinals[(class_name, method)].append(int(indexed[1]) if indexed[1] else 0)
        cases.append((class_name, method, seconds(node.get("time")), tags))
    counts = dict.fromkeys(STATUSES, 0)
    for _, _, _, tags in cases:
        counts[XML_STATUSES[tags[0]] if tags else "passed"] += 1
    if (len(cases), counts["failed"], counts["error"], counts["skipped"]) != tuple(totals.values()):
        raise ValueError("Suite counts do not match testcases")
    if suite not in symbols:
        suite = None
        issues.add("unresolved_identity")
    return suite, totals, elapsed, cases, counts, issues


def inventory(source, symbols, legacy=None, shard=False):
    issues = Counter()
    suites = []
    observed = dict.fromkeys(STATUSES, 0)
    if source.is_symlink() or (source.exists() and not source.is_dir()):
        return suites, observed, {"unexpected_report_entry": 1}
    for path in sorted(source.glob("*")):
        if path.is_symlink() or not path.is_file():
            issues["unexpected_report_entry"] += 1
            continue
        if path.suffix in {".dump", ".dumpstream"}:
            issues["surefire_dump_present"] += 1
            continue
        if path.suffix == ".txt":
            continue
        if not re.fullmatch(rf"TEST-{CLASS}\.xml", path.name, re.ASCII):
            issues["unexpected_report_entry"] += 1
            continue
        try:
            ordinals = defaultdict(list) if shard else None
            suite, totals, elapsed, cases, counts, report_issues = read_report(path, symbols, ordinals)
        except ET.ParseError:
            issues["malformed_xml"] += 1
            continue
        except (ValueError, OSError):
            issues["invalid_report"] += 1
            continue
        issues.update(report_issues)
        methods = defaultdict(Counter)
        timings = defaultdict(Decimal)
        for class_name, method, duration, tags in cases:
            key = (class_name, method)
            methods[key][XML_STATUSES[tags[0]] if tags else "passed"] += 1
            timings[key] += duration
        suites.append({
            "class": suite, "invocations": len(cases), "elapsed_seconds": float(elapsed), "counts": counts,
            "methods": [
                {"class": key[0], "method": key[1], "invocations": sum(methods[key].values()),
                 "elapsed_seconds": float(timings[key]),
                 "counts": {status: methods[key][status] for status in STATUSES},
                 **({"ordinals": sorted(ordinals[key])} if shard else {})}
                for key in sorted(methods, key=lambda key: tuple(value or "" for value in key))
            ],
        })
        for status in STATUSES:
            observed[status] += counts[status]
        if legacy:
            metrics = {**{key: str(value) for key, value in totals.items()}, "time": format(elapsed, "f")}
            write_report(legacy, len(suites), suite or "unknown", metrics,
                         [(cls or "unknown", method or "case", format(duration, "f"), tags)
                          for cls, method, duration, tags in cases])
    return suites, observed, dict(sorted(issues.items()))


def maven_log(path):
    version = None
    junit_platform = False
    summary = None
    terminal = None
    results = False
    if path.exists():
        with path.open(encoding="utf-8", errors="replace") as log:
            for line in log:
                line = re.sub(r"\x1b\[[0-9;]*m", "", line).strip()
                phase = re.fullmatch(rf"\[INFO\] --- surefire:({VERSION}):test \(default-test\) @ taxido-backend ---", line)
                if phase:
                    version = phase[1]
                if version and line == (
                    "[INFO] Using auto detected provider org.apache.maven.surefire.junitplatform.JUnitPlatformProvider"
                ):
                    junit_platform = True
                if version and line == "[INFO] Results:":
                    results = True
                totals = re.fullmatch(
                    r"\[(?:INFO|ERROR|WARNING)\] Tests run: (\d{1,8}), Failures: (\d{1,8}), "
                    r"Errors: (\d{1,8}), Skipped: (\d{1,8})", line, re.ASCII,
                )
                if results and totals:
                    tests, failed, error, skipped = map(int, totals.groups())
                    passed = tests - failed - error - skipped
                    if passed >= 0:
                        summary = dict(zip(STATUSES, (passed, failed, error, skipped)))
                    results = False
                build = re.fullmatch(r"\[INFO\] BUILD (SUCCESS|FAILURE)", line)
                if build:
                    terminal = build[1].lower()
    return version, junit_platform, summary, terminal


def maven_command():
    return ("cmd", "/d", "/c", "mvnw.cmd") if os.name == "nt" else ("bash", "./mvnw")


class ConfigurationError(ValueError):
    """A fixed diagnostic code safe to log or export."""


def maven_probe(stage, *args, timeout):
    started = time.monotonic()
    try:
        return command(*maven_command(), *args, timeout=timeout)
    except subprocess.CalledProcessError as error:
        output = error.output or ""
        if isinstance(output, bytes):
            output = output.decode("utf-8", errors="replace")
        # Report only known signatures, never Maven lines, coordinates, paths or environment values.
        markers = {
            "wrapper_download": "Failed to fetch",
            "plugin_resolution": "PluginResolutionException",
            "dependency_resolution": "DependencyResolutionException",
            "model_resolution": "Non-resolvable parent POM",
            "transfer": "Could not transfer artifact",
            "cached_failure": "was cached in the local repository",
            "compilation": "Compilation failure",
            "rate_limit": "429 Too Many Requests",
        }
        matches = [label for label, marker in markers.items() if marker in output]
        detail = f"exit={error.returncode} signatures={','.join(matches) or 'unclassified'}"
        code = "configuration_maven_error"
    except subprocess.TimeoutExpired:
        detail = f"timeout_seconds={timeout}"
        code = "configuration_timeout"
    except OSError as error:
        detail = f"launch_errno={error.errno}"
        code = "configuration_maven_error"
    print(f"Maven probe stage={stage} elapsed_seconds={time.monotonic() - started:.2f} {detail}",
          file=sys.stderr, flush=True)
    raise ConfigurationError(code)


def default_configuration(geo_opt_in):
    return {
        "verify_arguments": VERIFY_ARGS, "plugin": "maven-surefire-plugin", "version": SUREFIRE_VERSION,
        "execution": "default-test", "provider": "junit-platform",
        "selection": "surefire_defaults", "includes": ["**/Test*.java", "**/*Test.java",
                                                       "**/*Tests.java", "**/*TestCase.java"],
        "excludes": ["**/*$*"], "fork_count": 1, "reuse_forks": True, "reruns": 0,
        "skip_tests": False, "fail_if_no_tests": False, "junit_parallel": False,
        "geo_benchmark_opt_in": geo_opt_in, "realtime_load_opt_in": False,
    }


def configuration(work, version):
    # shortcut: record the verified default configuration; review the mapping if the CI
    # lifecycle adds selectors, Surefire overrides or another test plugin.
    path = work / "effective-pom.xml"
    try:
        path.unlink(missing_ok=True)
        maven_probe("effective_pom", *VERIFY_ARGS[:-1], EFFECTIVE_POM_GOAL, f"-Doutput={path}",
                    timeout=EFFECTIVE_POM_TIMEOUT)
        try:
            pom = ET.parse(path).getroot()
        except (OSError, ET.ParseError):
            raise ConfigurationError("configuration_xml_error") from None
        plugins = {p.findtext("{*}artifactId"): p for p in pom.findall("{*}build/{*}plugins/{*}plugin")}
        surefire = plugins.get("maven-surefire-plugin")
        properties = pom.find("{*}properties")
        if pom.tag != "{http://maven.apache.org/POM/4.0.0}project" or surefire is None or properties is None:
            raise ConfigurationError("configuration_unsupported")
        executions = surefire.findall("{*}executions/{*}execution")
        if (
            surefire.findtext("{*}version") != SUREFIRE_VERSION or version not in {None, SUREFIRE_VERSION}
            or "maven-failsafe-plugin" in plugins or len(executions) != 1
            or executions[0].findtext("{*}id") != "default-test"
            or executions[0].findtext("{*}phase") != "test"
            or [goal.text for goal in executions[0].findall("{*}goals/{*}goal")] != ["test"]
            or surefire.findall(".//{*}configuration")
            or surefire.findall("{*}dependencies/{*}dependency")
            or any(Path(".mvn", name).exists() for name in ("maven.config", "jvm.config", "extensions.xml"))
            or any(Path("src").rglob("junit-platform.properties"))
            or set(os.environ.get("MAVEN_ARGS", "").split()) - MAVEN_LOGGING_FLAGS
            or any(os.environ.get(key) for key in ("MAVEN_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"))
            or any(p.tag.split("}")[-1].startswith(("surefire.", "junit.jupiter.", "maven.test."))
                   or p.tag.split("}")[-1] in {"test", "skipTests", "forkCount", "reuseForks", "taxido.rt02.load"}
                   for p in properties)
        ):
            raise ConfigurationError("configuration_unsupported")
        return default_configuration(os.environ.get("TAXIDO_GEO_BENCHMARK") == "yes")
    finally:
        path.unlink(missing_ok=True)


def toolchain():
    observed = {}
    probes = {
        "java": (("java", "-version"), rf'^openjdk version "({VERSION})"'),
        "maven": ((*maven_command(), "-version"), rf"Apache Maven ({VERSION})(?: |$)"),
        "docker_server": (("docker", "version", "--format", "{{.Server.Version}}"), rf"^({VERSION})$"),
    }
    for key, (args, pattern) in probes.items():
        try:
            output = re.sub(r"\x1b\[[0-9;]*m", "", command(*args))
            match = re.search(pattern, output)
            observed[key] = match[1] if match else None
        except (OSError, subprocess.SubprocessError):
            observed[key] = None
    image_release = os.environ.get("ImageVersion")
    if image_release is not None:
        observed["runner_image_release"] = image_release if re.fullmatch(IMAGE_RELEASE, image_release, re.ASCII) else None
    return {**observed, "runner_image": "ubuntu-24.04", "java_distribution": "temurin"}


def export(work, identity, outcome, cache, source=REPORTS, classes=TEST_CLASSES, cancelled=False,
           *, shard=None, shard_configuration=None, shard_toolchain=None):
    if json.loads((work / "provenance.json").read_text(encoding="utf-8")) != identity:
        raise ValueError("Source or attempt changed after preparing evidence")
    output = work / "export"
    output.mkdir()
    legacy = output / "failure" if outcome == "failure" else None
    if legacy:
        legacy.mkdir()
    log = work / "maven.log"
    version, junit_platform, summary, terminal = maven_log(log)
    log.unlink(missing_ok=True)
    try:
        if shard:
            symbols = defaultdict(set)
            for owner, class_name, method in shard["expected"]:
                symbols[owner]
                symbols[class_name].add(method)
        else:
            symbols = test_symbols(classes) if source.is_dir() else {}
    except (OSError, subprocess.SubprocessError):
        symbols = {}
    suites, counts, issues = inventory(source, symbols, legacy, shard=bool(shard))
    config = None
    if outcome in {"success", "failure"}:
        try:
            if shard:
                # The shard verifies its effective POM against discovery before invoking Maven.
                if version != SUREFIRE_VERSION or shard_configuration != default_configuration(False):
                    raise ConfigurationError("configuration_unsupported")
                config = {**shard_configuration, "selection": "shard_manifest", "verify_arguments": shard["arguments"]}
            else:
                config = configuration(work, version)
        except ConfigurationError as error:
            config = None
            issues[str(error)] = 1
    else:
        issues["configuration_not_checked"] = 1
    if suites and not junit_platform:
        issues["provider_unconfirmed"] = 1
    if not suites:
        issues["no_valid_suites"] = 1
    if summary is None or summary != counts:
        issues["surefire_total_unconfirmed"] = 1
    if outcome in {"success", "failure"} and terminal != outcome:
        issues["verify_completion_unconfirmed"] = 1
    if outcome in {"skipped", "cancelled"} or (cancelled and terminal != outcome):
        issues["verify_not_completed"] = 1
    if outcome == "success" and (counts["failed"] or counts["error"]):
        issues["unexpected_verify_success"] = 1
    if cancelled and terminal != outcome:
        state = "cancelled"
    elif outcome == "failure" and not version and not suites:
        state = "failed_before_tests" if terminal == "failure" else "failure_without_test_evidence"
    elif outcome == "failure" and (counts["error"] or counts["failed"]):
        state = "test_error" if counts["error"] else "test_failure"
    else:
        state = outcome
    if legacy:
        (legacy / "README.txt").write_text(
            f"Sanitized Surefire reports: {len(suites)}.\n"
            "See backend telemetry for evidence completeness. Diagnostic content omitted.\n",
            encoding="utf-8",
        )
    tools = None
    if outcome in {"success", "failure"}:
        tools = shard_toolchain if shard else toolchain()
        if not tools or any(value is None for value in tools.values()):
            issues["toolchain_unverified"] = 1
    document = {
        "schema_version": 2 if shard else 1, "source": identity,
        "toolchain": tools,
        "cache": {"maven_dependencies": cache}, "test_configuration": config,
        "maven_verify": {"outcome": outcome, "state": state, "surefire_totals": summary},
        "evidence": {"status": "incomplete" if issues else "complete", "issues": issues,
                     "expected_discovery": "manifest" if shard else "not_measured"},
        "observed": {"suite_count": len(suites), "invocations": sum(counts.values()), "counts": counts,
                     "elapsed_suite_seconds": float(sum(Decimal(str(s["elapsed_seconds"])) for s in suites)),
                     "suites": suites},
    }
    if shard:
        document["shard"] = shard
        document["maven_execution"] = {**document.pop("maven_verify"), "lifecycle": shard["lifecycle"]}
    (output / "telemetry.json").write_text(json.dumps(document, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    return document


if __name__ == "__main__":
    try:
        identity = provenance(os.environ)
        work = Path(os.environ["RUNNER_TEMP"]) / f"backend-surefire-{identity['run_id']}-{identity['run_attempt']}"
        if sys.argv[1] == "prepare":
            prepare(work, identity, REPORTS)
        else:
            outcome = checked(os.environ["VERIFY_OUTCOME"], r"success|failure|cancelled|skipped")
            cache = {"true": "hit", "false": "miss", "": "unknown"}[os.environ["MAVEN_CACHE_HIT"]]
            telemetry = export(work, identity, outcome, cache, cancelled=os.environ["JOB_CANCELLED"] == "true")
            print(f"Surefire evidence: {telemetry['evidence']['status']}.")
    except (ValueError, KeyError, OSError, subprocess.SubprocessError):
        raise SystemExit("Cannot publish Surefire telemetry for this checkout and run attempt.") from None
