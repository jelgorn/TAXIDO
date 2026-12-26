import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from quality_guard import MIGRATIONS, exceptions, inspect, parse

JAVA = "backend/src/test/java/ATest.java"
WEB = "web/tests/a.spec.ts"
CI = ".github/workflows/backend-ci.yml"


def rules(files=None, status=None, base=(1, 2), blocking=True):
    return {rule for rule, blocks, _, _ in inspect(files or {}, status or {}, base) if blocks == blocking}


def added(path, line):
    return {path: ([line], [])}


class GuardTest(unittest.TestCase):
    def test_unambiguous_bypasses_block(self):
        for path, line, rule in (
            (JAVA, '    @Disabled("flaky")', "disabled-test"),
            ("mobile/driver-android/app/src/test/java/A.kt", "@Ignore", "disabled-test"),
            (WEB, "test.skip('books a ride', async () => {", "disabled-test"),
            (WEB, "test.describe.only('x', () => {", "disabled-test"),
            (WEB, "  test.fixme(", "disabled-test"),
            (CI, "  run: ./mvnw verify -DskipTests", "skipped-build"),
            ("backend/pom.xml", "<skipTests>true</skipTests>", "skipped-build"),
            ("backend/pom.xml", "<rerunFailingTestsCount>2</rerunFailingTestsCount>", "skipped-build"),
            (CI, "  run: ./gradlew build -x lintDebug", "skipped-build"),
            (CI, "    continue-on-error: true", "disabled-check"),
            (CI, "    if: ${{ false }}", "disabled-check"),
            ("web/next.config.ts", "  typescript: { ignoreBuildErrors: true },", "disabled-check"),
            ("web/src/a.ts", "// @ts-nocheck", "disabled-check"),
        ):
            with self.subTest(line=line):
                self.assertEqual(rules(added(path, line)), {rule})

    def test_legitimate_changes_are_listed_but_do_not_block(self):
        for path, line, rule in (
            (JAVA, '@EnabledIfSystemProperty(named="load", matches="true")', "conditional-skip"),
            (JAVA, "assumeTrue(dockerAvailable);", "conditional-skip"),
            (WEB, "test.skip(browserName !== 'chromium', 'CDP only');", "conditional-skip"),
            (CI, "    timeout-minutes: 40", "retry-timeout"),
        ):
            with self.subTest(line=line):
                self.assertEqual(rules(added(path, line)), set())
                self.assertIn(rule, rules(added(path, line), blocking=False))

    def test_product_and_documentation_changes_are_silent(self):
        for path, line in (("docs/STATUS.md", "-DskipTests and @Disabled are forbidden"),
                           ("backend/src/main/java/A.java", "// @Disabled account"),
                           (JAVA, '@DisabledIfSystemProperty(named="a", matches="b")'),
                           ("web/src/page.tsx", "const skip = 1;")):
            with self.subTest(line=line):
                self.assertEqual(rules(added(path, line)), set())
        self.assertEqual(inspect(added("web/src/page.tsx", "const x = 1;"), {"web/src/page.tsx": "M"}, [1]), [])

    def test_moved_lines_are_not_new(self):
        self.assertEqual(rules({"backend/src/test/java/Old.java": ([], ["@Disabled"]), JAVA: (["  @Disabled"], [])}), set())

    def test_removed_tests_are_reported(self):
        files = {JAVA: ([], ["@Test void a() {}", "@Test void b() {}"])}
        self.assertEqual(rules(files, {JAVA: "D"}, blocking=False), {"deleted-test-file", "fewer-tests"})
        self.assertEqual(rules(files, {JAVA: "D"}), set())

    def test_migrations(self):
        self.assertEqual(rules(status={MIGRATIONS + "V3__new.sql": "A"}), set())
        for status, rule in (({MIGRATIONS + "V2__a.sql": "M"}, "applied-migration"),
                             ({MIGRATIONS + "V1__a.sql": "D"}, "applied-migration"),
                             ({MIGRATIONS + "V2__b.sql": "A"}, "migration-version"),
                             ({MIGRATIONS + "V3__a.sql": "A", MIGRATIONS + "V3__b.sql": "A"}, "migration-version")):
            with self.subTest(status=status):
                self.assertEqual(rules(status=status), {rule})

    def test_exception_needs_a_rule_and_a_reason(self):
        self.assertEqual(exceptions("x\n\nCI-Exception: disabled-test quarantined until #9\n"),
                         {"disabled-test": "quarantined until #9"})
        self.assertEqual(exceptions("CI-Exception: disabled-test\nCI-Exception: \n"), {})

    def test_against_a_real_repository(self):
        guard = Path(__file__).with_name("quality_guard.py").resolve()
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)

            def git(*args):
                return subprocess.check_output(["git", *args], cwd=root, text=True).strip()

            def commit(message):
                git("add", "-A")
                git("commit", "-qm", message)
                return git("rev-parse", "HEAD")

            def run(head):
                env = dict(os.environ, GITHUB_EVENT_NAME="pull_request", PR_BASE_SHA=base, PR_HEAD_SHA=head)
                env.pop("GITHUB_STEP_SUMMARY", None)
                return subprocess.run([sys.executable, "-B", guard], cwd=root, env=env, capture_output=True,
                                      text=True, encoding="utf-8")

            git("init", "-q")
            git("config", "user.email", "fixture@example.invalid")
            git("config", "user.name", "Fixture")
            (root / "backend/src/test/java").mkdir(parents=True)
            (root / JAVA).write_text("@Test void a() {}\n")
            base = commit("base")
            (root / JAVA).write_text("@Disabled\n@Test void a() {}\n")
            blocked = run(commit("switch off"))
            self.assertEqual(blocked.returncode, 1, blocked.stderr)
            self.assertIn("**BLOCKED** `disabled-test`", blocked.stdout)
            git("commit", "-q", "--allow-empty", "-m", "why\n\nCI-Exception: disabled-test broken upstream")
            excused = run(git("rev-parse", "HEAD"))
            self.assertEqual(excused.returncode, 0, excused.stdout)
            self.assertIn("**excused**", excused.stdout)


if __name__ == "__main__":
    unittest.main()
