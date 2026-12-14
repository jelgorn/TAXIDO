"""Provider-OFF contract tests. Artifact payloads and GitHub API responses are fixtures."""
from datetime import datetime, timezone
import io
import json
import os
from pathlib import Path
import tempfile
import tarfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree
import zipfile

import candidate as c
import preflight_gopay05b
from test_candidate_osrm import endpoint, overlay, valid_response
import test_preflight


class CandidateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = c.git("rev-parse", "HEAD").decode().strip()
        cls.tree = c.git("rev-parse", "HEAD^{tree}").decode().strip()
        cls.migrations = {row["name"]: c.source_file(cls.source, c.MIGRATIONS + row["name"])
                          for row in c.source_inventory(cls.source)}
        cls.backend_version = ElementTree.fromstring(c.source_file(cls.source, "backend/pom.xml")).findtext("{*}version")
        cls.web_package = c.parse(c.source_file(cls.source, "web/package.json"))

    def setUp(self):
        tool_environment = {key: os.environ[key] for key in ("PATH", "SystemRoot") if key in os.environ}
        fixtures = test_preflight.PreflightTest()
        fixtures.setUp()
        os.environ.update(tool_environment)
        self.addCleanup(fixtures.doCleanups)
        self.env = fixtures.env
        self.directory = fixtures.folder
        self.env_file = self.directory / "fixture.env"
        self.bundle = self.directory / "bundle"
        self.bundle.mkdir()
        self.origins = None
        self.metadata = {}
        self.remote = patch.object(c, "ci_run", return_value=(1, self.metadata))
        self.ci = self.remote.start()
        self.addCleanup(self.remote.stop)
        self.write_env()
        for component in c.PAYLOADS:
            self.write_component(component)

    def write_env(self):
        self.env_file.write_text("".join(f"{key}={value}\n" for key, value in self.env.items()), encoding="utf-8")
        test_preflight.private_fixture(self.env_file)

    def write_component(self, component, *, identity_override=None, source=None, migrations=None, receipt=True,
                        extras=(), digest_override=None, web_upstream=None):
        payload = self.directory / c.PAYLOADS[component]
        if component == "backend":
            identity = {"application_version": self.backend_version}
            with zipfile.ZipFile(payload, "w") as archive:
                archive.writestr("META-INF/MANIFEST.MF", "Start-Class: eu.taxido.backend.TaxidoApplication\r\n"
                                 f"Implementation-Version: {self.backend_version}\r\n")
                for library in ("postgresql", "google-auth-library-oauth2-http", "spring-boot-mail"):
                    archive.writestr(f"BOOT-INF/lib/{library}-1.jar", b"fixture")
                for name in ("TaxidoApplication", "payments/infrastructure/GoPayPaymentGateway",
                             "dispatch/infrastructure/OsrmTableEtaProvider"):
                    archive.writestr(f"BOOT-INF/classes/eu/taxido/backend/{name}.class", b"fixture")
                for name, content in (self.migrations if migrations is None else migrations).items():
                    archive.writestr(f"BOOT-INF/classes/db/migration/{name}", content)
            tools = {"java": "21", "maven": "3.9.12"}
        elif component in c.APP_IDS:
            identity = {"application_id": c.APP_IDS[component], "variant": "debug", "version_name": "0.1.0",
                        "version_code": 1, "environment": "CLOSED_STAGING", "providers": "OFF"}
            if self.origins:
                identity.update(environment=c.HOSTED_ENVIRONMENT, api_origin=self.origins["android"],
                                signing_certificate_sha256="b" * 64, fcm="OFF", google_sdk="OFF",
                                gps="EXISTING_FGS" if component == "driver" else "DEVICE_LOCATION",
                                flags=dict.fromkeys(c.ANDROID_OFF_FLAGS[component], "OFF"))
                if component == "customer":
                    identity["auth_link_host"] = self.origins["web"].removeprefix("https://")
            tools = {"java": "21", "gradle": "9.6.1"}
            with zipfile.ZipFile(payload, "w") as apk:
                apk.writestr("AndroidManifest.xml", b"fixture")
                apk.writestr("classes.dex", component)
        else:
            identity = {"application_version": self.web_package["version"], "next_version": self.web_package["dependencies"]["next"],
                        "environment": "CLOSED_STAGING", "backend_origin": "CLOSED_STAGING_HTTPS",
                        "format": "NEXT_START_BUNDLE"}
            if self.origins:
                identity.update(environment=c.HOSTED_ENVIRONMENT, backend_origin=c.WEB_UPSTREAM, google_sdk="OFF",
                                customer_sse="OFF", customer_tracking_sse="OFF")
            tools = {"node": "24.15.0", "npm": "11"}
            files = {name: c.source_file(self.source, "web/" + name)
                     for name in ("package.json", "package-lock.json", "next.config.ts", "tsconfig.json",
                                  "public/map-config.json")}
            files[".next/BUILD_ID"] = b"fixture-build"
            upstream = web_upstream or (c.WEB_UPSTREAM if self.origins else c.ORIGIN)
            files[".next/routes-manifest.json"] = json.dumps({"rewrites": [{"destination": upstream + "/api/v1/quotes"}]}).encode()
            with tarfile.open(payload, "w:gz") as web:
                for name, content in files.items():
                    item = tarfile.TarInfo(name)
                    item.size = len(content)
                    web.addfile(item, io.BytesIO(content))
        path = self.bundle / f"{component}.zip"
        with zipfile.ZipFile(path, "w") as archive:
            archive.write(payload, c.PAYLOADS[component])
            for name in c.SIDECARS[component]:
                archive.writestr(name, b"fixture")
            for name, content in extras:
                archive.writestr(name, content)
            if receipt:
                archive.writestr("candidate-build.json", json.dumps({
                    "schema_version": 2 if self.origins and component != "backend" else 1,
                    "component": component, "identity": identity | (identity_override or {}),
                    "source": {"repository": c.REPO, "sha": source or self.source, "tree": self.tree},
                    "run": {"id": 123, "attempt": 1}, "sha256": digest_override or c.sha(payload),
                    "size": payload.stat().st_size,
                    "built_at": datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z"),
                    "tools": tools,
                }))
        self.metadata[component] = {"id": len(self.metadata) + 1, "digest": "sha256:" + c.sha(path)}
        return payload

    def manifest(self):
        report = {"checks": []}
        manifest = c.assemble(self.bundle, 123, self.source, self.bundle, self.env_file, report,
                              self.origins, expected_attempt=1)
        self.save(manifest)
        return manifest

    def save(self, manifest):
        (self.bundle / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")

    def verify(self, code, status="FAIL", **kwargs):
        report = c.run("verify", self.bundle, 123, self.source, self.env_file,
                       origins=self.origins, expected_attempt=1, **kwargs)
        self.assertIn(c.check(code, status), report["checks"])
        self.assertEqual(status, report["status"])
        self.assertEqual(0, report["provider_calls"])
        return report

    def hosted_fixture(self):
        self.origins = {"android": "https://android.hosted.demo", "web": "https://web.hosted.demo"}
        self.enterContext(patch.object(c, "download_archive", side_effect=lambda a, path: path.write_bytes(
            (self.bundle / path.name).read_bytes())))
        self.env["TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN"] = self.origins["web"]
        self.write_env()
        for component in ("customer", "driver", "web"):
            self.write_component(component)
        return self.manifest()

    def test_hosted_manifest_and_actual_payloads_match_one_full_ci_attempt(self):
        manifest = self.hosted_fixture()
        self.assertEqual((2, c.HOSTED_RUNNER), (manifest["schema_version"], manifest["runner_contract"]))
        self.assertEqual(self.source, manifest["build_provenance"]["checkout_sha"])
        self.assertEqual("OFF", manifest["runtime_requirements"]["delivery"])
        self.assertEqual(64, manifest["runtime_requirements"]["schema_version"])
        self.assertIn("backend/pom.xml", manifest["runtime_requirements"]["configuration_files"])
        self.assertEqual(self.origins["android"], manifest["artifacts"]["driver"]["identity"]["api_origin"])
        self.assertEqual("b" * 64, manifest["artifacts"]["customer"]["identity"]["signing_certificate_sha256"])
        pom = self.directory / "host-pom.xml"
        pom.write_bytes(c.source_file(self.source, "backend/pom.xml"))
        output = self.directory / "generated"
        result = c.run("generate", output, 123, self.source, self.env_file, origins=self.origins, expected_attempt=1)
        self.assertEqual("PASS", result["status"])
        self.assertEqual(manifest, c.parse((output / "manifest.json").read_bytes()))
        self.verify("HOST_MIGRATION_POM", "PASS", payload_dir=self.directory, host_pom=pom)
        pom.write_bytes(b"wrong POM")
        self.verify("HOST_MIGRATION_POM", host_pom=pom)
        for component in ("driver", "backend", "web"):
            path = self.directory / c.PAYLOADS[component]
            original = path.read_bytes()
            with self.subTest(component=component):
                path.write_bytes((self.directory / "customer-debug.apk").read_bytes())
                self.verify(f"{component.upper()}_HOST_PAYLOAD", payload_dir=self.directory)
            path.write_bytes(original)

    def test_hosted_rejects_an_unavailable_ci_archive_even_with_local_copy(self):
        self.hosted_fixture()
        with patch.object(c, "download_archive", side_effect=OSError):
            self.verify("BACKEND_ARTIFACT_DOWNLOAD", "NOT_VERIFIED")

    def test_hosted_rejects_stale_identity_wrong_origin_or_unsupported_client_flags(self):
        manifest = self.hosted_fixture()
        self.save(manifest | {"build_provenance": manifest["build_provenance"] | {"attempt": 2}})
        self.verify("BUILD_PROVENANCE")
        self.save(manifest | {"source": manifest["source"] | {"tree": "0" * 40}})
        self.verify("SOURCE_IDENTITY_VERIFIED")
        self.save(manifest)
        self.write_component("driver", identity_override={"api_origin": c.ORIGIN})
        self.verify("DRIVER_APK_ORIGIN")
        self.write_component("driver", identity_override={"flags": dict.fromkeys(c.ANDROID_OFF_FLAGS["driver"], "ON")})
        self.verify("DRIVER_ARTIFACT_IDENTITY")
        self.write_component("driver", identity_override={"application_id": c.APP_IDS["customer"]})
        self.verify("DRIVER_ARTIFACT_IDENTITY")
        self.write_component("driver", identity_override={"signing_certificate_sha256": "a" * 64})
        self.verify("ARTIFACT_INTEGRITY_VERIFIED")
        self.write_component("driver")
        self.write_component("web", web_upstream=self.origins["web"])
        self.verify("WEB_ARTIFACT_IDENTITY")

    def test_hosted_provider_activation_and_production_credentials_are_blocked(self):
        self.hosted_fixture()
        for key, value, code in (
            ("TAXIDO_GOPAY_PRODUCTION_CLIENT_SECRET", "fixture-production-input", "GOPAY_SANDBOX_ONLY"),
            ("TAXIDO_GOPAY_ENABLED", "true", "DEFAULT_OFF_OR_EXPLICIT_CONFIG_REVIEW"),
            ("TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED", "true", "GOOGLE_SERVER_USAGE_OFF"),
            ("TAXIDO_HOSTED_GOOGLE_APPROVED_SCOPE", "routes-matrix-transient", "ENV_CONTRACT"),
        ):
            with self.subTest(key=key), patch.dict(self.env, {key: value}):
                self.write_env()
                self.verify(code, "BLOCKED")
        self.ci.assert_called_once()

    def test_hosted_full_ci_rejects_pr_old_attempt_non_main_or_skipped_lane(self):
        run = {"event": "workflow_dispatch", "head_sha": self.source, "head_branch": "main", "run_attempt": 1}
        jobs = [{"name": name, "conclusion": "success"} for name in (
            "CI gate", "CI scope", "Infra and policy", "backend / Backend verify", "web / Frontend verify",
            "customer / Customer verify", "driver / Driver verify")]
        replies = {"git/ref/heads/main": {"object": {"sha": self.source}},
                   f"compare/{self.source}...{self.source}": {"merge_base_commit": {"sha": self.source}},
                   "actions/runs/123/attempts/1/jobs?per_page=100": [{"jobs": jobs}]}
        with patch.object(c, "gh_json", side_effect=lambda endpoint, *opts: replies[endpoint]):
            c.hosted_ci(run, 123, self.source, 1)
            for change in ({"event": "pull_request"}, {"head_branch": "feature"}, {"run_attempt": 2}):
                with self.assertRaisesRegex(c.CheckError, "HOSTED_MAIN_DISPATCH"):
                    c.hosted_ci(run | change, 123, self.source, 1)
            jobs[-1]["conclusion"] = "skipped"
            with self.assertRaisesRegex(c.CheckError, "HOSTED_FULL_CI"):
                c.hosted_ci(run, 123, self.source, 1)

    def test_expired_or_older_attempt_archive_does_not_satisfy_hosted_metadata(self):
        self.remote.stop()
        repo = {"full_name": c.REPO}
        run = {"id": 123, "run_attempt": 2, "repository": repo, "head_repository": repo, "workflow_id": 8,
               "path": ".github/workflows/ci.yml", "status": "completed", "conclusion": "success",
               "event": "workflow_dispatch", "head_sha": self.source}
        rows = [{"name": f"backend-jar-{self.source}-123-{attempt}", "expired": attempt == 2,
                 "digest": "sha256:" + "a" * 64} for attempt in (1, 2)]
        replies = {"actions/runs/123": run, "actions/workflows/ci.yml": {"id": 8},
                   "actions/runs/123/artifacts?per_page=100": [{"artifacts": rows}]}
        with (patch.object(c, "gh_json", side_effect=lambda endpoint, *opts: replies[endpoint]),
              patch.object(c, "hosted_ci"), self.assertRaisesRegex(c.CheckError, "BACKEND_BUILD_PROVENANCE")):
            c.ci_run(123, self.source, {"android": "https://android.hosted.demo"}, 2)

    def test_hosted_requires_separate_canonical_non_reserved_https_origins(self):
        for origin in (c.ORIGIN, "http://android.hosted.demo", "https://android.hosted.demo/",
                       "https://127.0.0.1", "https://user@android.hosted.demo", "https://android.example.com"):
            with self.subTest(origin=origin), self.assertRaisesRegex(c.CheckError, "HOSTED_HTTPS_ORIGINS"):
                c.hosted_origins(origin, "https://web.hosted.demo")
        with self.assertRaisesRegex(c.CheckError, "HOSTED_HTTPS_ORIGINS"):
            c.hosted_origins("https://web.hosted.demo", "https://web.hosted.demo")

    def test_M01_DB01_DB06_C01_current_workflow_with_all_four_artifacts(self):
        manifest = self.manifest()
        with patch.object(c, "download_archive", side_effect=lambda a, path: path.write_bytes(
            (self.bundle / path.name).read_bytes())):
            generated = self.directory / "generated"
            report = c.run("generate", generated, 123, self.source, self.env_file)
        self.assertEqual(report["status"], "PASS")
        self.assertEqual(c.parse((generated / "manifest.json").read_bytes()), manifest)
        self.verify("ARTIFACT_INTEGRITY_VERIFIED", "PASS")
        self.assertEqual({"backend", "customer", "driver", "web"}, set(manifest["artifacts"]))

    def test_M02_M03_wrong_schema_and_missing_field(self):
        manifest = self.manifest()
        self.save(manifest | {"schema_version": 2})
        self.verify("MANIFEST_SCHEMA")
        manifest.pop("artifacts")
        self.save(manifest)
        self.verify("MANIFEST_SCHEMA")

    def test_M04_M05_M06_artifact_missing_modified_or_wrong_digest(self):
        manifest = self.manifest()
        path = self.bundle / "driver.zip"
        raw = path.read_bytes()
        path.unlink()
        self.verify("DRIVER_ARTIFACT_MISSING", "NOT_VERIFIED")
        path.write_bytes(raw + b"changed")
        self.verify("DRIVER_ARCHIVE_INTEGRITY")
        path.write_bytes(raw)
        manifest["artifacts"]["driver"]["sha256"] = "0" * 64
        self.save(manifest)
        self.verify("ARTIFACT_INTEGRITY_VERIFIED")

    def test_M07_M08_wrong_source_missing_receipt_and_untrusted_run(self):
        self.manifest()
        self.write_component("backend", source="0" * 40)
        self.verify("SOURCE_IDENTITY_VERIFIED")
        self.write_component("backend", receipt=False)
        self.verify("BACKEND_BUILD_PROVENANCE", "NOT_VERIFIED")
        self.ci.side_effect = c.CheckError("BUILD_PROVENANCE", "NOT_VERIFIED")
        self.verify("BUILD_PROVENANCE", "NOT_VERIFIED")

    def test_M09_M10_M11_wrong_android_or_web_identity(self):
        self.manifest()
        self.write_component("customer", identity_override={"application_id": c.APP_IDS["driver"]})
        self.verify("CUSTOMER_ARTIFACT_IDENTITY")
        self.write_component("customer")
        self.write_component("web", identity_override={"application_version": "9.9.9"})
        self.verify("WEB_ARTIFACT_IDENTITY")
        self.write_component("web", identity_override={"backend_origin": "PRODUCTION"})
        self.verify("WEB_ARTIFACT_IDENTITY")

    def test_DB02_DB03_DB04_missing_unexpected_modified_and_duplicate_versions(self):
        self.manifest()
        first = next(iter(self.migrations))
        for migrations in ({k: v for k, v in self.migrations.items() if k != first},
                           self.migrations | {"V1000__added.sql": b"x"},
                           self.migrations | {first: b"modified"},
                           self.migrations | {"V1.0__duplicate.sql": b"x"}):
            with self.subTest(count=len(migrations)):
                self.write_component("backend", migrations=migrations)
                self.verify("PACKAGED_FLYWAY_INVENTORY")

    def test_DB05_DB07_current_inventory_historical_guard_and_no_db_claim(self):
        manifest = self.manifest()
        current_jar = self.directory / "backend.jar"
        self.assertFalse(preflight_gopay05b.validate_archive(current_jar, c.sha(current_jar)))
        self.assertEqual(c.jar_identity(current_jar)["migration_inventory"],
                         manifest["artifacts"]["backend"]["identity"]["migration_inventory"])
        report = self.verify("PACKAGED_FLYWAY_INVENTORY", "PASS")
        self.assertIn(c.check("FLYWAY_CHECKSUM_VALIDATION", "NOT_VERIFIED"), report["checks"])

    def test_C02_to_C08_closed_configuration_and_no_calls(self):
        manifest = self.manifest()
        for key, value, code in (
            ("TAXIDO_GOPAY_ENABLED", "true", "DEFAULT_OFF_OR_EXPLICIT_CONFIG_REVIEW"),
            ("TAXIDO_GOPAY_ENVIRONMENT", "PRODUCTION", "GOPAY_SANDBOX_ONLY"),
            ("TAXIDO_GOOGLE_ROUTES_ENDPOINT", "https://routes.private.test", "REVIEWED_SMOKE_LIMITS"),
            ("TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED", "true", "GOOGLE_SERVER_USAGE_OFF"),
            ("TAXIDO_REALTIME_DELIVERY_ENABLED", "true", "ENV_CONTRACT"),
            ("SPRING_PROFILES_ACTIVE", "production", "STAGING_PROFILE"),
            ("TAXIDO_ROUTING_PROVIDER", "OSRM", "ROUTING_PROVIDER"),
            ("TAXIDO_GOPAY_NATIVE_ADMISSION_FILE", "private-path", "NATIVE_ADMISSION_OFF"),
        ):
            with self.subTest(key=key):
                with patch.dict(self.env, {key: value}):
                    self.write_env()
                    report = self.verify(code, "BLOCKED")
                    if value == "private-path":
                        self.assertNotIn(value, json.dumps(report))
        self.ci.assert_called_once()
        self.write_env()
        self.save(manifest | {"runner_contract": "GOPAY05B_V40"})
        self.verify("RUNNER_CONTRACT", "BLOCKED")

    def test_D06_declaration_does_not_disclose_secrets_or_hash_them(self):
        manifest = self.manifest()
        password = "another-disposable-password-unique"
        self.env["TAXIDO_DB_APP_PASSWORD"] = password
        self.write_env()
        report = self.verify("ARTIFACT_INTEGRITY_VERIFIED", "PASS")
        self.assertNotIn(password, json.dumps(report))
        self.assertEqual(report["configuration"], manifest["runtime_requirements"]["configuration"])

    def test_A3_opt_in_probe_reuses_verified_manifest_and_leaves_bundle_untouched(self):
        manifest = self.manifest()
        original = (self.bundle / "manifest.json").read_bytes()
        with endpoint(200, json.dumps(valid_response()).encode()) as (port, paths):
            route_env = overlay(self.directory, f"http://127.0.0.1:{port}")
            for _ in range(2):
                result = c.run("verify", self.bundle, 123, self.source, self.env_file, route_env)
                self.assertEqual(result["status"], "PASS", result["checks"])
                self.assertEqual(result["routing_probe"]["status"], "PASS")
                self.assertEqual(result["routing_probe"]["unauthorized_google_calls"], 0)
                self.assertEqual(result["provider_calls"], 1)
                self.assertEqual(result["candidate_id"], manifest["candidate_id"])
                self.assertIn(c.check("ARTIFACT_INTEGRITY_VERIFIED"), result["checks"])
                self.assertIn(c.check("FLYWAY_CHECKSUM_VALIDATION", "NOT_VERIFIED"), result["checks"])
                for private in (str(route_env), str(self.directory / "coverage.json"), f"127.0.0.1:{port}",
                                self.env["TAXIDO_DB_APP_PASSWORD"], "17.1112"):
                    self.assertNotIn(private, json.dumps(result))
            self.assertEqual(paths, [c.osrm.ROUTE] * 2)
            self.assertEqual((self.bundle / "manifest.json").read_bytes(), original)
            with patch.dict(self.env, {"TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED": "true"}):
                self.write_env()
                result = c.run("verify", self.bundle, 123, self.source, self.env_file, route_env)
            self.assertEqual(result["status"], "BLOCKED")
            self.assertEqual(result["provider_calls"], 0)
            self.assertEqual(result["routing_probe"]["status"], "NOT_RUN")
            self.write_env()
            self.save(manifest | {"candidate_id": "tampered"})
            result = c.run("verify", self.bundle, 123, self.source, self.env_file, route_env)
            self.assertEqual(result["status"], "FAIL")
            self.assertEqual(result["provider_calls"], 0)
            self.assertEqual(paths, [c.osrm.ROUTE] * 2)

    def test_A3_probe_status_preserves_candidate_identity_on_failure(self):
        manifest = self.manifest()
        with endpoint(502, b"private-upstream-body") as (port, paths):
            route_env = overlay(self.directory, f"http://127.0.0.1:{port}")
            result = c.run("verify", self.bundle, 123, self.source, self.env_file, route_env)
            self.assertEqual(result["status"], "BLOCKED")
            self.assertEqual(result["candidate_id"], manifest["candidate_id"])
            self.assertEqual(result["routing_probe"]["status"], "BLOCKED")
            self.assertNotIn("private-upstream-body", json.dumps(result))
            self.assertEqual(paths, [c.osrm.ROUTE], result["checks"])

    def test_ARC07_ARC15_unexpected_outer_member_and_payload_digest_are_rejected(self):
        self.manifest()
        self.write_component("customer", extras=[("unrelated-fixture.txt", b"fixture")])
        self.verify("ARCHIVE_INVALID")
        output = self.directory / "rejected-bundle"
        with patch.object(c, "download_archive", side_effect=lambda a, path: path.write_bytes(
                (self.bundle / path.name).read_bytes())):
            report = c.run("generate", output, 123, self.source, self.env_file)
        self.assertIn(c.check("ARCHIVE_INVALID", "FAIL"), report["checks"])
        self.assertFalse((output / "manifest.json").exists())
        self.assertNotIn("unrelated-fixture.txt", json.dumps(report))
        self.write_component("customer", digest_override="0" * 64)
        self.verify("CUSTOMER_ARTIFACT_INTEGRITY")

    def test_ACL11_ACL12_candidate_stops_before_reading_private_configuration(self):
        with patch.object(c.preflight, "open_private", side_effect=c.preflight.PrivateFileError("NOT_VERIFIED")), \
                patch.object(c.preflight, "parse_pairs") as parse:
            output = self.directory / "fresh"
            report = c.run("generate", output, 123, self.source, self.env_file)
        parse.assert_not_called()
        self.ci.assert_not_called()
        self.assertFalse((output / "manifest.json").exists())
        self.assertEqual(("NOT_VERIFIED", "NOT_VERIFIED"), (report["status"], report["filesystem_acl"]))
        self.assertIn(c.check("PRIVATE_EXTERNAL_ENV_FILE", "NOT_VERIFIED"), report["checks"])
        self.assertNotIn(self.env_file.name, json.dumps(report))


if __name__ == "__main__":
    unittest.main()
