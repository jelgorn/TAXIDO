import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import stat
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

import candidate_receipt
import candidate
import candidate_archive as archives


SCRIPT = Path(__file__).with_name("package_backend.py")
MIGRATION = "V1__fixture.sql"
SQL = b"SELECT 1;\n"


class PackageBackendTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.source = self.root / "build.jar"
        self.target = self.root / "ci-jar"
        self.payload = self.target / "backend.jar"
        self.git_inventory = self.enterContext(patch.object(
            candidate, "source_inventory", return_value=candidate.inventory([(MIGRATION, lambda: SQL)])))
        with zipfile.ZipFile(self.source, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", "Start-Class: eu.taxido.backend.TaxidoApplication\r\n"
                         "Implementation-Version: 0.1.0-SNAPSHOT\r\n")
            jar.writestr("BOOT-INF/classes/eu/taxido/backend/TaxidoApplication.class", b"fixture")
            for library in ("postgresql", "google-auth-library-oauth2-http", "spring-boot-mail"):
                jar.writestr(f"BOOT-INF/lib/{library}-1.jar", b"fixture")
            jar.writestr(f"BOOT-INF/classes/db/migration/{MIGRATION}", SQL)

    def package(self):
        with patch.object(sys, "argv", [str(SCRIPT), str(self.source), str(self.target)]), \
                patch.object(sys, "path", sys.path.copy()):
            runpy.run_path(str(SCRIPT), run_name="__main__")

    def reject(self, code):
        with self.assertRaises(SystemExit) as failure:
            self.package()
        self.assertEqual(f"Backend package validation failed: {code}.", failure.exception.code)
        self.assertEqual([self.source], list(self.root.iterdir()))

    def test_PKG01_valid_jar_is_packaged(self):
        self.package()
        self.assertEqual(self.payload.read_bytes(), self.source.read_bytes())
        self.assertEqual(self.git_inventory.return_value, candidate.jar_identity(self.payload)["migration_inventory"])
        self.assertEqual({self.source, self.target}, set(self.root.iterdir()))

    def test_PKG02_invalid_jar_leaves_no_payload(self):
        self.source.write_bytes(b"unfinished build")
        self.reject("ARCHIVE_INVALID")

    def test_PKG03_oversize_input_is_rejected_before_copy(self):
        with patch.object(archives, "ZIP_INPUT", self.source.stat().st_size - 1), patch.object(archives, "copy") as copy:
            self.reject("ARCHIVE_LIMIT")
        copy.assert_not_called()

    def test_PKG04_stream_limit_stops_writes_even_when_size_check_passes(self):
        writes = []
        copy = archives.copy

        def observe_writes(source, write, maximum, expected):
            def observe(data):
                writes.append(len(data))
                return write(data)

            copy(source, observe, maximum, expected)

        source_stat = self.source.stat()
        fstat = os.fstat
        accepted_size = SimpleNamespace(st_mode=stat.S_IFREG, st_size=16)

        def reported_size(fd):
            actual = fstat(fd)
            return accepted_size if os.path.samestat(actual, source_stat) else actual

        with patch.object(os, "fstat", side_effect=reported_size), patch.object(archives, "ZIP_INPUT", 16), \
                patch.object(archives, "CHUNK", 8), patch.object(archives, "copy", side_effect=observe_writes):
            self.reject("ARCHIVE_LIMIT")
        self.assertEqual([8, 8], writes)

    def test_PKG05_validated_copy_is_published_if_original_changes(self):
        original = self.source.read_bytes()
        validate = candidate.jar_identity

        def validate_copy(path):
            self.assertNotEqual(path, self.source)
            self.assertFalse(path.is_relative_to(self.target))
            self.assertFalse(self.target.exists())
            identity = validate(path)
            self.source.write_bytes(b"next build output")
            return identity

        with patch.object(candidate, "jar_identity", side_effect=validate_copy) as validated:
            self.package()
        validated.assert_called_once()
        self.assertEqual(original, self.payload.read_bytes())
        self.assertEqual(b"next build output", self.source.read_bytes())

    def test_PKG06_flyway_mismatch_leaves_no_payload(self):
        self.git_inventory.return_value = candidate.inventory([(MIGRATION, lambda: b"SELECT 2;\n")])
        self.reject("PACKAGED_FLYWAY_INVENTORY")

    def test_PKG07_io_failure_cleans_partial_temp_file(self):
        def failed_copy(source, write, maximum, expected):
            write(source.read(8))
            raise OSError("synthetic I/O failure")

        with patch.object(archives, "copy", side_effect=failed_copy):
            self.reject("PACKAGE_INPUT_OR_TOOL")

    def test_PKG08_receipt_matches_published_payload(self):
        self.package()
        checkout = {"repository": candidate.REPO, "sha": candidate.git("rev-parse", "HEAD").decode().strip(),
                    "tree": candidate.git("rev-parse", "HEAD^{tree}").decode().strip()}
        marker = self.root / "marker.json"
        marker.write_text(json.dumps(checkout), encoding="ascii")
        with patch.object(candidate_receipt, "source", return_value=checkout), \
                patch.object(candidate_receipt, "command", side_effect=['openjdk version "21.0.1"', "Apache Maven 3.9.9"]), \
                patch.object(os, "environ", os.environ | {"GITHUB_RUN_ID": "1", "GITHUB_RUN_ATTEMPT": "1"}), \
                contextlib.redirect_stdout(io.StringIO()):
            candidate_receipt.record("backend", marker, self.target)
        receipt = json.loads((self.target / "candidate-build.json").read_bytes())
        self.assertEqual(checkout, receipt["source"])
        self.assertEqual(self.payload.stat().st_size, receipt["size"])
        self.assertEqual(hashlib.sha256(self.payload.read_bytes()).hexdigest(), receipt["sha256"])

    def test_PKG09_existing_target_is_preserved(self):
        self.target.mkdir()
        self.payload.write_bytes(b"existing artifact")
        with self.assertRaises(SystemExit) as failure:
            self.package()
        self.assertEqual("Backend package validation failed: PACKAGE_TARGET_EXISTS.", failure.exception.code)
        self.assertEqual(b"existing artifact", self.payload.read_bytes())
        self.assertEqual([self.payload], list(self.target.iterdir()))
        self.assertEqual({self.source, self.target}, set(self.root.iterdir()))
