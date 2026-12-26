"""Flag PR changes that weaken tests or checks.

This reads the diff only. It is a tripwire, not a security boundary: a PR can also edit this file or the workflow.
A blocking finding is lifted by a commit message line in the PR: CI-Exception: <rule> <reason>
"""
import collections
import os
import re
import subprocess
import sys

MIGRATIONS = "backend/src/main/resources/db/migration/"
MIGRATION = re.compile(re.escape(MIGRATIONS) + r"V(\d+)__[^/]+\.sql$")
TEST_FILE = re.compile(r"(^|/)(src/(test|androidTest)/|web/tests/)|(^|/)test_[^/]+\.py$")
JVM_TEST = r"(^|/)src/(test|androidTest)/.*\.(java|kt)$"
WEB_TEST = r"^web/tests/.*\.[cm]?[jt]sx?$"
BUILD = r"(^\.github/workflows/|(^|/)pom\.xml$|\.gradle(\.kts)?$|gradle\.properties$|(^|/)package\.json$|\.ps1$|\.config\.[cm]?[jt]s$)"
WORKFLOW = r"^\.github/workflows/"

# (rule, blocking, path pattern, pattern of an added line, message)
LINE_RULES = (
    ("disabled-test", True, JVM_TEST, r"@(Disabled|Ignore)\b(?!If)", "test switched off"),
    ("disabled-test", True, WEB_TEST,
     r"\b(test|it|describe)(\.describe)?\.(skip|fixme|only)\s*\(\s*(['\"`]|$)|\b(x?it|test|describe)\.only\b|\bx(it|describe)\s*\(",
     "test switched off or focused"),
    ("skipped-build", True, BUILD,
     r"-DskipTests|maven\.test\.skip|<skip(Tests|ITs)?>\s*true|testFailureIgnore|test\.failure\.ignore|rerunFailingTestsCount"
     r"|(^|\s)(-x|--exclude-task)\s+\S*([Tt]est|[Ll]int)|passWithNoTests", "tests skipped or failures hidden"),
    ("disabled-check", True, BUILD,
     r"continue-on-error:\s*(?!false)|\bif:\s*(\$\{\{\s*)?false\b|ignoreFailures\s*=\s*true|abortOnError\s*=\s*false"
     r"|ignoreBuildErrors\s*:\s*true|ignoreDuringBuilds\s*:\s*true", "lint, type, security or CI check switched off"),
    ("disabled-check", True, r"^web/.*\.[cm]?[jt]sx?$", r"@ts-nocheck|/\*\s*eslint-disable\s*\*/",
     "lint or type check switched off for a whole file"),
    ("conditional-skip", False, JVM_TEST, r"@(Enabled|Disabled)If|\bassume(True|False|That)\s*\(", "conditional test skip"),
    ("conditional-skip", False, WEB_TEST, r"\b(test|it)\.(skip|fixme)\s*\(\s*[^'\"`\s)]", "conditional test skip"),
    ("retry-timeout", False, BUILD + "|" + JVM_TEST + "|" + WEB_TEST,
     r"@(Timeout|RepeatedTest)\b|timeout-minutes|--(test-)?timeout|--retries|\b(retries|timeout)\s*:\s*\d"
     r"|\btest\.(setTimeout|slow)\b|forkedProcessTimeout", "retry or timeout changed"),
    ("suppression", False, r"\.(java|kt|[cm]?[jt]sx?)$", r"eslint-disable|@ts-(ignore|expect-error)|@SuppressLint",
     "warning suppressed"),
)
TEST_DECLARATION = re.compile(r"@(Test|ParameterizedTest|RepeatedTest|TestFactory)\b|^\s*(test|it)\s*\(\s*['\"`]|^\s*def test_")


def parse(diff):
    """Return {path: (added lines, removed lines)} of a unified diff without renames."""
    files, path, in_hunk = {}, None, False
    for line in diff.split("\n"):
        if line.startswith("diff --git "):
            path, in_hunk = None, False
        elif not in_hunk and line.startswith(("--- a/", "+++ b/")):
            path = line[6:].rstrip("\t")
            files.setdefault(path, ([], []))
        elif line.startswith("@@"):
            in_hunk = True
        elif in_hunk and path and line.startswith(("+", "-")):
            files[path][line.startswith("-")].append(line[1:])
    return files


