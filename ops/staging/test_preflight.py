import base64
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import preflight as p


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

    def test_finops_phase_b_blocks_the_central_google_opt_in(self):
        self.env["TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED"] = "true"
        self.blocked("GOOGLE_SERVER_USAGE_OFF", allow_live=True)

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
                        TAXIDO_EARNINGS_SANDBOX_ACTIVATION_REFERENCE="FIXTURE_STAGE_EARNINGS")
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
        for key in ("TAXIDO_GOOGLE_ROUTES_RETRIES", "TAXIDO_DISPATCH_AUTOMATIC_BOOKINGELEMENTS",
                    "TAXIDO_NOTIFICATIONS_PUSH_MAXATTEMPTS"):
            old = self.env[key]
            self.env[key] = "999"
            self.blocked("REVIEWED_SMOKE_LIMITS")
            self.env[key] = old

    def test_ad03_dependencies(self):
        self.env["TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED"] = "true"
        self.blocked("AD03_DEPENDENCIES", allow_live=True)

    def test_routes_need_key_and_real_coverage_file(self):
        self.env["TAXIDO_ROUTING_PROVIDER"] = "GOOGLE"
        self.blocked("ROUTES_KEY", allow_live=True)
        self.blocked("APPROVED_COVERAGE_FORMAT", allow_live=True)

    def test_coverage_rejects_overlap_and_malformed(self):
        file = self.folder / "coverage.json"
        cell = {"regionCode": "SK_TEST", "municipalityCode": "TEST", "minLatitude": 48,
                "maxLatitude": 49, "minLongitude": 17, "maxLongitude": 18}
        file.write_text(json.dumps({"approvalReference": "TEST_ONLY", "cells": [cell]}), encoding="utf-8")
        self.assertTrue(p.coverage_valid(file))
        file.write_text(json.dumps({"approvalReference": "TEST_ONLY", "cells": [cell, cell]}), encoding="utf-8")
        self.assertFalse(p.coverage_valid(file))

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


if __name__ == "__main__":
    unittest.main()
