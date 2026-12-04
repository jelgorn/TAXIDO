"""Discover, partition, execute, and verify TAXIDO backend shadow shards."""

import csv
import hashlib
import json
import math
import os
import re
import statistics
import subprocess
import sys
import time
from pathlib import Path
from shutil import copyfile

import surefire_telemetry as sf
from package_backend import packaged_jar_valid


SCRIPTS = Path(__file__).resolve().parent
ROOTS = {"a": "verify", "b": "test"}
# Only shard A packages and uploads the candidate JAR. Warm candidate uploads took about four seconds.
PACKAGING_SHARD_OVERHEAD_MS = 4_000
BASE_ARGS = sf.VERIFY_ARGS[:-1]
OPTS = {
    ("eu.taxido.backend.GeographicDatabaseBenchmarkTest",) * 2 + ("compareDiscoveryAndAcceptedGpsWrites",),
    ("eu.taxido.backend.RealtimeDeliveryIntegrationTest",) * 2
    + ("measuresTwoHundredAndFourHundredConcurrentDriverStreams",),
}
SHA256 = r"[0-9a-f]{64}"
MAVEN_LINE = re.compile(
    r"\[INFO\] (?:--- surefire:[0-9.]+:test \(default-test\) @ taxido-backend ---|Results:|"
    r"BUILD (?:SUCCESS|FAILURE)|Using auto detected provider "
    r"org\.apache\.maven\.surefire\.junitplatform\.JUnitPlatformProvider)"
    r"|\[(?:INFO|ERROR|WARNING)\] Tests run: [0-9]+, Failures: [0-9]+, Errors: [0-9]+, Skipped: [0-9]+"
)
COMPILER_LINE = re.compile(r"\[INFO\] --- compiler:[0-9.]+:(?:compile|testCompile) "
                           r"\(default-(?:compile|testCompile)\) @ taxido-backend ---")
STARTUP_TIMES = {
    "Testcontainers image startup": re.compile(r"\bContainer .{1,140}? started in PT(?:(\d{1,3})M)?(\d{1,4}(?:\.\d{1,9})?)S"),
    "Spring context startup": re.compile(r"\bStarted [\w.$]+ in (\d{1,4}(?:\.\d{1,9})?) seconds"),
    "Flyway migration execution": re.compile(r"Successfully applied \d+ migrations? .{0,180}?"
                                              r"\(execution time (\d{1,3}):(\d\d(?:\.\d{1,9})?)s\)"),
}


class ContractError(ValueError):
    pass


def require(condition, reason):
    if not condition:
        raise ContractError(reason)


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")


def digest(value):
    return hashlib.sha256(canonical(value)).hexdigest()


def file_digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_json(path):
    def unique_object(items):
        require(len(dict(items)) == len(items), "Duplicate JSON key")
        return dict(items)

    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object)


def write_json(path, value):
    path.write_bytes(canonical(value) + b"\n")


def weights():
    with (SCRIPTS / "backend-suite-times.csv").open(newline="", encoding="utf-8") as stream:
        return {sf.checked(row["class"], sf.CLASS): int(row["milliseconds"]) for row in csv.DictReader(stream)}


def partition(tests, timings):
    owners = {row[0] for row in tests}
    require(len(owners) >= 2, "Two nonempty shards require at least two test owners")
    fallback = max(1, int(statistics.median(timings.values())))
    weight = {owner: max(1, timings.get(owner, fallback)) for owner in owners}
    shards = {key: [] for key in ROOTS}
    totals = dict.fromkeys(ROOTS, 0)
    totals["a"] = PACKAGING_SHARD_OVERHEAD_MS
    # Keep both shards nonempty even when every suite costs less than packaging.
    for owner in sorted(owners, key=lambda name: (-weight[name], name)):
        shard = min(ROOTS, key=lambda key: (bool(shards[key]), totals[key], key))
        shards[shard].append(owner)
        totals[shard] += weight[owner]
    return {key: sorted(owners) for key, owners in shards.items()}