def inspect(files, status, base_migrations):
    """files from parse(); status {path: A|M|D}; base_migrations: versions present in the base revision."""
    findings = []
    for rule, blocking, paths, pattern, message in LINE_RULES:
        # A line that only moved, inside a file or between files, is not a new one.
        removed = collections.Counter(line.strip() for path, (_, gone) in files.items()
                                      if re.search(paths, path) for line in gone)
        for path, (added, _) in files.items():
            if not re.search(paths, path):
                continue
            for line in added:
                if re.search(pattern, line):
                    if removed[line.strip()]:
                        removed[line.strip()] -= 1
                    else:
                        findings.append((rule, blocking, path, f"{message}: {line.strip()[:160]}"))
    newest, seen = max(base_migrations, default=0), set()
    for path, state in sorted(status.items()):
        match = MIGRATION.match(path)
        if path.startswith(MIGRATIONS) and state != "A":
            findings.append(("applied-migration", True, path, "a migration on main was changed or removed"))
        elif match:
            version = int(match[1])
            if version <= newest or version in seen:
                findings.append(("migration-version", True, path,
                                 f"version {version} is taken or older than V{newest} on main"))
            seen.add(version)
        if state == "D" and TEST_FILE.search(path):
            findings.append(("deleted-test-file", False, path, "test file removed"))
        if path.startswith(".github/"):
            findings.append(("ci-change", False, path, "CI workflow, script or shard list changed"))
    count = [sum(bool(TEST_DECLARATION.search(line)) for path, lines in files.items() if TEST_FILE.search(path)
                 for line in lines[side]) for side in (0, 1)]
    if count[1] > count[0]:
        findings.append(("fewer-tests", False, "", f"{count[1]} test declarations removed, {count[0]} added"))
    return findings


def exceptions(messages):
    """Rules excused by a commit message line 'CI-Exception: <rule> <reason>'. A bare rule name excuses nothing."""
    return dict(re.findall(r"^CI-Exception:[ \t]*([a-z-]+)[ \t]+(\S.*)$", messages, re.MULTILINE))


def git(*args):
    return subprocess.check_output(["git", "-c", "core.quotepath=false", *args]).decode("utf-8", "replace")


def main():
    if os.environ.get("GITHUB_EVENT_NAME") == "workflow_dispatch":
        print("No pull request to compare.")
        return 0
    base, head = os.environ["PR_BASE_SHA"], os.environ["PR_HEAD_SHA"]
    span = f"{base}...{head}"
    files = parse(git("diff", "--unified=0", "--no-renames", "--no-color", "--no-ext-diff", span, "--"))
    fields = git("diff", "--name-status", "--no-renames", "-z", span, "--").split("\0")
    status = dict(zip(fields[1::2], fields[0::2]))
    merge_base = git("merge-base", base, head).strip()
    names = git("ls-tree", "--name-only", merge_base, MIGRATIONS).split("\n") + \
        git("ls-tree", "--name-only", base, MIGRATIONS).split("\n")
    # A version added on main after this branch started counts too.
    findings = inspect(files, status, [int(m[1]) for m in map(MIGRATION.match, names) if m])
    excused = exceptions(git("log", "--format=%B", f"{base}..{head}"))
    report, failed = ["## Quality guard", ""], False
    for rule, blocking, path, message in findings:
        reason = excused.get(rule)
        level = "BLOCKED" if blocking and not reason else "excused" if blocking else "review"
        failed |= level == "BLOCKED"
        report.append(f"- **{level}** `{rule}` {path}: {message}" + (f" (reason: {reason})" if blocking and reason else ""))
        kind = "error" if level == "BLOCKED" else "warning"
        where = f"file={path.replace(',', '%2C')}," if path else ""
        print(f"::{kind} {where}title={rule}::{message.replace('%', '%25')}")
    if not findings:
        report.append("No risky change found.")
    if failed:
        report += ["", "Undo the change, or state why in a commit message line: `CI-Exception: <rule> <reason>`."]
    print("\n".join(report))
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            print("\n".join(report), file=summary)
    return int(failed)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
