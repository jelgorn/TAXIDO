"""Export only test identities, numeric results and statuses; never raw diagnostics."""

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def identifier(value, fallback):
    return value if re.fullmatch(r"[A-Za-z_$][A-Za-z0-9_.$]*", value) else fallback


def number(value):
    return value if re.fullmatch(r"[0-9]+(?:\.[0-9]+)?", value) else "0"


def sanitize(source, destination):
    destination.mkdir(parents=True, exist_ok=True)
    reports = sorted(source.glob("TEST-*.xml"))
    for index, report in enumerate(reports, start=1):
        try:
            original = ET.parse(report).getroot()
        except ET.ParseError:
            raise SystemExit("Cannot sanitize malformed Surefire XML.") from None
        cleaned = ET.Element("testsuite", name=identifier(original.get("name", ""), "unknown"))
        for key in ("tests", "failures", "errors", "skipped", "time"):
            cleaned.set(key, number(original.get(key, "0")))
        for case_index, case in enumerate(original.findall("testcase"), start=1):
            # Parameterized display names can contain runtime values. Keep only the method.
            method = case.get("name", "").split("(", 1)[0].split("[", 1)[0]
            method = identifier(method, "case")
            cleaned_case = ET.SubElement(
                cleaned,
                "testcase",
                name=f"{method}[case-{case_index}]",
                classname=identifier(case.get("classname", ""), "unknown"),
                time=number(case.get("time", "0")),
            )
            for status in ("failure", "error", "skipped"):
                if case.find(status) is not None:
                    ET.SubElement(cleaned_case, status).text = "Diagnostic content omitted."
        ET.ElementTree(cleaned).write(
            destination / f"surefire-{index:03d}.xml", encoding="utf-8", xml_declaration=True
        )
    (destination / "README.txt").write_text(
        f"Sanitized Surefire reports: {len(reports)}.\n"
        "Properties, parameter values, exception messages/stack traces and stdout/stderr are omitted.\n"
        "No XML reports can mean verify failed before tests. Reproduce locally for full diagnostics.\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    sanitize(Path(sys.argv[1]), Path(sys.argv[2]))