def test_inventory(tests):
    require(isinstance(tests, list) and tests and tests == sorted(tests), "Invalid discovery inventory")
    identities = set()
    for owner, class_name, method, kind in tests:
        sf.checked(owner, sf.CLASS)
        sf.checked(class_name, sf.CLASS)
        sf.checked(method, sf.METHOD)
        require("$" not in owner and class_name.split("$", 1)[0] == owner, "Unassignable test owner")
        require(kind in {"single", "generated"}, "Unknown discovery descriptor")
        key = (owner, class_name, method)
        require(key not in identities, "Duplicate or ambiguous discovered method")
        identities.add(key)
    return identities


def manifest(tests, source, config, tools, classpath_sha, timings):
    test_inventory(tests)
    value = {
        "schema_version": 1, "source": source, "configuration": config, "toolchain": tools,
        "test_classpath_sha256": classpath_sha, "tests": tests, "discovery_sha256": digest(tests),
        "partition": partition(tests, timings), "timings_sha256": digest(timings),
    }
    return {**value, "manifest_sha256": digest(value)}


def validate_manifest(value, source, timings):
    require(value["source"] == source, "Stale discovery source or run attempt")
    sf.checked(value["test_classpath_sha256"], SHA256)
    expected = manifest(value["tests"], source, value["configuration"], value["toolchain"],
                        value["test_classpath_sha256"], timings)
    require(value == expected, "Invalid discovery digest or partition")
    config = value["configuration"]
    require(config == sf.default_configuration(False), "Unapproved discovery configuration")
    tools = value["toolchain"]
    require(set(tools) == {"java", "maven", "docker_server", "runner_image", "java_distribution",
                          "runner_image_release"} and tools["runner_image"] == "ubuntu-24.04"
            and tools["java_distribution"] == "temurin", "Unapproved discovery toolchain")
    for key in ("java", "maven", "docker_server"):
        sf.checked(tools[key], sf.VERSION)
    sf.checked(tools["runner_image_release"], sf.IMAGE_RELEASE)
    require(tools["java"].startswith("21."), "Expected Java 21")


def selection(value, shard):
    owners = value["partition"][shard]
    require(owners and owners == sorted(set(owners)), "Invalid shard selection")
    # Slash-qualified exact paths use Surefire's class selector without a method or wildcard.
    selector = "-Dtest=" + ",".join(sf.checked(owner, sf.CLASS).replace(".", "/") + ".java" for owner in owners)
    return {
        "id": shard, "manifest_sha256": value["manifest_sha256"], "classes": owners,
        "expected": [row[:3] for row in value["tests"] if row[0] in owners],
        "test_classpath_sha256": value["test_classpath_sha256"], "lifecycle": ROOTS[shard],
        "arguments": [*BASE_ARGS, ROOTS[shard], selector],
    }


def verified_configuration(work):
    started = time.monotonic()
    try:
        config = sf.configuration(work, None)
    except sf.ConfigurationError as error:
        raise ContractError(str(error)) from None
    require(not config["geo_benchmark_opt_in"] and not config["realtime_load_opt_in"],
            "Unapproved effective Surefire configuration")
    print(f"Effective POM validation: {time.monotonic() - started:.2f} seconds.")
    return config


def toolchain():
    tools = sf.toolchain()
    require(tools.get("runner_image_release") and all(tools.values()) and tools["java"].startswith("21."),
            "Unverified toolchain")
    require(sf.command("docker", "info", "--format", "{{.OSType}}") == "linux", "Expected Linux Docker")
    return tools


def mvn(stage, *args):
    return sf.maven_probe(stage, *BASE_ARGS, *args, timeout=480)


def dependencies(work, compile_tests=False):
    started = time.monotonic()
    classpath = work / "test-classpath"
    goals = ["test-compile"] if compile_tests else []
    mvn("compile_classpath" if compile_tests else "classpath", *goals,
        "dependency:build-classpath", f"-Dmdep.outputFile={classpath}")
    jars = [Path(path) for path in classpath.read_text(encoding="utf-8").strip().split(os.pathsep)]
    fingerprint = digest([[path.name, file_digest(path)] for path in jars])
    phase = "Test compilation and classpath" if compile_tests else "Test classpath"
    print(f"{phase}: {time.monotonic() - started:.2f} seconds.")
    return jars, fingerprint


