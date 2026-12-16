import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import preflight_gopay04a as scenario
from test_preflight import private_fixture


class ClosedScenarioAPreflightTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.run_dir = Path(temp.name)
        self.addCleanup(patch.stopall)
        patch.object(scenario, "RUN", self.run_dir).start()
        patch.object(scenario, "DB_RUN", self.run_dir).start()
        patch.object(scenario, "verified_jar", return_value=True).start()
        (self.run_dir / "cert.pem").touch()
        (self.run_dir / "application-staging.properties").write_bytes(
            (scenario.HERE / "application-staging.properties").read_bytes())
        self.coverage = self.run_dir / "coverage.json"
        self.coverage.write_text(json.dumps({"approvalReference": scenario.APPROVAL, "cells": [scenario.CELL]}))
        self.env = scenario.closed_config()
        self.env.update(SPRING_CONFIG_ADDITIONAL_LOCATION="file:" + (self.run_dir / "application-staging.properties").as_posix(),
                        TAXIDO_DB_URL=f"jdbc:postgresql://localhost:18543/{scenario.DB}?sslmode=verify-full&sslrootcert={self.run_dir.as_posix()}/cert.pem",
                        TAXIDO_DB_APP_PASSWORD="a" * 32, TAXIDO_VERIFICATION_HMAC_SECRET="A" * 43,
                        TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE=str(self.coverage))
        private_fixture(self.coverage)
        private_fixture(self.run_dir / "cert.pem")

    def test_exact_closed_contract(self):
        self.assertTrue(all(scenario.validate(self.env).values()))

    def test_blocks_other_providers_or_activation(self):
        for key, value in (("TAXIDO_ROUTING_PROVIDER", "GOOGLE"), ("TAXIDO_GOOGLE_ROUTES_ENDPOINT", "http://192.0.2.1:15000"),
                           ("TAXIDO_GOPAY_ENABLED", "true"), ("TAXIDO_GOPAY_CHECKOUT_ENABLED", "true"),
                           ("TAXIDO_GOPAY_PRODUCTION_APPROVED", "true"), ("TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET", "unexpected"),
                           ("TAXIDO_DISPATCH_AUTOMATIC_ENABLED", "true"), ("TAXIDO_SMTP_HOST", "smtp.example.test"),
                           ("SPRING_FLYWAY_ENABLED", "true")):
            with self.subTest(key=key):
                self.assertFalse(scenario.validate({**self.env, key: value})["EXACT_CLOSED_SCENARIO_A_ENV"])

    def test_rejects_wrong_db_or_weaker_tls(self):
        for old, new in (("verify-full", "verify-ca"), (scenario.DB, "taxido_staging"),
                         ("localhost:18543", "127.0.0.2:18543"), ("localhost:18543", "localhost:5432")):
            with self.subTest(new=new):
                self.assertFalse(scenario.valid_db_url(self.env["TAXIDO_DB_URL"].replace(old, new)))

    def test_rejects_out_of_scope_cell_or_approval(self):
        for reference, cell in (("", scenario.CELL), (scenario.APPROVAL, {**scenario.CELL, "minLatitude": 48.1})):
            self.coverage.write_text(json.dumps({"approvalReference": reference, "cells": [cell]}))
            self.assertFalse(scenario.valid_coverage(self.coverage))
