import base64
import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import preflight as p
import private_config


def windows_acl(path, *operations):
    subprocess.run(["icacls", str(path), *operations], check=True, capture_output=True)


def private_fixture(path):
    if os.name == "nt":
        from windows_private_acl import effective_user
        windows_acl(path, "/grant:r", f"*{effective_user()}:(F)")
        windows_acl(path, "/inheritance:r")
    else:
        path.chmod(0o600)


class PreflightTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name)
        self.ca = self.folder / "ca.pem"
        self.ca.write_text("TEST CA placeholder", encoding="utf-8")
        self.env = p.read_pairs(p.HERE / "backend.env.example")
        self.env.update(SPRING_CONFIG_ADDITIONAL_LOCATION="file:" + str(p.HERE / "application-staging.properties"),
                        TAXIDO_DB_URL="jdbc:postgresql://localhost/taxido_staging?sslmode=verify-full&sslrootcert=" + self.ca.as_posix(),
                        TAXIDO_DB_APP_PASSWORD="synthetic-test-password-32-bytes",
                        TAXIDO_VERIFICATION_HMAC_SECRET=base64.urlsafe_b64encode(b"h" * 32).decode().rstrip("="))
        self.android = p.read_pairs(p.HERE / "android.properties.example", True)
        self.android["taxido.debug.baseUrl"] = "https://staging.example.test"
        self.process = patch.dict(p.os.environ, {}, clear=True)
        self.process.start()
        self.addCleanup(self.process.stop)

    def blocked(self, code, **kwargs):
        checks = p.validate(self.env, **kwargs)
        self.assertIn({"code": code, "status": "BLOCKED"}, checks)

    def test_baseline_needs_no_provider_credentials(self):
        self.assertTrue(all(c["status"] == "PASS" for c in p.validate(self.env, self.android)))

    def test_release_preflight_rejects_google_fixture_transport(self):
        self.env.update(TAXIDO_GOOGLE_ROUTES_ENDPOINT="http://127.0.0.1:12345/directions/v2:computeRoutes",
                        TAXIDO_DISPATCH_AUTOMATIC_ENDPOINT="http://127.0.0.1:12345/distanceMatrix/v2:computeRouteMatrix",
                        TAXIDO_GOOGLE_ROUTES_ISOLATED_TEST="true", TAXIDO_DISPATCH_AUTOMATIC_ISOLATEDTEST="true")
        self.blocked("REVIEWED_SMOKE_LIMITS", allow_live=True)
        self.blocked("NO_TEST_OR_OIDC_BYPASS", allow_live=True)

    def test_missing_secrets_fail_closed(self):
        self.env["TAXIDO_DB_APP_PASSWORD"] = ""
        self.env["TAXIDO_VERIFICATION_HMAC_SECRET"] = "malformed+key"
        self.blocked("DB_RUNTIME_SECRET")
        self.blocked("VERIFICATION_HMAC")

    def test_gopay_requires_review_and_complete_sandbox_configuration(self):
        self.env.update(TAXIDO_GOPAY_ENABLED="true", TAXIDO_GOPAY_WORKER_ENABLED="true", TAXIDO_GOPAY_CHECKOUT_ENABLED="true")
        for code in ("DEFAULT_OFF_OR_EXPLICIT_CONFIG_REVIEW", "GOPAY_CREDENTIALS", "GOPAY_V3_CAPABILITY", "GOPAY_CHECKOUT_GATE", "GOPAY_CALLBACKS"):
            self.blocked(code)
        self.env.update(TAXIDO_GOPAY_SANDBOX_GOID="1234567890", TAXIDO_GOPAY_SANDBOX_CLIENT_ID="controlled-test",
                        TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET="controlled-test", TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED="true",
                        TAXIDO_GOPAY_VERIFICATION_REFERENCE="CONTROLLED_TEST_ONLY", TAXIDO_GOPAY_RETURN_URL="https://sandbox.example.test/platba/navrat",
                        TAXIDO_GOPAY_NOTIFICATION_URL="https://sandbox.example.test/api/v1/payments/gopay/notifications")
        self.blocked("STAGING_SANDBOX_APPROVAL", allow_live=True)
        self.env.update(TAXIDO_GOPAY_STAGING_APPROVAL_REFERENCE="FIXTURE_STAGE_ONLY", TAXIDO_GOPAY_STAGING_APPROVED_GOID="1234567890",
                        TAXIDO_GOPAY_NATIVE_ADMISSION_FILE="/private/native-admission.json")
        self.blocked("NATIVE_ADMISSION_OFF", allow_live=True)
        with patch.object(p, "native_selector", return_value={"budgetId":"00000000-0000-0000-0000-000000000001", "approvalReference":"FIXTURE_BUDGET"}):
            self.assertTrue(all(c["status"] == "PASS" for c in p.validate(self.env, allow_staging_sandbox=True)))
            self.env["TAXIDO_GOPAY_STAGING_APPROVED_GOID"] = "1234567891"
            self.blocked("STAGING_SANDBOX_APPROVAL", allow_staging_sandbox=True)
        self.env["TAXIDO_GOPAY_STAGING_APPROVED_GOID"] = "1234567890"
        self.env.update(TAXIDO_GOPAY_CHECKOUT_ENABLED="false", TAXIDO_GOPAY_NATIVE_ADMISSION_FILE="",
                        TAXIDO_EARNINGS_SANDBOX_ENABLED="true", TAXIDO_EARNINGS_SANDBOX_ACTIVATION_AT="2026-11-28T12:00:00Z",
                        TAXIDO_EARNINGS_SANDBOX_ACTIVATION_REFERENCE="FIXTURE_STAGE_EARNINGS", TAXIDO_EARNINGS_SANDBOX_POLICY_VERSION="2")
        self.assertTrue(all(c["status"] == "PASS" for c in p.validate(self.env, allow_staging_sandbox=True)))
        self.env["TAXIDO_GOPAY_RETURN_URL"] += "?id=123"
        self.blocked("GOPAY_CALLBACKS", allow_live=True)
        self.env["TAXIDO_GOPAY_PRODUCTION_APPROVED"] = "true"
        self.blocked("GOPAY_SANDBOX_ONLY", allow_live=True)
        self.env["TAXIDO_GOPAY_ENABLED"] = "false"
        self.blocked("GOPAY_WORKER_DEPENDENCIES", allow_live=True)

    def test_parser_rejects_duplicate_quoted_expanded_and_malformed(self):
        file = self.folder / "env"
        for contents in ("X=1\nX=2", "bad line", "X='secret'", 'X="secret"', "X=${SECRET}", "export X=1"):
            with self.subTest(contents=contents):
                file.write_text(contents, encoding="utf-8")
                with self.assertRaises(p.InvalidConfig):
                    p.read_pairs(file)

    def test_parser_keeps_equals_inside_secrets(self):
        file = self.folder / "env"
        file.write_text("# comment\nKEY=abc==\n", encoding="utf-8")
        self.assertEqual(p.read_pairs(file), {"KEY": "abc=="})

    def test_unknown_alias_is_not_silently_accepted(self):
        self.env["TAXIDO_DISPATCH_AUTOMATIC_API_KEY"] = "synthetic"
        self.blocked("ENV_CONTRACT")

    def test_inherited_override_is_blocked(self):
        with patch.dict(p.os.environ, {"SPRING_APPLICATION_JSON": '{"server.address":"0.0.0.0"}'}):
            self.blocked("NO_UNREVIEWED_PROCESS_OVERRIDES")

    def test_bad_booleans_and_enabled_workers_require_review(self):
        self.env["TAXIDO_PUSH_ENABLED"] = "TRUE"
        self.blocked("STRICT_BOOLEANS")
        self.env["TAXIDO_PUSH_ENABLED"] = "true"
        self.blocked("DEFAULT_OFF_OR_EXPLICIT_CONFIG_REVIEW")
        self.blocked("PUSH_REGISTRATION_BEFORE_SEND", allow_live=True)
        self.blocked("PUSH_SECRETS", allow_live=True)
        self.blocked("ADC_READABLE_SHAPE", allow_live=True)

    def test_db_url_rejects_unsafe_modes_credentials_names_and_options(self):
        original = self.env["TAXIDO_DB_URL"]
        for url in (original.replace("verify-full", "require"), original.replace("localhost", "user:password@localhost"),
                    original.replace("taxido_staging", "taxido_production"), original + "&ssl=false",
                    original.replace("localhost", "localhost:invalid")):
            self.env["TAXIDO_DB_URL"] = url
            self.blocked("DB_TLS_AND_STAGING_NAME")

    def test_profile_and_external_config_are_fixed(self):
        self.env["SPRING_PROFILES_ACTIVE"] = "staging,local"
        self.blocked("STAGING_PROFILE")
        other = self.folder / "application-staging.properties"
        other.write_text("server.address=0.0.0.0", encoding="utf-8")
        self.env["SPRING_CONFIG_ADDITIONAL_LOCATION"] = "file:" + str(other)
        self.blocked("EXTERNAL_CONFIG")

    def test_retry_and_budget_envelope_cannot_grow(self):
        for key in ("TAXIDO_GOOGLE_ROUTES_RETRIES", "TAXIDO_DISPATCH_AUTOMATIC_MAXBOOKINGATTEMPTS",
                    "TAXIDO_NOTIFICATIONS_PUSH_MAXATTEMPTS"):
            old = self.env[key]
            self.env[key] = "999"
            self.blocked("REVIEWED_SMOKE_LIMITS")
            self.env[key] = old

    def test_ad03_dependencies(self):
        self.env["TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED"] = "true"
        self.blocked("AD03_DEPENDENCIES", allow_live=True)

    def test_routing_and_payment_fixtures_are_test_only(self):
        libs = ["BOOT-INF/lib/" + name + "-1.jar" for name in
                ("postgresql", "google-auth-library-oauth2-http", "spring-boot-mail")]
        self.assertTrue(p.runtime_jar_structure(libs))
        for name in ("GoogleRoutesMock", "MatrixHttpStub", "GoPayRecoveryHttpFixture"):
            self.assertFalse(p.runtime_jar_structure(libs + ["BOOT-INF/classes/eu/taxido/backend/" + name + ".class"]))

    def test_routes_need_a_key(self):
        self.env["TAXIDO_ROUTING_PROVIDER"] = "GOOGLE"
        self.blocked("ROUTES_KEY", allow_live=True)

    def test_smtp_requires_starttls_and_auth(self):
        self.env["TAXIDO_IDENTITY_DELIVERY_ENABLED"] = "true"
        self.blocked("SMTP_TLS_AUTH", allow_live=True)
        self.env.update(TAXIDO_SMTP_HOST="smtp.example.test", TAXIDO_SMTP_USERNAME="synthetic",
                        TAXIDO_SMTP_PASSWORD="synthetic", TAXIDO_IDENTITY_MAIL_FROM="sender@example.test")
        self.assertNotIn({"code": "SMTP_TLS_AUTH", "status": "BLOCKED"}, p.validate(self.env, allow_live=True))
        self.env["TAXIDO_SMTP_STARTTLS_REQUIRED"] = "false"
        self.blocked("SMTP_TLS_AUTH", allow_live=True)

    def test_android_requires_https_and_separates_release(self):
        for url in ("http://staging.example.test", "https://user:secret@staging.example.test", "https://localhost"):
            self.android["taxido.debug.baseUrl"] = url
            self.blocked("ANDROID_HTTPS", android=self.android)
        self.android["taxido.release.navigation.apiKey"] = "synthetic-key"
        self.blocked("ANDROID_ENVIRONMENT_SEPARATION", android=self.android)

    def test_android_provider_config_requires_review(self):
        self.android["taxido.debug.navigation.apiKey"] = "synthetic-navigation-key-123"
        self.blocked("ANDROID_PROVIDER_OPT_IN", android=self.android)

    def test_both_apps_require_same_secure_origin_and_separate_keys(self):
        customer = p.read_pairs(p.HERE / "customer-android.properties.example", True)
        customer.update({"taxido.debug.baseUrl":"https://staging.example.test/", "taxido.auth.linkHost":"sandbox.example.test"})
        self.assertTrue(all(c["status"] == "PASS" for c in p.android_pair_checks(self.env,customer,self.android,False)))
        customer["taxido.debug.baseUrl"]="https://other.example.test"
        self.assertIn({"code":"ANDROID_SHARED_HTTPS_ORIGIN","status":"BLOCKED"},p.android_pair_checks(self.env,customer,self.android,False))
        key="controlled-example-key-000"
        self.env["TAXIDO_GOOGLE_ROUTES_API_KEY"]=key
        customer.update({"taxido.debug.google.enabled":"true","taxido.debug.google.key":key})
        self.assertIn({"code":"CUSTOMER_MAPS_OPT_IN","status":"BLOCKED"},p.android_pair_checks(self.env,customer,self.android,True))

    def test_general_staging_does_not_accept_native_financial_admission(self):
        self.env["TAXIDO_GOPAY_NATIVE_ADMISSION_FILE"]="/private/native-admission.json"
        self.blocked("NATIVE_ADMISSION_OFF",allow_live=True)

    def test_password_reset_origin_matches_the_customer_link_host(self):
        customer = p.read_pairs(p.HERE / "customer-android.properties.example", True)
        customer.update({"taxido.debug.baseUrl": "https://staging.example.test",
                         "taxido.auth.linkHost": "sandbox.example.test"})
        self.env["TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN"] = "https://sandbox.example.test"
        self.assertTrue(all(c["status"] == "PASS" for c in p.validate(self.env)))
        self.assertTrue(all(c["status"] == "PASS" for c in p.android_pair_checks(self.env, customer, self.android, False)))
        customer["taxido.auth.linkHost"] = "other.example.test"
        self.assertIn({"code": "CUSTOMER_AUTH_LINK_HOST", "status": "BLOCKED"},
                      p.android_pair_checks(self.env, customer, self.android, False))
        self.env["TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN"] += "/"
        self.blocked("PASSWORD_RESET_HTTPS_ORIGIN")

    def test_driver_documents_use_only_the_private_state_directory_of_the_hardened_unit(self):
        # The unit repeats keys such as ExecStartPre, so it is read as plain lines.
        unit = (p.HERE / "taxido-staging.service.example").read_text(encoding="utf-8").splitlines()
        for line in ("User=taxido-staging", "NoNewPrivileges=true", "PrivateTmp=true", "ProtectSystem=strict",
                     "ProtectHome=true", "UMask=0077", "StateDirectoryMode=0700"):
            self.assertIn(line, unit)
        self.assertFalse([line for line in unit if line.startswith("ReadWritePaths")])
        state = [line.partition("=")[2] for line in unit if line.startswith("StateDirectory=")]
        self.assertEqual(["/var/lib/" + name for name in state], [self.env["TAXIDO_DRIVER_FILES_DIR"]])
        for ingress in p.HERE.glob("nginx*.conf.example"):
            config = ingress.read_text(encoding="utf-8")
            self.assertNotIn("driver-files", config)
            self.assertNotRegex(config, r"(?m)^\s*(root|alias)\s+(?!/srv/)")
        self.env["TAXIDO_DRIVER_FILES_DIR"] = "/srv/taxido-staging/web-current/public"
        self.blocked("REVIEWED_SMOKE_LIMITS")

    @unittest.skipIf(os.name == "nt", "POSIX ownership and modes")
    def test_driver_document_directory_must_be_private_to_the_service_user(self):
        documents = self.folder / "driver-files"
        self.assertTrue(p.private_driver_files(documents))
        documents.mkdir(mode=0o700)
        self.assertEqual(os.geteuid() != 0, p.private_driver_files(documents))
        documents.chmod(0o750)
        self.assertFalse(p.private_driver_files(documents))
        documents.rmdir()
        documents.write_text("synthetic")
        self.assertFalse(p.private_driver_files(documents))
        documents.unlink()
        documents.symlink_to(self.folder)
        self.assertFalse(p.private_driver_files(documents))

    def test_secret_mount_must_be_external(self):
        self.assertFalse(p.private_external_file(p.HERE / "backend.env.example"))

    def test_same_key_bytes_with_different_base64_alphabets_are_rejected(self):
        self.env.update(TAXIDO_PUSH_REGISTRATION_ENABLED="true", TAXIDO_PUSH_PROJECT_ID="synthetic-staging",
                        TAXIDO_PUSH_ENCRYPTION_KEY=base64.b64encode(b"\xff" * 32).decode(),
                        TAXIDO_VERIFICATION_HMAC_SECRET=base64.urlsafe_b64encode(b"\xff" * 32).decode().rstrip("="))
        self.blocked("INDEPENDENT_KEYS", allow_live=True)

    def test_android_firebase_must_match_backend_and_sender(self):
        self.env["TAXIDO_PUSH_REGISTRATION_ENABLED"] = "true"
        self.blocked("ANDROID_FIREBASE", android=self.android, allow_live=True)
        self.env.update(TAXIDO_PUSH_PROJECT_ID="synthetic-staging", TAXIDO_PUSH_ENCRYPTION_KEY=base64.b64encode(b"p" * 32).decode())
        self.android.update({"taxido.debug.firebase.projectId": "synthetic-staging", "taxido.debug.firebase.appId": "1:123:android:abc",
                             "taxido.debug.firebase.senderId": "123", "taxido.debug.firebase.apiKey": "synthetic-android-key-00000"})
        self.assertTrue(all(c["status"] == "PASS" for c in p.validate(self.env, self.android, True)))
        self.android["taxido.debug.firebase.senderId"] = "456"
        self.blocked("ANDROID_FIREBASE", android=self.android, allow_live=True)

    def test_customer_push_requires_review_and_separate_project(self):
        customer = p.read_pairs(p.HERE / "customer-android.properties.example", True)
        customer.update({"taxido.debug.baseUrl": "https://staging.example.test", "taxido.auth.linkHost": "sandbox.example.test",
                         "taxido.debug.firebase.projectId": "synthetic-customer", "taxido.debug.firebase.appId": "1:456:android:abc",
                         "taxido.debug.firebase.senderId": "456", "taxido.debug.firebase.apiKey": "synthetic-customer-key-00000"})
        self.env.update(TAXIDO_PUSH_CUSTOMER_REGISTRATION_ENABLED="true", TAXIDO_PUSH_PROJECT_ID="synthetic-driver",
                        TAXIDO_PUSH_CUSTOMER_PROJECT_ID="synthetic-customer",
                        TAXIDO_PUSH_ENCRYPTION_KEY=base64.b64encode(b"p" * 32).decode())
        self.blocked("DEFAULT_OFF_OR_EXPLICIT_CONFIG_REVIEW")
        self.assertIn({"code": "CUSTOMER_FIREBASE", "status": "BLOCKED"},
                      p.android_pair_checks(self.env, customer, self.android, False))
        self.assertTrue(all(c["status"] == "PASS" for c in p.android_pair_checks(self.env, customer, self.android, True)))
        self.env["TAXIDO_PUSH_CUSTOMER_PROJECT_ID"] = self.env["TAXIDO_PUSH_PROJECT_ID"]
        self.blocked("CUSTOMER_PUSH_SCOPE", allow_live=True)

    def test_secret_values_never_appear_in_cli_output_and_no_db_on_failure(self):
        file = self.folder / "env"
        self.env["TAXIDO_DB_APP_PASSWORD"] = "SENTINEL-do-not-print"
        file.write_text("\n".join(k + "=" + v for k, v in self.env.items()), encoding="utf-8")
        private_fixture(file)
        stdout = io.StringIO()
        with patch.object(p.sys, "argv", ["preflight", "--env-file", str(file), "--check-db"]), \
                patch.object(p, "check_database") as db, contextlib.redirect_stdout(stdout):
            self.assertEqual(p.main(), 2)
            db.assert_not_called()
        self.assertNotIn("SENTINEL", stdout.getvalue())
        self.assertEqual(json.loads(stdout.getvalue())["D2B"], "BLOCKED")

    def test_db_check_keeps_password_out_of_arguments_and_uses_read_only_timeout(self):
        with patch.object(p.subprocess, "run") as run:
            run.return_value.returncode = 0
            run.return_value.stdout = "D2_DB_PASS\n"
            self.assertTrue(p.check_database(self.env))
            args, kwargs = run.call_args
            self.assertNotIn(self.env["TAXIDO_DB_APP_PASSWORD"], " ".join(args[0]))
            self.assertEqual(kwargs["env"]["PGUSER"], "taxido_app")
            self.assertEqual(kwargs["env"]["PGSSLMODE"], "verify-full")
            self.assertIn("default_transaction_read_only=on", kwargs["env"]["PGOPTIONS"])
            self.assertEqual(kwargs["timeout"], 15)
            self.assertTrue(kwargs["capture_output"])


class FilePrivacyTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.file = Path(scratch.name) / "fixture.env"
        self.file.write_text("TOKEN=synthetic-fixture", encoding="ascii")
        private_fixture(self.file)

    def rejected(self, path, status):
        with self.assertRaises(p.PrivateFileError) as failure:
            p.read_private_pairs(path)
        self.assertEqual(status, failure.exception.status)

    def test_ACL01_ACL03_private_file_is_readable(self):
        self.assertEqual({"TOKEN": "synthetic-fixture"}, p.read_private_pairs(self.file))

    @unittest.skipIf(os.name == "nt", "POSIX mode and owner")
    def test_ACL02_posix_group_and_other_access_are_blocked(self):
        for mode in (0o640, 0o604, 0o620):
            with self.subTest(mode=mode):
                self.file.chmod(mode)
                self.rejected(self.file, "BLOCKED")
        self.file.chmod(0o600)
        with patch.object(private_config.os, "geteuid", return_value=self.file.stat().st_uid + 1):
            self.rejected(self.file, "BLOCKED")

    @unittest.skipUnless(os.name == "nt", "Windows DACL")
    def test_ACL04_ACL05_explicit_wide_read_and_write_are_blocked(self):
        for rights in ("R", "W"):
            with self.subTest(rights=rights):
                windows_acl(self.file, "/grant:r", f"*S-1-5-11:({rights})")
                self.rejected(self.file, "BLOCKED")

    @unittest.skipUnless(os.name == "nt", "Windows DACL")
    def test_ACL06_inherited_wide_access_is_blocked(self):
        windows_acl(self.file.parent, "/grant:r", "*S-1-5-11:(OI)(CI)(R)")
        inherited = self.file.with_name("inherited.env")
        inherited.write_text("KEY=synthetic", encoding="ascii")
        self.rejected(inherited, "BLOCKED")

    @unittest.skipUnless(os.name == "nt", "Windows DACL")
    def test_ACL07_windows_file_denied_to_the_effective_token_is_not_verified(self):
        from windows_private_acl import effective_user
        user = f"*{effective_user()}"
        windows_acl(self.file, "/deny", f"{user}:(RD)")
        try:
            self.rejected(self.file, "NOT_VERIFIED")
        finally:
            windows_acl(self.file, "/remove:d", user)

    @unittest.skipUnless(os.name == "nt", "Windows DACL")
    def test_ACL08_windows_descriptor_query_failure_is_not_verified(self):
        import windows_private_acl
        with patch.object(windows_private_acl, "get_security_info", return_value=5):
            self.rejected(self.file, "NOT_VERIFIED")

    def test_ACL08_unreadable_metadata_never_passes(self):
        with patch.object(private_config.os, "fstat", side_effect=PermissionError):
            self.rejected(self.file, "NOT_VERIFIED")

    def test_ACL09_ACL10_repository_directory_missing_and_hard_link_are_blocked(self):
        link = self.file.with_name("alias.env")
        os.link(self.file, link)
        for path in (p.HERE / "backend.env.example", self.file.parent, link, self.file.with_name("missing")):
            with self.subTest(path_type=path.name):
                self.rejected(path, "BLOCKED")

    @unittest.skipIf(os.name == "nt", "POSIX symlink fixture")
    def test_ACL10_symlink_resolves_to_the_target_privacy_policy(self):
        link = self.file.with_name("symlink.env")
        link.symlink_to(self.file)
        self.assertEqual({"TOKEN": "synthetic-fixture"}, p.read_private_pairs(link))
        link.unlink()
        link.symlink_to(p.HERE / "backend.env.example")
        self.rejected(link, "BLOCKED")

    def test_ACL11_ACL12_cli_checks_privacy_before_parsing_and_redacts_failures(self):
        stdout = io.StringIO()
        with patch.object(p.sys, "argv", ["preflight", "--env-file", str(self.file)]), \
                patch.object(private_config.os, "fstat", side_effect=PermissionError), \
                patch.object(p, "parse_pairs") as parse, contextlib.redirect_stdout(stdout):
            self.assertEqual(2, p.main())
            parse.assert_not_called()
        report = stdout.getvalue()
        self.assertEqual("NOT_VERIFIED", json.loads(report)["filesystem_acl"])
        self.assertNotIn(self.file.name, report)
        self.assertNotIn("S-1-5-", report)
        self.assertNotIn("synthetic-fixture", report)


if __name__ == "__main__":
    unittest.main()
