"""Prove that every backend shard ran before its coverage is shown as the backend's coverage.

collect <shard> <directory>   in a shard job, after a successful verify
verify <directory>            in the results job; fails unless the shards together ran every test class
"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]


def expected_shards(root):
    return {path.stem for path in (root / ".github/test-shards").glob("*.txt")} | {"rest"}


def expected_classes(root):
    """The classes Surefire's default patterns select."""
    sources = root / "backend/src/test/java"
    return {path.relative_to(sources).with_suffix("").as_posix().replace("/", ".")
            for path in sources.rglob("*.java")
            if path.stem.startswith("Test") or path.stem.endswith(("Test", "Tests", "TestCase"))}


def listed_classes(root, shard):
    lines = (root / f".github/test-shards/{shard}.txt").read_text().splitlines()
    return {line.removesuffix(".java").replace("/", ".") for line in lines if line}


def collect(shard, out, target, sha):
    out.mkdir(parents=True, exist_ok=True)
    classes, tests, skipped = set(), 0, 0
    for report in (target / "surefire-reports").glob("TEST-*.xml"):
        suite = ElementTree.parse(report).getroot()
        classes.add(report.stem.removeprefix("TEST-").split("$")[0])
        tests += int(suite.get("tests", 0))
        skipped += int(suite.get("skipped", 0))
    if not (target / "jacoco.exec").is_file() or not (target / "jacoco.exec").stat().st_size:
        raise SystemExit("This shard produced no coverage data")
    shutil.copy(target / "jacoco.exec", out / "jacoco.exec")
    (out / "shard.json").write_text(json.dumps(
        {"shard": shard, "sha": sha, "tests": tests, "skipped": skipped, "classes": sorted(classes)}))


def problems(results, root, sha):
    """results: the shard.json documents of the downloaded shards."""
    found = []
    shards = [result["shard"] for result in results]
    if sorted(shards) != sorted(expected_shards(root)):
        found.append(f"shards present {sorted(shards)}, required {sorted(expected_shards(root))}")
    ran = {}
    for result in results:
        if result["sha"] != sha:
            found.append(f"shard {result['shard']} tested {result['sha']}, not {sha}")
        if not result["tests"]:
            found.append(f"shard {result['shard']} ran no test")
        for name in result["classes"]:
            ran.setdefault(name, []).append(result["shard"])
    missing = expected_classes(root) - set(ran)
    if missing:
        found.append("test classes without a result: " + ", ".join(sorted(missing)))
    found += [f"{name} ran in shards {where}" for name, where in sorted(ran.items()) if len(where) > 1]
    for result in results:
        if result["shard"] != "rest" and result["shard"] in expected_shards(root):
            lost = listed_classes(root, result["shard"]) - set(result["classes"])
            if lost:
                found.append(f"shard {result['shard']} did not run " + ", ".join(sorted(lost)))
    return found


def coverage(report):
    totals = {counter.get("type"): (int(counter.get("covered")), int(counter.get("missed")))
              for counter in ElementTree.parse(report).getroot().findall("counter")}
    return ", ".join(f"{kind.lower()} {100 * covered / (covered + missed):.1f} % ({covered}/{covered + missed})"
                     for kind, (covered, missed) in totals.items() if kind in ("LINE", "BRANCH", "METHOD", "CLASS"))


def main(argv):
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if argv[0] == "collect":
        collect(argv[1], Path(argv[2]), ROOT / "backend/target", sha)
        return
    if argv[0] == "summary":
        lines = [f"## Backend coverage of {sha}", "", "All shards. " + coverage(Path(argv[1]))]
    else:
        results = [json.loads(path.read_text()) for path in sorted(Path(argv[1]).rglob("shard.json"))]
        found = problems(results, ROOT, sha)
        if found:
            raise SystemExit("Backend test results are incomplete:\n- " + "\n- ".join(found))
        lines = [f"All {len(results)} shards of {sha}: {sum(r['tests'] for r in results)} tests, "
                 f"{sum(r['skipped'] for r in results)} skipped."]
    print("\n".join(lines))
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            print("\n".join(lines), file=summary)


if __name__ == "__main__":
    main(sys.argv[1:])