def discover(work, source):
    config = verified_configuration(work)
    tools = toolchain()
    jars, fingerprint = dependencies(work, compile_tests=True)
    engine, = [path for path in jars if path.name.startswith("junit-platform-engine-")]
    version = sf.checked(engine.parent.name, sf.VERSION)
    repository = engine.parents[5]
    require(engine.relative_to(repository).as_posix()
            == f"org/junit/platform/junit-platform-engine/{version}/junit-platform-engine-{version}.jar",
            "Unverified JUnit platform dependency")
    common = "maven-surefire-common"
    launcher = "junit-platform-launcher"
    mvn("surefire_dependency", "dependency:get", f"-Dartifact=org.apache.maven.surefire:{common}:{sf.SUREFIRE_VERSION}")
    mvn("launcher_dependency", "dependency:get", f"-Dartifact=org.junit.platform:{launcher}:{version}")
    extras = [
        repository / group / artifact / revision / f"{artifact}-{revision}.jar"
        for group, artifact, revision in [
            ("org/apache/maven/surefire", name, sf.SUREFIRE_VERSION)
            for name in (common, "surefire-api", "surefire-shared-utils")
        ] + [("org/junit/platform", launcher, version)]
    ]
    require(all(path.is_file() for path in extras), "Discovery dependencies unavailable")
    test_classes = sf.TEST_CLASSES
    require(not any(test_classes.rglob("junit-platform.properties")), "Unapproved JUnit configuration")
    rows = work / "discovery.tsv"
    sf.command("java", "-cp", os.pathsep.join(map(str, [test_classes, Path("target/classes"), *jars, *extras])),
               str(SCRIPTS / "DiscoverBackendTests.java"), str(test_classes), str(rows),
               ",".join(config["includes"]), ",".join(config["excludes"]))
    tests = [line.split("\t") for line in rows.read_text(encoding="utf-8").splitlines()]
    write_json(work / "manifest.json", manifest(tests, source, config, tools, fingerprint, weights()))
    print(f"Discovered {len({row[0] for row in tests})} test owners and {len(tests)} method identities.")


