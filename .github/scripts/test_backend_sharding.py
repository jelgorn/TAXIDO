import copy
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path
from unittest.mock import patch

import backend_sharding as sharding
import surefire_telemetry as sf


class ShardingTest(unittest.TestCase):
    def setUp(self):
        self.source = {"run_id": 42, "run_attempt": 2, "checkout_sha": "a" * 40, "git_tree_sha": "b" * 40}
        self.config = sf.default_configuration(False)
        self.tools = {"java": "21.0.13", "maven": "3.9.12", "docker_server": "28.0.4",
                      "runner_image": "ubuntu-24.04", "java_distribution": "temurin",
                      "runner_image_release": "20261201.1.0"}
        self.owner = "eu.taxido.backend.NewTest"
        self.tests = sorted([[*key, "single"] for key in sharding.OPTS]
                            + [[self.owner, self.owner + "$Nested", "parameterized", "generated"]])
        self.weights = {owner: index for index, (owner, _, _) in enumerate(sorted(sharding.OPTS), 20)}
        self.manifest = sharding.manifest(self.tests, self.source, self.config, self.tools, "c" * 64, self.weights)
        self.statuses = {"discovery": "success", "shards": "success"}
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.candidate = Path(temp.name)
        jar = self.candidate / "backend.jar"
        jar.write_bytes(b"fixture jar")
        sha = sharding.file_digest(jar)
        (self.candidate / "SHA256SUMS").write_bytes(f"{sha}  backend.jar\n".encode())
        (self.candidate / "provenance.txt").write_bytes(f"tested_checkout={'a' * 40}\n".encode())
        self.docs = {}
        for shard in sharding.ROOTS:
            selected = sharding.selection(self.manifest, shard)
            suites = []
            for owner, cls, method in selected["expected"]:
                is_opt_in = (owner, cls, method) in sharding.OPTS
                counts = self.counts(passed=0 if is_opt_in else 2, skipped=int(is_opt_in))
                total = sum(counts.values())
                suites.append({"class": owner, "counts": counts, "invocations": total, "elapsed_seconds": 1.0,
                               "methods": [{"class": cls, "method": method, "counts": counts, "invocations": total,
                                            "elapsed_seconds": 1.0, "ordinals": [0] if is_opt_in else [1, 2]}]})
            observed = {"suites": suites, "suite_count": len(suites)}
            self.reconcile(observed)
            self.docs[shard] = {
                "schema_version": 2, "source": {**self.source, "job": f"backend-shard-{shard}"},
                "shard": {**selected, "candidate_sha256": sha if shard == "a" else None},
                "evidence": {"status": "complete", "expected_discovery": "manifest", "issues": {}},
                "toolchain": self.tools, "cache": {"maven_dependencies": "hit"},
                "test_configuration": {**self.config, "selection": "shard_manifest",
                                       "verify_arguments": selected["arguments"]},
                "maven_execution": {"outcome": "success", "state": "success",
                                    "lifecycle": selected["lifecycle"], "surefire_totals": observed["counts"]},
                "observed": observed,
            }

    @staticmethod
    def counts(**values):
        return {key: values.get(key, 0) for key in sf.STATUSES}

    @staticmethod
    def reconcile(observed):
        observed["counts"] = {key: sum(suite["counts"][key] for suite in observed["suites"])
                              for key in sf.STATUSES}
        observed["invocations"] = sum(observed["counts"].values())

    def proof(self):
        with patch.object(sharding, "packaged_jar_valid", return_value=True):
            return sharding.prove(self.manifest, self.source, self.weights, self.docs, self.candidate, self.statuses)

    def test_partition_has_new_class_and_binds_nested_parameterized_method(self):
        result = self.proof()
        self.assertEqual(result[(self.owner, self.owner + "$Nested", "parameterized")]["passed"], 2)
        self.assertEqual(sharding.partition(self.tests, self.weights), self.manifest["partition"])
        self.assertEqual(sharding.partition(list(reversed(self.tests)), self.weights), self.manifest["partition"])
        a, b = map(set, self.manifest["partition"].values())
        self.assertFalse(a & b)
        self.assertEqual(a | b, {test[0] for test in self.tests})
        self.assertTrue(all("#" not in doc["shard"]["arguments"][-1] for doc in self.docs.values()))

    def test_empty_shard_and_malformed_overlapping_or_digest_mismatched_manifest(self):
        valid = copy.deepcopy(self.manifest)
        with self.assertRaisesRegex(ValueError, "at least two"):
            sharding.partition([self.tests[-1]], self.weights)
        self.manifest["partition"]["a"] = []
        with self.assertRaisesRegex(ValueError, "digest or partition"):
            self.proof()
        self.manifest = copy.deepcopy(valid)
        self.manifest["partition"]["a"].append(self.manifest["partition"]["b"][0])
        with self.assertRaisesRegex(ValueError, "digest or partition"):
            self.proof()
        self.manifest = copy.deepcopy(valid)
        self.manifest["manifest_sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "digest or partition"):
            self.proof()
        bad = self.candidate / "bad.json"
        bad.write_text('{"source": null, "source": null}', encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Duplicate JSON"):
            sharding.read_json(bad)

    def test_closed_on_failed_cancelled_timed_out_and_missing_jobs(self):
        for result in ("failure", "cancelled", "timed_out", "skipped"):
            for job in ("discovery", "shards"):
                with self.subTest(result=result, job=job):
                    self.statuses = {**dict.fromkeys(self.statuses, "success"), job: result}
                    with self.assertRaisesRegex(ValueError, "Required jobs"):
                        self.proof()
        self.statuses = dict.fromkeys(self.statuses, "success")
        for shard in ("a", "b"):
            with self.subTest(shard=shard):
                original = self.docs[shard]["maven_execution"]["outcome"]
                self.docs[shard]["maven_execution"]["outcome"] = "failure"
                with self.assertRaisesRegex(ValueError, "lifecycle"):
                    self.proof()
                self.docs[shard]["maven_execution"]["outcome"] = original
        del self.docs["b"]
        with self.assertRaises(KeyError):
            self.proof()

    def test_failed_maven_process_cannot_publish_discovery(self):
        stub = ("import sys; print('private-output'); "
                "print('PluginResolutionException: private-path', file=sys.stderr); sys.exit(7)")
        with patch.object(sf, "maven_command", return_value=(sys.executable, "-c", stub)), \
                patch("sys.stderr", new_callable=io.StringIO) as diagnostic:
            with self.assertRaisesRegex(sharding.ContractError, "^configuration_maven_error$"):
                sharding.discover(self.candidate, self.source)
        self.assertIn("exit=7 signatures=plugin_resolution", diagnostic.getvalue())
        self.assertNotIn("private", diagnostic.getvalue())
        self.assertFalse((self.candidate / "manifest.json").exists())

    def test_rejects_stale_discovery_or_shard_evidence(self):
        original = copy.deepcopy(self.docs["b"]["source"])
        for key in ("run_id", "run_attempt", "checkout_sha", "git_tree_sha"):
            with self.subTest(key=key):
                self.docs["b"]["source"] = {**original, key: "wrong"}
                with self.assertRaisesRegex(ValueError, "Shard identity"):
                    self.proof()
        self.docs["b"]["source"] = original
        self.source = {**self.source, "run_attempt": self.source["run_attempt"] + 1}
        with self.assertRaisesRegex(ValueError, "Stale discovery"):
            self.proof()

    def test_rejects_missing_class_and_duplicate_class_at_equal_invocation_count(self):
        evidence = next(doc["observed"] for doc in self.docs.values() if len(doc["observed"]["suites"]) > 1)
        suites = evidence["suites"]
        original = suites.pop()
        self.reconcile(evidence)
        with self.assertRaisesRegex(ValueError, "Missing or duplicate observed suite"):
            sharding.observed(evidence, with_ordinals=True)
        suites.append(copy.deepcopy(suites[0]))
        evidence["invocations"] += original["invocations"]
        with self.assertRaisesRegex(ValueError, "Missing or duplicate observed suite"):
            sharding.observed(evidence, with_ordinals=True)

    def test_false_completeness_duplicate_invocation_and_unapproved_skip(self):
        evidence = next(doc for doc in self.docs.values() if self.owner in doc["shard"]["classes"])
        suite = next(suite for suite in evidence["observed"]["suites"] if suite["class"] == self.owner)
        method = suite["methods"][0]
        method["ordinals"] = [1, 1]
        with self.assertRaisesRegex(ValueError, "invocation ordinal"):
            self.proof()
        method["ordinals"] = [1, 2]
        method["method"] = "differentMethod"
        with self.assertRaisesRegex(ValueError, "unexpected shard identity"):
            self.proof()
        method["method"] = "parameterized"
        suite["counts"].update(passed=1, skipped=1)
        self.reconcile(evidence["observed"])
        evidence["maven_execution"]["surefire_totals"] = evidence["observed"]["counts"]
        with self.assertRaisesRegex(ValueError, "Unexpected skip"):
            self.proof()

    def test_unverified_selection_incomplete_evidence_or_invalid_candidate_blocks_promotion(self):
        doc = self.docs["b"]
        config = doc["test_configuration"]
        doc["test_configuration"] = {**config, "verify_arguments": ["-DskipTests"]}
        with self.assertRaisesRegex(ValueError, "inputs differ"):
            self.proof()
        doc["test_configuration"] = config
        doc["evidence"]["status"] = "incomplete"
        with self.assertRaisesRegex(ValueError, "Incomplete shard"):
            self.proof()
        doc["evidence"]["status"] = "complete"
        (self.candidate / "backend.jar").write_bytes(b"invalid")
        with self.assertRaisesRegex(ValueError, "Candidate guard or provenance"):
            self.proof()

    def test_export_contains_ordinals_without_private_display_or_output(self):
        reports = self.candidate / "reports"
        reports.mkdir()
        nested = self.owner + "$Nested"
        (reports / f"TEST-{self.owner}.xml").write_text(
            f'<testsuite name="{self.owner}" tests="2" failures="0" errors="0" skipped="0" time="1">'
            f'<testcase classname="{nested}" name="parameterized(PrivateValue)[1]" time="1">'
            '<system-out>PRIVATE_OUTPUT</system-out></testcase>'
            f'<testcase classname="{nested}" name="parameterized(PrivateValue)[2]" time="0"/>'
            '</testsuite>', encoding="utf-8")
        suites, _, issues = sf.inventory(reports, {self.owner: set(), nested: {"parameterized"}}, shard=True)
        self.assertEqual(issues, {})
        self.assertEqual(suites[0]["methods"][0]["ordinals"], [1, 2])
        self.assertNotIn("PrivateValue", json.dumps(suites))
        self.assertNotIn("PRIVATE_OUTPUT", json.dumps(suites))

    def test_root_gate_uses_selected_reusable_workflow_result(self):
        ci = (sharding.SCRIPTS.parent / "workflows/ci.yml").read_text(encoding="utf-8")
        gate = textwrap.dedent(re.search(r"^  gate:\n.*?        run: \|\n(.*)\Z", ci, re.M | re.S)[1])
        selected = {**os.environ, "SCOPE": "success", "BACKEND": "true:success", "WEB": "true:success",
                    "CUSTOMER": "true:success", "DRIVER": "true:success"}
        cases = [
            ({}, 0),
            ({"BACKEND": "true:failure"}, 1),
            ({"BACKEND": "true:cancelled"}, 1),
            ({"BACKEND": "true:skipped"}, 1),
            ({"BACKEND": "false:skipped"}, 0),
            ({"BACKEND": "false:success"}, 1),
            ({"WEB": "true:failure"}, 1),
            ({"CUSTOMER": "true:failure"}, 1),
            ({"DRIVER": "true:failure"}, 1),
            ({"SCOPE": "failure"}, 1),
        ]
        for overrides, expected in cases:
            with self.subTest(overrides=overrides):
                bash = str(Path(sf.command("git", "--exec-path")).parents[2] / "bin/bash.exe") if os.name == "nt" else "bash"
                result = subprocess.run([bash, "-e", "-c", gate], env={**selected, **overrides},
                                        capture_output=True, timeout=10)
                self.assertEqual(result.returncode, expected, result.stderr)
