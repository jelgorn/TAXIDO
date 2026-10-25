import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from sanitize_surefire import sanitize


class SanitizeSurefireTest(unittest.TestCase):
    def test_removes_sensitive_diagnostics_but_keeps_results_and_method(self):
        with tempfile.TemporaryDirectory() as temporary:
            source = Path(temporary) / "raw"
            source.mkdir()
            output = Path(temporary) / "safe"
            canary = "SENSITIVE_CANARY_DO_NOT_UPLOAD"
            (source / "TEST-demo.xml").write_text(
                f'''<testsuite name="eu.taxido.backend.DemoTest" tests="2" failures="1" errors="1" skipped="0" time="1.2">
                <properties><property name="password" value="{canary}"/></properties>
                <testcase name="retry(String)[{canary}]" classname="eu.taxido.backend.DemoTest" time="0.2">
                <failure message="{canary}">{canary}</failure><system-out>{canary}</system-out></testcase>
                <testcase name="other" classname="eu.taxido.backend.DemoTest"><error type="{canary}">{canary}</error></testcase>
                <system-out>{canary}</system-out><system-err>{canary}</system-err></testsuite>''',
                encoding="utf-8",
            )
            sanitize(source, output)
            report = (output / "surefire-001.xml").read_text(encoding="utf-8")
            self.assertNotIn(canary, report)
            self.assertNotIn("properties", report)
            self.assertNotIn("system-out", report)
            self.assertNotIn("system-err", report)
            root = ET.fromstring(report)
            self.assertEqual(root.get("failures"), "1")
            self.assertEqual(root.get("errors"), "1")
            self.assertEqual(root.find("testcase").get("name"), "retry[case-1]")
            self.assertIsNotNone(root.find("testcase/failure"))
            self.assertIsNotNone(root.findall("testcase")[1].find("error"))

    def test_malformed_xml_never_becomes_an_uploaded_raw_report(self):
        with tempfile.TemporaryDirectory() as temporary:
            source = Path(temporary) / "raw"
            source.mkdir()
            output = Path(temporary) / "safe"
            (source / "TEST-broken.xml").write_text("<broken SENSITIVE_CANARY", encoding="utf-8")
            with self.assertRaisesRegex(SystemExit, "Cannot sanitize malformed Surefire XML"):
                sanitize(source, output)
            self.assertEqual(list(output.iterdir()), [])

    def test_missing_reports_produce_only_a_safe_explanation(self):
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary) / "safe"
            sanitize(Path(temporary) / "missing", output)
            self.assertEqual([path.name for path in output.iterdir()], ["README.txt"])
            self.assertIn("reports: 0", (output / "README.txt").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
