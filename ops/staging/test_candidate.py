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
                        extras=(), digest_override=None):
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
            tools = {"java": "21", "gradle": "9.6.1"}
            with zipfile.ZipFile(payload, "w") as apk:
                apk.writestr("AndroidManifest.xml", b"fixture")
                apk.writestr("classes.dex", component)
        else:
            identity = {"application_version": self.web_package["version"], "next_version": self.web_package["dependencies"]["next"],
                        "environment": "CLOSED_STAGING", "backend_origin": "CLOSED_STAGING_HTTPS",
                        "format": "NEXT_START_BUNDLE"}
            tools = {"node": "24.15.0", "npm": "11"}
            files = {name: c.source_file(self.source, "web/" + name)
                     for name in ("package.json", "package-lock.json", "next.config.ts", "tsconfig.json",
                                  "public/map-config.json")}
            files[".next/BUILD_ID"] = b"fixture-build"
            files[".next/routes-manifest.json"] = json.dumps({
                "rewrites": [{"destination": c.ORIGIN + "/api/v1/quotes"}],
            }).encode()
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
                    "schema_version": 1, "component": component, "identity": identity | (identity_override or {}),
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
        manifest = c.assemble(self.bundle, 123, self.source, self.bundle, self.env_file, report)
        self.save(manifest)
        return manifest

    def save(self, manifest):
        (self.bundle / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")

    def verify(self, code, status="FAIL"):
        report = c.run("verify", self.bundle, 123, self.source, self.env_file)
        self.assertIn(c.check(code, status), report["checks"])
        self.assertEqual(status, report["status"])
        self.assertEqual(0, report["provider_calls"])
        return report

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
