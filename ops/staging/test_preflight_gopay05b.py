"""Offline B artifact/activation boundary; no network or database."""
import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile
import preflight_gopay05b as gate


class ArchiveTest(unittest.TestCase):
    def test_only_unchanged_production_jar_and_exact_v40_inventory_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "backend.jar"
            def build(extra=None, count=40, first=1):
                with zipfile.ZipFile(path, "w") as archive:
                    for version in range(first, first + count):
                        archive.writestr(f"BOOT-INF/classes/db/migration/V{version}__fixture.sql", "")
                    for name in ("payments/infrastructure/GoPayPaymentGateway", "dispatch/infrastructure/GoogleRouteMatrixEtaProvider"):
                        archive.writestr("BOOT-INF/classes/eu/taxido/backend/" + name + ".class", "")
                    if extra:
                        archive.writestr("BOOT-INF/classes/eu/taxido/backend/" + extra + ".class", "")
                return hashlib.sha256(path.read_bytes()).hexdigest()
            expected = build()
            self.assertTrue(gate.validate_archive(path, expected))
            self.assertFalse(gate.validate_archive(path, "0" * 64))
            self.assertFalse(gate.validate_archive(path, build("GoPayTestConfiguration")))
            for count, first in ((26, 1), (39, 1), (41, 1), (40, 2)):
                with self.subTest(count=count, first=first):
                    self.assertFalse(gate.validate_archive(path, build(count=count, first=first)))

    def test_no_active_runtime_or_public_origin_can_be_called_preparation(self):
        state = {"proposedProperties": {}, "financialSession": False, "workerEnabled": False, "checkoutEnabled": False, "publicOrigin": None}
        self.assertTrue(gate.validate_properties(state)["NOT_ACTIVATED"])
        for field, value in (("financialSession", True), ("workerEnabled", True), ("checkoutEnabled", True), ("publicOrigin", "https://live.trycloudflare.com")):
            with self.subTest(field=field):
                changed = {**state, field: value}
                self.assertFalse(gate.validate_properties(changed)["NOT_ACTIVATED"])
        self.assertFalse(all(gate.validate_properties(state).values()))


if __name__ == "__main__":
    unittest.main()
