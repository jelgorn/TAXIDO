"""Offline DS-01 tooling regressions; all writes stay in a disposable copy."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
DESIGN = Path("docs/design")
CUSTOMER = Path("mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design")


class Ds01ToolingTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="taxido-ds01-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        files = [DESIGN / name for name in (
            "generate_ds01.py", "audit_ds01.py", "05-developer-handoff-v1-original.md",
            "design-tokens.reference.json", "design-tokens.implementation.json",
            "ds01-evidence/font-provenance.json", "ds01-evidence/contrast-results.json",
        )]
        files += [CUSTOMER / "TaxidoTokens.kt", CUSTOMER / "TaxidoType.kt"]
        provenance = json.loads((ROOT / DESIGN / "ds01-evidence/font-provenance.json").read_text(encoding="utf-8"))
        files += [Path(path) for item in provenance["files"] for path in item["paths"] if path.startswith("mobile/")]
        for relative in files:
            target = self.root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, target)

    def run_tool(self, name, *arguments, success=True):
        result = subprocess.run(
            [sys.executable, "-B", str(self.root / DESIGN / name), *arguments],
            cwd=self.root, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=20,
        )
        self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
        return result.stdout + result.stderr

    def snapshot(self):
        return {p.relative_to(self.root).as_posix(): (hashlib.sha256(p.read_bytes()).hexdigest(), p.stat().st_mtime_ns)
                for p in self.root.rglob("*") if p.is_file()}

    def test_checks_are_read_only_and_audit_keeps_all_customer_pairs(self):
        before = self.snapshot()
        self.run_tool("generate_ds01.py", "--check")
        self.assertIn("58 Customer contrast pairs PASS", self.run_tool("audit_ds01.py"))
        self.assertEqual(self.snapshot(), before)

    def test_generation_is_idempotent_and_only_creates_customer_outputs(self):
        for name in ("TaxidoTokens.kt", "TaxidoType.kt"):
            (self.root / CUSTOMER / name).unlink()
        before = self.snapshot()
        self.run_tool("generate_ds01.py")
        generated = self.snapshot()
        self.assertEqual(set(generated) - set(before), {
            (CUSTOMER / "TaxidoTokens.kt").as_posix(), (CUSTOMER / "TaxidoType.kt").as_posix(),
        })
        self.run_tool("generate_ds01.py")
        self.assertEqual(self.snapshot(), generated)
        self.run_tool("generate_ds01.py", "--check")
        self.assertFalse((self.root / "web").exists())

    def test_motion_values_come_from_the_spec(self):
        path = self.root / DESIGN / "design-tokens.implementation.json"
        spec = json.loads(path.read_text(encoding="utf-8"))
        spec["customerMotion"].update(screenMs=241, pressedScale=.95)
        path.write_text(json.dumps(spec), encoding="utf-8")
        self.assertIn("Mapping drift", self.run_tool("generate_ds01.py", "--check", success=False))
        self.run_tool("generate_ds01.py")
        tokens = (self.root / CUSTOMER / "TaxidoTokens.kt").read_text(encoding="utf-8")
        self.assertIn("const val screenMs = 241\n", tokens)
        self.assertIn("const val pressedScale = 0.95f\n", tokens)

    def test_check_rejects_missing_output_without_recreating_it(self):
        (self.root / CUSTOMER / "TaxidoTokens.kt").unlink()
        before = self.snapshot()
        self.assertIn("Mapping drift", self.run_tool("generate_ds01.py", "--check", success=False))
        self.assertEqual(self.snapshot(), before)

    def test_mapping_drift_fails_generator_check_and_audit(self):
        path = self.root / CUSTOMER / "TaxidoType.kt"
        path.write_bytes(path.read_bytes() + b"\n// drift\n")
        for tool in ("generate_ds01.py", "audit_ds01.py"):
            with self.subTest(tool=tool):
                arguments = ("--check",) if tool == "generate_ds01.py" else ()
                self.assertIn("Mapping drift", self.run_tool(tool, *arguments, success=False))

    def test_reference_integrity_fails_both_tools(self):
        path = self.root / DESIGN / "design-tokens.reference.json"
        path.write_bytes(path.read_bytes() + b"\n")
        self.run_tool("generate_ds01.py", "--check", success=False)
        self.assertIn("Reference modified", self.run_tool("audit_ds01.py", success=False))

    def test_font_hash_failure_is_not_skipped(self):
        path = self.root / "mobile/driver-android/app/src/main/res/font/lato_regular.ttf"
        path.write_bytes(path.read_bytes() + b"drift")
        self.assertIn("Font/license drift", self.run_tool("audit_ds01.py", success=False))

    def test_low_contrast_generated_mapping_fails_audit(self):
        path = self.root / DESIGN / "design-tokens.implementation.json"
        spec = json.loads(path.read_text(encoding="utf-8"))
        spec["semantic"]["foreground"] = "page"
        path.write_text(json.dumps(spec), encoding="utf-8")
        self.run_tool("generate_ds01.py")
        self.assertIn("foreground/background", self.run_tool("audit_ds01.py", success=False))

    def test_write_option_cannot_overwrite_historical_evidence(self):
        before = self.snapshot()
        self.assertIn("immutable", self.run_tool("audit_ds01.py", "--write", success=False))
        self.assertEqual(self.snapshot(), before)


if __name__ == "__main__":
    unittest.main()