def execute(work, value, source, shard):
    selected = selection(value, shard)
    config = verified_configuration(work)
    tools = toolchain()
    _, fingerprint = dependencies(work)
    require(config == value["configuration"] and tools == value["toolchain"]
            and fingerprint == value["test_classpath_sha256"], "Shard execution inputs differ from discovery")
    identity = {**source, "job": f"backend-shard-{shard}"}
    evidence = work / "surefire"
    sf.prepare(evidence, identity, sf.REPORTS)
    startup_seconds = dict.fromkeys(STARTUP_TIMES, 0.0)
    with (evidence / "maven.log").open("w", encoding="utf-8") as log:
        with subprocess.Popen([*sf.maven_command(), *selected["arguments"]], stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                clean = re.sub(r"\x1b\[[0-9;]*m", "", line).strip()
                if MAVEN_LINE.fullmatch(clean):
                    print(clean, flush=True)
                    print(clean, file=log)
                elif COMPILER_LINE.fullmatch(clean):
                    print(clean, flush=True)
                for phase, pattern in STARTUP_TIMES.items():
                    match = pattern.search(clean)
                    if match:
                        minutes, seconds = (None, match[1]) if pattern.groups == 1 else match.groups()
                        startup_seconds[phase] += 60 * int(minutes or 0) + float(seconds)
            result = process.wait()
    for phase, duration in startup_seconds.items():
        print(f"{phase} (sum of logged durations): {duration:.2f} seconds.")
    if result == 0 and shard == "a":
        jar = Path("target/taxido-backend-0.1.0-SNAPSHOT.jar")
        require(packaged_jar_valid(jar), "Packaged migration or provider guard failed")
        candidate = work / "candidate"
        candidate.mkdir()
        copyfile(jar, candidate / "backend.jar")
        sha = file_digest(candidate / "backend.jar")
        (candidate / "SHA256SUMS").write_bytes(f"{sha}  backend.jar\n".encode())
        (candidate / "provenance.txt").write_bytes(f"tested_checkout={source['checkout_sha']}\n".encode())
    else:
        sha = None
    selected["candidate_sha256"] = sha
    cache = sf.checked(os.environ["MAVEN_DEPENDENCY_CACHE"], r"hit|miss")
    started = time.monotonic()
    telemetry = sf.export(evidence, identity, "failure" if result else "success", cache,
                          shard=selected, shard_configuration=config, shard_toolchain=tools)
    print(f"Surefire evidence export: {time.monotonic() - started:.2f} seconds.")
    if not result and telemetry["evidence"]["status"] == "complete":
        try:
            shard_inventory(telemetry["observed"], value, shard)
        except ContractError:
            telemetry["evidence"]["status"] = "incomplete"
            telemetry["evidence"]["issues"]["shard_inventory_unconfirmed"] = 1
    write_json(work / "telemetry.json", telemetry)
    if result:
        raise SystemExit(result)
    require(telemetry["evidence"]["status"] == "complete", "Incomplete shard telemetry")


def result_counts(value):
    require(set(value) == set(sf.STATUSES) and all(type(n) is int and n >= 0 for n in value.values()),
            "Invalid invocation counts")
    require(not value["failed"] and not value["error"], "Shard has failed tests")
    return value


def observed(value, with_ordinals):
    inventory = {}
    totals = dict.fromkeys(sf.STATUSES, 0)
    suites = value["suites"]
    require(value["suite_count"] == len(suites) and len({suite["class"] for suite in suites}) == len(suites),
            "Missing or duplicate observed suite")
    for suite in suites:
        owner = sf.checked(suite["class"], sf.CLASS)
        counts = dict.fromkeys(sf.STATUSES, 0)
        for method in suite["methods"]:
            key = (owner, sf.checked(method["class"], sf.CLASS), sf.checked(method["method"], sf.METHOD))
            multiplicity = result_counts(method["counts"])
            invocations = sum(multiplicity.values())
            require(key not in inventory and invocations > 0 and invocations == method["invocations"],
                    "Duplicate identity or invalid multiplicity")
            require(math.isfinite(method["elapsed_seconds"]) and method["elapsed_seconds"] >= 0,
                    "Invalid method duration")
            if with_ordinals:
                indexes = method["ordinals"]
                require(len(indexes) == invocations and all(type(index) is int for index in indexes)
                        and (indexes == [0] or all(index == i for i, index in enumerate(indexes, 1))),
                        "Duplicate or noncontiguous invocation ordinal")
            for status, number in multiplicity.items():
                counts[status] += number
            inventory[key] = multiplicity
        require(suite["counts"] == counts and suite["invocations"] == sum(counts.values()) > 0,
                "Observed suite does not reconcile")
        require(math.isfinite(suite["elapsed_seconds"]) and suite["elapsed_seconds"] >= 0,
                "Invalid suite duration")
        for status, number in counts.items():
            totals[status] += number
    require(value["counts"] == totals and value["invocations"] == sum(totals.values()),
            "Observed execution does not reconcile")
    return inventory


def shard_inventory(execution, value, shard):
    selected = selection(value, shard)
    kinds = {tuple(row[:3]): row[3] for row in value["tests"] if row[0] in selected["classes"]}
    ran = observed(execution, with_ordinals=True)
    require(ran.keys() == kinds.keys(), "Missing or unexpected shard identity")
    for suite in execution["suites"]:
        for method in suite["methods"]:
            key = (suite["class"], method["class"], method["method"])
            require((method["ordinals"] == [0]) == (kinds[key] == "single"),
                    "Invocation ordinals do not match the discovered descriptor")
            counts = ran[key]
            expected_skip = int(key in OPTS)
            require(counts["skipped"] == expected_skip and (not expected_skip or counts["passed"] == 0),
                    "Unexpected skip state")
    return ran


def prove(value, source, timings, evidence, candidate, statuses):
    require(statuses == {"discovery": "success", "shards": "success"}, "Required jobs did not succeed")
    validate_manifest(value, source, timings)
    all_tests = test_inventory(value["tests"])
    union = {}
    for shard in ROOTS:
        doc = evidence[shard]
        selected = selection(value, shard)
        sha = doc["shard"]["candidate_sha256"]
        require(doc["schema_version"] == 2 and doc["shard"] == {**selected, "candidate_sha256": sha}
                and doc["source"] == {**source, "job": f"backend-shard-{shard}"}, "Shard identity mismatch")
        require(doc["evidence"] == {"status": "complete", "expected_discovery": "manifest", "issues": {}},
                "Incomplete shard evidence")
        require(doc["toolchain"] == value["toolchain"]
                and doc["cache"]["maven_dependencies"] in {"hit", "miss"}
                and doc["test_configuration"] == {**value["configuration"], "selection": "shard_manifest",
                                                  "verify_arguments": selected["arguments"]},
                "Shard execution inputs differ from manifest")
        require(doc["maven_execution"] == {
            "outcome": "success", "state": "success", "lifecycle": selected["lifecycle"],
            "surefire_totals": doc["observed"]["counts"],
        }, "Shard Maven lifecycle did not complete successfully")
        ran = shard_inventory(doc["observed"], value, shard)
        require(not union.keys() & ran.keys(), "Overlapping shard identities")
        union.update(ran)
        if shard == "a":
            jar = candidate / "backend.jar"
            sf.checked(sha, SHA256)
            require({item.name for item in candidate.iterdir()} == {"backend.jar", "SHA256SUMS", "provenance.txt"}
                    and not any(item.is_symlink() or not item.is_file() for item in candidate.iterdir())
                    and (candidate / "SHA256SUMS").read_bytes() == f"{sha}  backend.jar\n".encode()
                    and (candidate / "provenance.txt").read_bytes() == f"tested_checkout={source['checkout_sha']}\n".encode()
                    and file_digest(jar) == sha and packaged_jar_valid(jar), "Candidate guard or provenance mismatch")
        else:
            require(sha is None, "Shard B supplied a candidate")
    require(union.keys() == all_tests and OPTS <= union.keys(), "Incomplete backend inventory")
    return union


def main():
    mode, location, *args = sys.argv[1:]
    source = sf.provenance(os.environ)
    del source["job"]
    require(source["event"] == "workflow_dispatch" and os.environ["GITHUB_REF_TYPE"] == "branch"
            and os.environ["GITHUB_REF"] != "refs/heads/main", "Shadow sharding requires a non-main dispatch")
    work = Path(location)
    if mode == "discover":
        work.mkdir()
        discover(work, source)
    elif mode == "execute":
        value = read_json(work / "manifest.json")
        validate_manifest(value, source, weights())
        execute(work, value, source, args[0])
    elif mode == "prove":
        statuses = {"discovery": os.environ["DISCOVERY_RESULT"], "shards": os.environ["SHARDS_RESULT"]}
        require(statuses == {"discovery": "success", "shards": "success"}, "Required jobs did not succeed")
        value = read_json(work / "manifest.json")
        evidence = {shard: read_json(work / shard / "telemetry.json") for shard in ROOTS}
        inventory = prove(value, source, weights(), evidence, work / "candidate", statuses)
        report = {"schema_version": 1, "source": source, "status": "passed",
                  "manifest_sha256": value["manifest_sha256"],
                  "jar_sha256": evidence["a"]["shard"]["candidate_sha256"],
                  "method_identities": len(inventory),
                  "shards": {shard: {"classes": len(value["partition"][shard]),
                                     "counts": evidence[shard]["observed"]["counts"]} for shard in ROOTS}}
        write_json(work / "proof.json", report)
        print(f"Backend proof passed for {len(inventory)} method identities.")
    else:
        raise ValueError("Unknown sharding command")


if __name__ == "__main__":
    try:
        main()
    except ContractError as error:
        raise SystemExit(str(error)) from None
    except (ValueError, KeyError, TypeError, IndexError, OSError, StopIteration, subprocess.SubprocessError):
        raise SystemExit("Backend sharding could not verify the required inputs or evidence.") from None
