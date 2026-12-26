import itertools
import os
import shlex
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest

from ci_scope import CHECKS, select

BASH = str(Path(os.environ["ProgramFiles"]) / "Git/bin/bash.exe") if os.name == "nt" else "bash"


class ScopeTest(unittest.TestCase):
    def test_docs_keep_only_the_aggregate(self):
        self.assertEqual(select(["docs/STATUS.md", "AGENTS.md"]), set())

    def test_independent_clients(self):
        self.assertEqual(select(["web/package-lock.json"]), {"web"})
        self.assertEqual(select(["mobile/customer-android/app/src/main.kt"]), {"customer"})
        self.assertEqual(select(["mobile/driver-android/app/src/main.kt"]), {"driver"})

    def test_shared_or_unknown_changes_run_all(self):
        for path in ("backend/pom.xml", "docs/design/audit_ds01.py",
                     "mobile/shared/config", ".github/workflows/ci.yml", "contracts/fixtures/rest/identity.json",
                     "contracts/fixtures/realtime/booking-changed.json", "unexpected"):
            with self.subTest(path=path):
                self.assertEqual(select([path]), set(CHECKS))

    def test_union_of_changed_paths(self):
        self.assertEqual(select(["docs/STATUS.md", "web/package.json", "mobile/driver-android/app/build.gradle.kts"]),
                         {"web", "driver"})

    def test_dependency_matrix(self):
        for path, lanes in {
            "backend/README.md": set(),
            "docs/migration/stabilization-f02-fix.md": set(),
            "docs/product/automatic-dispatch-ad02-evidence/fixture.sh": set(CHECKS),
            "backend/src/test/resources/application-test.yaml": {"backend"},
            "backend/src/main/java/Api.java": set(CHECKS),
            "backend/src/main/resources/db/migration/V1.sql": set(CHECKS),
            "docs/migration/stabilization-f02-preflight.sql": set(CHECKS),
            "ops/staging/preflight.py": {"backend", "infra"},
            "ops/staging/candidate.py": set(CHECKS),
            ".github/scripts/candidate_receipt.py": set(CHECKS),
            "ops/staging/test_candidate.py": {"infra"},
            "ops/staging/candidate_diagnostics.py": {"infra"},
            "ops/staging/backend.env.example": set(CHECKS),
            ".github/workflows/staging-deploy.yml": {"infra"},
            ".github/scripts/package_backend.py": set(CHECKS),
        }.items():
            with self.subTest(path=path):
                self.assertEqual(select([path]), lanes)
        paths = ["backend/src/test/java/Test.java", "web/page.ts", "mobile/customer-android/app.kt",
                 "mobile/driver-android/app.kt", "ops/staging/nginx-android.conf.example"]
        for size in range(6):
            for indices in itertools.combinations(range(5), size):
                self.assertEqual(select([paths[i] for i in indices]), {CHECKS[i] for i in indices})
        self.assertEqual(select(["docs/STATUS.md"] * 4000 + paths), set(CHECKS))

    def test_workflow_gate(self):
        workflow = (Path(__file__).resolve().parents[1] / "workflows/ci.yml").read_text()
        gate = workflow.split("  gate:\n")[1]
        script = textwrap.dedent(gate.split("        run: |\n")[1])
        self.assertIn("needs: [scope, guard, " + ", ".join(CHECKS) + "]", gate)
        self.assertIn("GUARD: ${{ needs.guard.result }}", gate)
        for lane in CHECKS:
            self.assertIn(f"{lane.upper()}: ${{{{ needs.scope.outputs.{lane} }}}}:${{{{ needs.{lane}.result }}}}", gate)
        # Execute the actual runner script under the runner's fail-fast shell.
        cases = []
        for flags in itertools.product(("true:success", "false:skipped"), repeat=5):
            cases.append(("success", flags, 0))
        for index in range(5):
            for invalid in ("true:failure", "true:cancelled", "true:skipped", "false:success",
                            "false:failure", "false:cancelled", ":success", "yes:success", "true:", ""):
                flags = ["true:success"] * 5
                flags[index] = invalid
                cases.append(("success", flags, 1))
        for scope in ("failure", "cancelled", "skipped", ""):
            cases.append((scope, ["false:skipped"] * 5, 1))
        commands = []
        for scope, flags, expected in cases:
            values = [f"SCOPE='{scope}'", "GUARD=success"] + [f"{lane.upper()}='{flag}'" for lane, flag in zip(CHECKS, flags)]
            commands.append(" ".join(values) + " bash -e -c " + shlex.quote(script) +
                            f"\n[ $? -eq {expected} ] || exit 1")
        for guard in ("failure", "cancelled", "skipped", ""):
            values = ["SCOPE=success", f"GUARD='{guard}'"] + [f"{lane.upper()}=false:skipped" for lane in CHECKS]
            commands.append(" ".join(values) + " bash -e -c " + shlex.quote(script) + "\n[ $? -eq 1 ] || exit 1")
        subprocess.run([BASH], input="\n".join(commands), text=True, check=True, capture_output=True)

    def test_required_jobs_stay_unconditional_and_run_their_checks(self):
        workflows = Path(__file__).resolve().parents[1] / "workflows"
        # A job condition inside a called workflow skips the job while the caller still reports success.
        allowed = {"ci.yml": [f"needs.scope.outputs.{lane} == 'true'" for lane in CHECKS] + ["${{ always() }}"],
                   "backend-ci.yml": ["${{ always() }}"], "frontend-ci.yml": [], "android-ci.yml": []}
        for name, conditions in allowed.items():
            with self.subTest(name=name):
                lines = (workflows / name).read_text().splitlines()
                self.assertEqual(sorted(line.removeprefix("    if: ") for line in lines if line.startswith("    if: ")),
                                 sorted(conditions))
        for name, commands in {
            "backend-ci.yml": ('verify -Pcoverage "$selection"', "backend_results.py collect", "backend_results.py verify",
                               "needs: [backend-tests, backend-package]"),
            "frontend-ci.yml": ("run: npm run typecheck\n", "run: npm run lint\n", "run: npm run test\n",
                                "npm run build\n", "run: npm run test:browser\n",
                                "playwright test --config=playwright.spring.config.ts --workers=2 --forbid-only"),
            "android-ci.yml": (":app:testDebugUnitTest :app:lintDebug :app:assembleDebug",),
            "ci.yml": ('python3 -B "$guard"', "python3 -B -m unittest discover -s .github/scripts"),
        }.items():
            text = (workflows / name).read_text()
            for command in commands:
                with self.subTest(name=name, command=command):
                    self.assertIn(command, text)

    def test_git_rename_delete_and_full_dispatch(self):
        selector = Path(__file__).with_name("ci_scope.py").resolve()
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            def git(*args):
                return subprocess.check_output(["git", *args], cwd=root, text=True).strip()
            git("init", "-q")
            git("config", "user.email", "fixture@example.invalid")
            git("config", "user.name", "Fixture")
            (root / "web").mkdir()
            (root / "web/page").write_text("rename")
            (root / "backend/src/test/java").mkdir(parents=True)
            test = root / "backend/src/test/java/Test.java"
            test.write_text("delete")
            git("add", ".")
            git("commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            (root / "docs").mkdir()
            (root / "web/page").rename(root / "docs/page.md")
            test.unlink()
            git("add", "-A")
            git("commit", "-qm", "rename and delete")
            output = root / "output"
            for event, expected in (("pull_request", {"web", "backend"}), ("workflow_dispatch", set(CHECKS))):
                output.write_text("")
                env = dict(os.environ, GITHUB_EVENT_NAME=event, GITHUB_OUTPUT=str(output),
                           PR_BASE_SHA=base, PR_HEAD_SHA=git("rev-parse", "HEAD"))
                subprocess.run([sys.executable, "-B", selector], cwd=root, env=env, check=True)
                self.assertEqual(output.read_text().splitlines(),
                                 [f"{lane}={str(lane in expected).lower()}" for lane in CHECKS])

    def test_backend_shards_name_existing_classes_once_and_keep_a_catch_all(self):
        github = Path(__file__).resolve().parents[1]
        sources = github.parent / "backend" / "src" / "test" / "java"
        shards = sorted((github / "test-shards").glob("*.txt"))
        listed = [line for shard in shards for line in shard.read_text().splitlines()]
        self.assertEqual(len(listed), len(set(listed)))
        for name in listed:
            with self.subTest(name=name):
                self.assertTrue((sources / name).is_file())
        matrix = ", ".join(f"'{shard.stem}'" for shard in shards)
        self.assertIn(f"shard: [{matrix}, rest]", (github / "workflows" / "backend-ci.yml").read_text())

    def test_package_job_pulls_the_image_the_db_gate_runs(self):
        root = Path(__file__).resolve().parents[2]
        gate = (root / "ops" / "staging" / "Run-LocalDbGate.ps1").read_text()
        image = next(part for part in gate.split("'") if part.startswith("postgis/postgis:"))
        self.assertIn(f"docker pull --quiet '{image}'", (root / ".github" / "workflows" / "backend-ci.yml").read_text())

    def test_artifact_producer_and_release_trust_contract(self):
        workflows = Path(__file__).resolve().parents[1] / "workflows"
        producer = (workflows / "backend-ci.yml").read_text()
        consumer = (workflows / "staging-deploy.yml").read_text()
        self.assertIn("backend-jar-${{ github.sha }}-${{ github.run_id }}-${{ github.run_attempt }}", producer)
        self.assertIn('$(git rev-parse HEAD)" > target/ci-jar/provenance.txt', producer)
        for requirement in (
            '.head_sha == $sha', '.head_branch == "main"', '.event == "workflow_dispatch"',
            '.status == "completed"', '.conclusion == "success"', '.head_repository.full_name == $repo',
            '(.workflow_id | tostring) == $workflow', 'name="backend-jar-$REVISION-$RUN_ID-$attempt"',
            'grep -Fxq "tested_checkout=$REVISION"', 'sha256sum --check --status',
        ):
            with self.subTest(requirement=requirement):
                self.assertIn(requirement, consumer.split("  deploy:")[0])
