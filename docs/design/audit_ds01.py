"""Read actual generated mappings, reference integrity, font coverage and all pilot pairs."""
import argparse
import hashlib
import json
import pathlib
import re
import struct
import sys
sys.dont_write_bytecode = True
from generate_ds01 import ROOT, platform_files


def ratio(a, b):
    def luminance(color):
        values = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
        linear = [v / 12.92 if v <= 0.04045 else ((v + .055) / 1.055) ** 2.4 for v in values]
        return sum(v * weight for v, weight in zip(linear, [.2126, .7152, .0722]))
    low, high = sorted([luminance(a), luminance(b)])
    return (high + .05) / (low + .05)


def font_has_glyph(data, codepoint):
    def u16(offset):
        return struct.unpack_from(">H", data, offset)[0]
    tables = {data[12 + i * 16:16 + i * 16]: struct.unpack_from(">II", data, 20 + i * 16)
              for i in range(u16(4))}
    start, _ = tables[b"cmap"]
    for i in range(u16(start + 2)):
        record = start + 4 + i * 8
        platform, encoding, offset = struct.unpack_from(">HHI", data, record)
        if platform not in (0, 3) or platform == 3 and encoding not in (1, 10):
            continue
        sub = start + offset
        fmt = u16(sub)
        if fmt == 12:
            for j in range(struct.unpack_from(">I", data, sub + 12)[0]):
                first, last, glyph = struct.unpack_from(">III", data, sub + 16 + j * 12)
                if first <= codepoint <= last and glyph + codepoint - first:
                    return True
        elif fmt == 4 and codepoint <= 0xffff:
            count = u16(sub + 6) // 2
            ends = sub + 14
            starts = ends + 2 * count + 2
            deltas = starts + 2 * count
            ranges = deltas + 2 * count
            for j in range(count):
                if u16(starts + j * 2) <= codepoint <= u16(ends + j * 2):
                    delta = u16(deltas + j * 2)
                    relative = u16(ranges + j * 2)
                    glyph = (codepoint + delta) & 0xffff if relative == 0 else u16(
                        ranges + j * 2 + relative + 2 * (codepoint - u16(starts + j * 2)))
                    if relative and glyph:
                        glyph = (glyph + delta) & 0xffff
                    if glyph:
                        return True
    return False


def audit():
    references = {
        "05-developer-handoff.md": "043bc04896f4c2b5183b62311fc338eb06ffb300ee0cf78360c2ae5b24b0a05b",
        "design-tokens.reference.json": "c0799ff3333d2cb2e1c41ce0ed39864d21ab73094aa9f13f8172210331a0832f",
    }
    for name, expected in references.items():
        raw = (ROOT / "docs/design" / name).read_bytes()
        raw.decode("utf-8", errors="strict")
        assert hashlib.sha256(raw).hexdigest() == expected, f"Reference modified: {name}"
    generated = platform_files()
    for path, expected in generated.items():
        assert (ROOT / path).read_bytes() == expected.encode("utf-8"), f"Mapping drift: {path}"
    provenance = json.loads((ROOT / "docs/design/ds01-evidence/font-provenance.json").read_text())
    glyphs = "ÁÄČĎÉÍĹĽŇÓÔŔŠŤÚÝŽáäčďéíĺľňóôŕšťúýž€0123456789"
    for item in provenance["files"]:
        for path in item["paths"]:
            raw = (ROOT / path).read_bytes()
            assert hashlib.sha256(raw).hexdigest() == item["sha256"], f"Font/license drift: {path}"
            if path.endswith(".ttf"):
                assert all(font_has_glyph(raw, ord(char)) for char in glyphs), f"Missing Slovak/EUR glyph: {path}"
    reference = json.loads((ROOT / "docs/design/design-tokens.reference.json").read_text())
    spec = json.loads((ROOT / "docs/design/design-tokens.implementation.json").read_text())
    # Read CSS primitive values rather than calculating against a second hand-written palette.
    css = (ROOT / "web/src/shared/ui/design-system/tokens.css").read_text()
    measured, reference_failures = [], []
    for mode in ("light", "dark"):
        block = re.search(r'data-tx-theme="' + mode + r'"\] \{(.*?)\n\}', css, re.S)[1]
        primitives = dict(re.findall(r"--tx-primitive-([a-z-]+): (#[A-Fa-f0-9]{6});", block))
        def name(key):
            return re.sub(r"([A-Z])", lambda m: "-" + m[1].lower(), key)
        colors = {key: primitives[name(value)] for key, value in spec["semantic"].items()}
        pairs = []
        for host in ("background", "surface", "surfaceAlt", "selected"):
            pairs += [(text, host, 4.5) for text in ("foreground", "mutedForeground", "primary")]
            pairs += [(indicator, host, 3) for indicator in ("focus", "border")]
        pairs += [(a, b, 4.5) for a, b in [
            ("onPrimary", "primary"), ("onPrimary", "primaryPressed"),
            ("onSelected", "selected"), ("onSelected", "surfaceRaised"),
            ("onDisabled", "disabled"), ("onPrimary", "danger"),
            ("danger", "dangerBackground"), ("success", "successBackground"),
            ("warning", "warningBackground"),
        ]]
        for foreground, background, threshold in pairs:
            value = ratio(colors[foreground], colors[background])
            assert value >= threshold, f"{mode} {foreground}/{background}: {value}"
            measured.append({"theme": mode, "foreground": foreground, "background": background,
                             "colors": [colors[foreground], colors[background]], "ratio": round(value, 4),
                             "threshold": threshold, "status": "PASS"})
        for host in ("surface", "alt", "page", "soft"):
            value = ratio(reference["theme"][mode]["line"], reference["theme"][mode][host])
            reference_failures.append({"theme": mode, "pair": "line/" + host, "ratio": round(value, 4),
                                       "interactiveThreshold": 3, "interactiveUse": "REJECTED" if value < 3 else "PASS",
                                       "resolution": "line remains decorative; interactive border aliases muted"})
    return {"status": "PASS_FOR_PILOT_PAIRS_ONLY", "referenceHashes": references,
            "platformMappingFiles": list(generated), "fontGlyphCoverage": glyphs,
            "measuredPairs": measured, "referenceBorderAssessment": reference_failures,
            "scope": "No whole-screen, map overlay, physical TalkBack or live-provider certification."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    result = audit()
    if args.write:
        (ROOT / "docs/design/ds01-evidence/contrast-results.json").write_text(
            json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    print(f"DS-01: reference integrity, 3-platform mapping, Slovak fonts and {len(result['measuredPairs'])} contrast pairs PASS")
