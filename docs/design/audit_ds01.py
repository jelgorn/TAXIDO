"""Audit Customer DS-01 mappings/contrast and Android font provenance; not current Web/Driver UI."""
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
        "05-developer-handoff-v1-original.md": "043bc04896f4c2b5183b62311fc338eb06ffb300ee0cf78360c2ae5b24b0a05b",
        "design-tokens.reference.json": "c0799ff3333d2cb2e1c41ce0ed39864d21ab73094aa9f13f8172210331a0832f",
    }
    for name, expected in references.items():
        raw = (ROOT / "docs/design" / name).read_bytes()
        raw.decode("utf-8", errors="strict")
        assert hashlib.sha256(raw).hexdigest() == expected, f"Reference modified: {name}"
    generated = platform_files()
    for path, expected in generated.items():
        assert (ROOT / path).read_bytes() == expected.encode("utf-8"), f"Mapping drift: {path}"
    provenance = json.loads((ROOT / "docs/design/ds01-evidence/font-provenance.json").read_text(encoding="utf-8"))
    retired_web_fonts = {
        "web/public/fonts/lato/Lato-Regular.ttf",
        "web/public/fonts/lato/Lato-Bold.ttf",
        "web/public/fonts/lato/OFL.txt",
    }
    retired_fonts = []
    glyphs = "ÁÄČĎÉÍĹĽŇÓÔŔŠŤÚÝŽáäčďéíĺľňóôŕšťúýž€0123456789"
    for item in provenance["files"]:
        for path in item["paths"]:
            if path in retired_web_fonts:
                assert not (ROOT / path).exists(), f"Retired web font path restored; review ownership: {path}"
                retired_fonts.append(path)
                continue
            raw = (ROOT / path).read_bytes()
            assert hashlib.sha256(raw).hexdigest() == item["sha256"], f"Font/license drift: {path}"
            if path.endswith(".ttf"):
                assert all(font_has_glyph(raw, ord(char)) for char in glyphs), f"Missing Slovak/EUR glyph: {path}"
    assert set(retired_fonts) == retired_web_fonts, "Retired web font provenance changed"
    reference = json.loads((ROOT / "docs/design/design-tokens.reference.json").read_text(encoding="utf-8"))
    spec = json.loads((ROOT / "docs/design/design-tokens.implementation.json").read_text(encoding="utf-8"))
    # Measure the actual Customer palette/aliases, not the retired web CSS or a second palette.
    tokens = (ROOT / "mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTokens.kt").read_text(encoding="utf-8")
    measured, reference_failures = [], []
    for mode in ("light", "dark"):
        title = mode.title()
        block = re.search(r'object ' + title + r' \{(.*?)\n    \}', tokens, re.S)[1]
        primitives = dict(re.findall(r'val (\w+) = Color\(0xFF([A-Fa-f0-9]{6})\)', block))
        aliases = re.search(r'internal val ' + title + r'TaxidoColors = TaxidoColors\((.*?)\n\)', tokens, re.S)[1]
        roles = dict(re.findall(r'(\w+) = TaxidoPalette\.' + title + r'\.(\w+),', aliases))
        assert roles.keys() == spec["semantic"].keys(), f"Missing Customer semantic roles: {mode}"
        colors = {key: "#" + primitives[value] for key, value in roles.items()}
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
    return {"status": "PASS_FOR_CUSTOMER_PILOT_PAIRS_ONLY", "referenceHashes": references,
            "platformMappingFiles": list(generated), "fontGlyphCoverage": glyphs,
            "retiredWebFontPaths": retired_fonts,
            "measuredPairs": measured, "referenceBorderAssessment": reference_failures,
            "scope": "Customer DS-01 mapping/contrast and both Android font copies only. Web/Driver token generation is retired; no current Web/Driver contrast, whole-screen, map overlay, physical TalkBack or live-provider certification."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    if args.write:
        parser.error("Historical contrast-results.json is immutable; run without --write for a read-only audit.")
    result = audit()
    print(f"DS-01: reference integrity, Customer mapping, Android Slovak fonts and {len(result['measuredPairs'])} Customer contrast pairs PASS")
    print("Retired DS-01 Web outputs/fonts excluded explicitly; current Web/Driver UI contrast is not certified.")
