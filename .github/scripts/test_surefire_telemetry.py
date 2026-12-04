import io
import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import surefire_telemetry as telemetry


SUITE = "eu.taxido.backend.DemoTest"
NESTED = SUITE + "$Nested"
SYMBOLS = {SUITE: {"passes", "fails", "errors", "skip"}, NESTED: {"parameterized"}}
PASS = f'<testcase classname="{SUITE}" name="passes" time="0.125"/>'


class SurefireTelemetryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / "reports"
        self.work = self.root / "attempt"
        self.identity = {"checkout_sha": "a" * 40, "git_tree_sha": "b" * 40, "run_id": 41, "run_attempt": 2}
        telemetry.prepare(self.work, self.identity, self.source)
        self.source.mkdir()

    def report(self, content=PASS, *, suite=SUITE, count=1, failures=0, errors=0, skipped=0):
        report = self.source / f"TEST-{suite}.xml"
        report.write_text(
            f'<testsuite name="{suite}" tests="{count}" failures="{failures}" errors="{errors}"'
            f' skipped="{skipped}" time="1.25">{content}</testsuite>', encoding="utf-8"
        )
        return report

    def log(self, totals=(1, 0, 0, 0), terminal="SUCCESS"):
        tests, failed, errors, skipped = totals
        message = ("[INFO] --- surefire:3.5.6:test (default-test) @ taxido-backend ---\n"
                   "[INFO] Using auto detected provider org.apache.maven.surefire.junitplatform.JUnitPlatformProvider\n"
                   "[INFO] Results:\n"
                   f"[INFO] Tests run: {tests}, Failures: {failed}, Errors: {errors}, Skipped: {skipped}\n"
                   f"[INFO] BUILD {terminal}\n")
        (self.work / "maven.log").write_text(message, encoding="utf-8")

    def export(self, outcome="success"):
        with (
            patch.object(telemetry, "test_symbols", return_value=SYMBOLS),
            patch.object(telemetry, "configuration", return_value={"selection": "surefire_defaults"}),
            patch.object(telemetry, "toolchain", return_value={"java": "21.0.10"}),
        ):
            return telemetry.export(self.work, self.identity, outcome, "hit", self.source)

    def test_successful_report_matches_maven_total(self):
        self.report()
        self.log()
        result = self.export()
        self.assertEqual(result["source"], self.identity)
        self.assertEqual(result["schema_version"], 1)
        self.assertEqual(result["maven_verify"]["state"], "success")
        self.assertEqual(result["evidence"], {"status": "complete", "issues": {}, "expected_discovery": "not_measured"})
        self.assertEqual(result["observed"]["counts"], {"passed": 1, "failed": 0, "error": 0, "skipped": 0})

    def test_shard_export_requires_logged_surefire_version_and_uses_verified_configuration(self):
        shard = {"expected": [(SUITE, SUITE, "passes")], "arguments": ["test"], "lifecycle": "test"}
        configuration = telemetry.default_configuration(False)
        tools = {"java": "21.0.13"}

        for version in (telemetry.SUREFIRE_VERSION, "3.5.0"):
            with self.subTest(version=version), tempfile.TemporaryDirectory() as directory:
                self.work = Path(directory) / "attempt"
                self.source = Path(directory) / "reports"
                telemetry.prepare(self.work, self.identity, self.source)
                self.source.mkdir()
                self.report()
                self.log()
                log = self.work / "maven.log"
                log.write_text(log.read_text(encoding="utf-8").replace("surefire:3.5.6:", f"surefire:{version}:"),
                               encoding="utf-8")
                with patch.object(telemetry, "configuration") as probe:
                    result = telemetry.export(self.work, self.identity, "success", "hit", self.source,
                                              shard=shard, shard_configuration=configuration, shard_toolchain=tools)
                probe.assert_not_called()
                if version == telemetry.SUREFIRE_VERSION:
                    self.assertEqual(result["evidence"]["status"], "complete")
                    self.assertEqual(result["test_configuration"]["verify_arguments"], shard["arguments"])
                    self.assertEqual(result["toolchain"], tools)
                else:
                    self.assertEqual(result["evidence"]["issues"], {"configuration_unsupported": 1})
                    self.assertIsNone(result["test_configuration"])

    def test_failure_retains_counts_and_compatible_xml_without_diagnostics(self):
        canaries = ("someone@example.test", "0900555123", "Cookie", "XSESSION_SECRET", "syntheticPayload")
        failed = (f'<testcase classname="{SUITE}" name="fails({canaries[3]})[1]" time="0.2">'
                  f'<failure message="{canaries[0]}" type="{canaries[4]}">{canaries[1]}</failure>'
                  f'<system-err>{canaries[2]}</system-err></testcase>')
        error = (f'<testcase classname="{SUITE}" name="errors" time="0.3">'
                 f'<error message="{canaries[3]}">{canaries[4]}</error></testcase>')
        skipped = (f'<testcase classname="{SUITE}" name="skip" time="0">'
                   f'<skipped message="{canaries[0]}"/></testcase>')
        diagnostics = (f'<properties><property name="{canaries[2]}" value="{canaries[3]}"/></properties>'
                       f'<system-out>{canaries[4]}</system-out>')
        self.report(PASS + failed + error + skipped + diagnostics, count=4, failures=1, errors=1, skipped=1)
        self.log((4, 1, 1, 1), terminal="FAILURE")
        result = self.export("failure")
        self.assertEqual(result["maven_verify"]["state"], "test_error")
        self.assertEqual(result["evidence"]["status"], "complete")
        self.assertEqual(result["observed"]["counts"], {"passed": 1, "failed": 1, "error": 1, "skipped": 1})
        output = self.work / "export"
        self.assertEqual([p.name for p in (output / "failure").glob("*.xml")], ["surefire-001.xml"])
        for path in output.rglob("*"):
            if path.is_file():
                for canary in canaries:
                    self.assertNotIn(canary, path.read_text(encoding="utf-8"))

    def test_assertion_failure_is_distinct_from_test_error(self):
        self.report(f'<testcase classname="{SUITE}" name="fails" time="0"><failure/></testcase>', failures=1)
        self.log((1, 1, 0, 0), terminal="FAILURE")
        self.assertEqual(self.export("failure")["maven_verify"]["state"], "test_failure")

    def test_parameterized_nested_methods_are_order_independent(self):
        cases = [
            f'<testcase classname="{NESTED}" name="parameterized(String)[{index}]" time="0.1"/>'
            for index in (1, 2)
        ]
        totals = []
        for ordered in (cases, list(reversed(cases))):
            for path in self.source.iterdir():
                path.unlink()
            if ordered == cases:
                self.report()
            self.report("".join(ordered), suite=NESTED, count=2)
            if ordered != cases:
                self.report()
            suites, counts, issues = telemetry.inventory(self.source, SYMBOLS)
            self.assertEqual(issues, {})
            totals.append((suites, counts))
            method = next(s for s in suites if s["class"] == NESTED)["methods"][0]
            self.assertEqual((method["class"], method["method"], method["invocations"], method["elapsed_seconds"]),
                             (NESTED, "parameterized", 2, 0.2))
        self.assertEqual(*totals)

    def test_empty_directory_and_compilation_error(self):
        (self.work / "maven.log").write_text("[ERROR] COMPILATION ERROR\n[INFO] BUILD FAILURE\n", encoding="utf-8")
        result = self.export("failure")
        self.assertEqual(result["observed"]["invocations"], 0)
        self.assertEqual(result["maven_verify"]["state"], "failed_before_tests")
        self.assertEqual(result["evidence"]["status"], "incomplete")

    def test_partial_run_never_claims_complete_even_with_valid_report(self):
        self.report()
        self.log((3, 0, 0, 0))
        result = self.export()
        self.assertEqual(result["evidence"]["issues"]["surefire_total_unconfirmed"], 1)
        self.assertEqual(result["observed"]["invocations"], 1)

    def test_cancelled_run_cannot_claim_completeness(self):
        self.report()
        self.log()
        result = self.export("cancelled")
        self.assertEqual(result["maven_verify"]["outcome"], "cancelled")
        self.assertEqual(result["evidence"]["status"], "incomplete")

    def test_invalid_xml_counts_and_filenames_leave_no_false_pass(self):
        report = self.report()
        for damaged, issue in (
            ("<testsuite", "malformed_xml"),
            (report.read_text(encoding="utf-8").replace(' skipped="0"', ""), "invalid_report"),
            (report.read_text(encoding="utf-8").replace(' tests="1"', ' tests="2"'), "invalid_report"),
            (report.read_text(encoding="utf-8").replace(' time="0.125"', ' time="NaN"'), "invalid_report"),
        ):
            with self.subTest(issue=issue):
                report.write_text(damaged, encoding="utf-8")
                suites, _, issues = telemetry.inventory(self.source, SYMBOLS)
                self.assertEqual(suites, [])
                self.assertEqual(issues, {issue: 1})
        report.rename(self.source / "TEST-token+someone@example.test.xml")
        self.assertEqual(telemetry.inventory(self.source, SYMBOLS)[2], {"unexpected_report_entry": 1})

    def test_unrecognized_symbols_and_duplicate_invocation_are_explicit(self):
        canary = "CookieToken"
        unknown = f'<testcase classname="{SUITE}" name="{canary}" time="0"/>'
        self.report(unknown + unknown, count=2)
        self.log((2, 0, 0, 0))
        result = self.export()
        self.assertEqual(result["evidence"]["status"], "incomplete")
        self.assertEqual(result["evidence"]["issues"], {"duplicate_invocation_label": 1, "unresolved_identity": 1})
        self.assertNotIn(canary, json.dumps(result))
        self.assertIsNone(result["observed"]["suites"][0]["methods"][0]["method"])

    def test_freshness_refuses_old_reports_and_old_export(self):
        with self.assertRaisesRegex(ValueError, "reports already exist"):
            telemetry.prepare(self.root / "another-attempt", self.identity, self.source)
        with self.assertRaises(FileExistsError):
            telemetry.prepare(self.work, self.identity, self.root / "absent")
        self.export("skipped")
        with self.assertRaises(FileExistsError):
            self.export("skipped")

    def test_source_and_attempt_mismatches_refuse_upload(self):
        for key in self.identity:
            with self.subTest(key=key):
                with self.assertRaisesRegex(ValueError, "Source or attempt changed"):
                    telemetry.export(self.work, {**self.identity, key: "different"}, "success", "hit", self.source)
        self.assertFalse((self.work / "export").exists())

    def test_pr_provenance_matches_actual_checkout_and_keeps_ref_private(self):
        env = {
            "GITHUB_REPOSITORY": "jelgorn/TAXIDO", "GITHUB_EVENT_NAME": "pull_request",
            "GITHUB_WORKFLOW_REF": "jelgorn/TAXIDO/.github/workflows/ci.yml@refs/heads/private-branch",
            "GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "1",
            "PR_HEAD_SHA": "c" * 40, "PR_BASE_SHA": "d" * 40,
        }
        with patch.object(telemetry, "command", side_effect=["a" * 40, "", "b" * 40]):
            identity = telemetry.provenance(env)
        self.assertEqual(identity["checkout_sha"], "a" * 40)
        self.assertEqual(identity["pr_head_sha"], "c" * 40)
        self.assertEqual(identity["pr_base_sha"], "d" * 40)
        self.assertNotIn("private-branch", json.dumps(identity))
        with patch.object(telemetry, "command", return_value="e" * 40):
            with self.assertRaisesRegex(ValueError, "Unexpected checkout"):
                telemetry.provenance(env)

    def test_effective_pom_allows_junit_dependency_version_and_rejects_test_overrides(self):
        pom = '''<project xmlns="http://maven.apache.org/POM/4.0.0">
          <properties><junit.version>4.13.2</junit.version>{override}</properties>
          <build><plugins><plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.6</version>
            <executions><execution><id>default-test</id><phase>test</phase>
              <goals><goal>test</goal></goals></execution></executions>
          </plugin></plugins></build>
        </project>'''
        reruns = "<surefire.rerunFailingTestsCount>1</surefire.rerunFailingTestsCount>"
        for override, args, expected in (("", "", True), ("", "-ntp", True),
                                         (reruns, "-ntp", False), ("", "-ntp -DskipTests", False)):
            with self.subTest(override=override, args=args), patch.dict(os.environ, {"MAVEN_ARGS": args}, clear=True):
                def write_pom(*args, timeout):
                    self.assertEqual(args[-2], telemetry.EFFECTIVE_POM_GOAL)
                    self.assertEqual(timeout, telemetry.EFFECTIVE_POM_TIMEOUT)
                    Path(args[-1].split("=", 1)[1]).write_text(pom.format(override=override), encoding="utf-8")
                with patch.object(telemetry, "command", side_effect=write_pom):
                    if expected:
                        self.assertEqual(telemetry.configuration(self.work, "3.5.6"),
                                         telemetry.default_configuration(False))
                    else:
                        with self.assertRaisesRegex(telemetry.ConfigurationError, "^configuration_unsupported$"):
                            telemetry.configuration(self.work, "3.5.6")
                self.assertFalse((self.work / "effective-pom.xml").exists())

    def test_effective_pom_reports_only_safe_failure_codes(self):
        private_output = b"private Maven diagnostics"
        def malformed(*args, timeout):
            Path(args[-1].split("=", 1)[1]).write_bytes(b"<project>" + private_output)

        for failure, code in (
            (subprocess.TimeoutExpired("maven", 180, output=private_output), "configuration_timeout"),
            (subprocess.CalledProcessError(1, "maven", output=private_output), "configuration_maven_error"),
            (malformed, "configuration_xml_error"),
        ):
            with self.subTest(code=code), patch.object(telemetry, "command", side_effect=failure):
                with self.assertRaisesRegex(telemetry.ConfigurationError, f"^{code}$"):
                    telemetry.configuration(self.work, "3.5.6")
                self.assertFalse((self.work / "effective-pom.xml").exists())

        for error, expected in (
            (subprocess.CalledProcessError(7, "private command", output=private_output + b" Failed to fetch"),
             "exit=7 signatures=wrapper_download"),
            (subprocess.TimeoutExpired("private command", 180, output=private_output), "timeout_seconds=180"),
            (FileNotFoundError(2, "private path"), "launch_errno=2"),
        ):
            with self.subTest(expected=expected), patch.object(telemetry, "command", side_effect=error), \
                    patch("sys.stderr", new_callable=io.StringIO) as diagnostic:
                with self.assertRaises(telemetry.ConfigurationError):
                    telemetry.configuration(self.work, None)
                self.assertIn("stage=effective_pom", diagnostic.getvalue())
                self.assertIn(expected, diagnostic.getvalue())
                self.assertNotIn("private", diagnostic.getvalue())

        self.report()
        self.log()
        with (
            patch.object(telemetry, "test_symbols", return_value=SYMBOLS),
            patch.object(telemetry, "toolchain", return_value={"java": "21.0.10"}),
            patch.object(telemetry, "command", side_effect=malformed),
        ):
            result = telemetry.export(self.work, self.identity, "success", "hit", self.source)
        self.assertEqual(result["evidence"]["status"], "incomplete")
        self.assertEqual(result["evidence"]["issues"], {"configuration_xml_error": 1})
        self.assertIsNone(result["test_configuration"])
        self.assertNotIn(private_output.decode(), json.dumps(result))
