"""Build a portable gallery from the existing provider-off Playwright suite."""
import argparse
import html
import json
import os
from pathlib import Path
import platform
import shutil
import struct
import subprocess
from tempfile import TemporaryDirectory
import zipfile

WEB = Path(__file__).resolve().parents[1]
SCRIPTS = Path(__file__).resolve().parent
PLAYWRIGHT = ("node", "node_modules/@playwright/test/cli.js")
CAPTURE = (*PLAYWRIGHT, "test", "--config=playwright.spring.config.ts", "--grep=@visual-", "--reporter=list,json")


def identity():
    def git(*args):
        return subprocess.check_output(["git", "-C", WEB.parent, *args], env=env, text=True).strip()

    with TemporaryDirectory() as temp:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(temp) / "index"))
        git("read-tree", "HEAD")
        git("-c", "core.safecrlf=false", "add", "-A", "--", "web")
        tree = git("write-tree")
        return {"head": git("rev-parse", "HEAD"), "branch": git("branch", "--show-current"),
                **{path: git("rev-parse", f"{tree}:{path}") for path in
                   ["web", "web/src", "web/tests", "web/public", "backend", "mobile"]}}


def file_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def run_capture(raw):
    raw.mkdir()
    before = identity()
    result = raw / "playwright.json"
    subprocess.run([*CAPTURE, "--output", str(raw / "captures")], cwd=WEB, check=True,
                   env=dict(os.environ, TAXIDO_VISUAL_CAPTURE="1", NEXT_TELEMETRY_DISABLED="1",
                            TAXIDO_WEB_PREVIEW="false", PLAYWRIGHT_JSON_OUTPUT_FILE=str(result)))
    if before != identity():
        raise SystemExit("Web files changed during capture. Capture again from the intended tree.")
    file_json(raw / "source.json", before)


def add_history(rows, root, output):
    # Allowlist offline PNGs only. Leave Google basemap/widget screenshots and raw
    # execution/accounting files in the original local evidence directory.
    before = {
        "landing": "home", "sign-in-focus": "authentication", "route-provider-off": "booking",
        "vehicles-light": "selection", "checkout-light-full": "checkout", "active-empty": "tracking",
        "account-profile": "account",
    }
    fixtures = {
        "vehicles-light": "1440-category", "vehicles-dark": "390-category",
        "checkout-light-full": "1440-checkout", "checkout-dark-full": "390-checkout",
    }
    for row in list(rows):
        sid = row["id"]
        choices = []
        if sid in before:
            choices.append(("Before WEB-COLOR-01", "PREVIEW", root / "web-color-01" / f"before-{before[sid]}.png",
                            "60762a0241516de28c579eb96ce648c832ee3963", "Design preview · loopback only",
                            {"width": 1440, "height": 950}, "Light"))
        if sid in fixtures:
            choices.append(("Previous Variant B", "PRODUCTION_FIXTURE", root / "web-live-google" / f"PRODUCTION_FIXTURE-{fixtures[sid]}.png",
                            "cd16e05fa932fd589f29c5413269ee28d2aa155d", "Historical deterministic HTTP · Google OFF",
                            None, row["theme"]))
        for label, mode, src, identity_ref, fixture, viewport, theme in choices:
            if not src.is_file():
                continue
            image = f"images/{src.name}"
            shutil.copyfile(src, output / image)
            row.setdefault("comparisons", []).append({"image": image, "label": label, "mode": mode,
                "source": identity_ref, "fixture": fixture, "viewport": viewport, "theme": theme,
                "dimensions": png_size(src)})
            rows.append({"id": src.stem, "screen": row["screen"], "route": row["route"], "mode": mode,
                "theme": theme, "fixture": fixture, "image": image, "source": identity_ref,
                "viewport": viewport, "dimensions": png_size(src), "state": label, "status": "Historical",
                "limitations": "Archived comparison. State, viewport and fixtures can differ."})


def png_size(file):
    with file.open("rb") as stream:
        head = stream.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n" or head[12:16] != b"IHDR":
        raise ValueError(f"Invalid PNG: {file.name}")
    return list(struct.unpack(">II", head[16:24]))


def add_previous_gallery(rows, previous, output):
    """Carry over original images and compare captures with the same profile."""
    manifest = json.loads((previous / "manifest.json").read_text(encoding="utf-8"))
    current = {row["id"]: row for row in rows}

    def copy_picture(picture):
        source = (previous / picture["image"]).resolve()
        if not source.is_relative_to(previous / "images") or source.suffix.lower() != ".png":
            raise SystemExit("Previous gallery image is outside its PNG inventory.")
        image = Path("images/previous") / source.relative_to(previous / "images")
        target = output / image
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
        return {**picture, "image": image.as_posix()}

    for old in manifest["screenshots"]:
        if not old.get("image"):
            continue
        archived = copy_picture(old)
        archived.update(id="previous-" + old["id"], status="Historical")
        if old.get("comparisons"):
            archived["comparisons"] = [copy_picture(picture) for picture in old["comparisons"]]
        rows.append(archived)
        row = current.get(old["id"])
        if row and old["status"] == "Passed" and all(old[key] == row[key] for key in ("route", "theme", "viewport", "mode", "capture")):
            row.setdefault("comparisons", []).insert(0, {**archived, "label": old.get("comparisonLabel", "Previous candidate")})


LIVE = [
    {"id": "live-google-maps", "screen": "Route planner", "route": "/jazda", "state": "Live Google basemap · desktop and mobile",
     "mode": "LIVE_GOOGLE_LOCAL_BACKEND", "theme": "Light and forced .dark", "status": "Partial",
     "fixture": "Isolated Spring Boot/PostGIS · synthetic identity · Google demo Map ID",
     "limitations": "Original local web-live-google/review.html retains desktop (1440 px) and mobile (390 px) evidence. "
                    "The demo Map ID did not render Neutral Minimal. No Compute Routes call. The estimate returned 503 ROUTING_UNAVAILABLE "
                    "with Routes FINOPS inactive. Live geometry and checkout, billing, effective quotas and key restrictions remain unverified."},
    {"id": "live-google-places", "screen": "Address search", "route": "/jazda (isolated PlaceSearch)",
     "state": "Live autocomplete suggestions", "mode": "LIVE_GOOGLE_PLACES_PRODUCTION_COMPONENT",
     "theme": "See original", "status": "Partial", "fixture": "Production component harness without a map",
     "limitations": "Original local web-live-google/review.html retains the screenshot. The request limiter counted GetPlaceWidgetMetadata "
                    "against the GetPlace details budget and blocked actual Place Details before dispatch. Confirmed place details and selection remain unverified."},
]


def export(raw, output, history, extra_summary, previous):
    source = json.loads((raw / "source.json").read_text(encoding="utf-8"))
    stats = json.loads((raw / "playwright.json").read_text(encoding="utf-8"))["stats"]
    if stats["unexpected"] or stats["flaky"] or stats["skipped"]:
        raise SystemExit("The gallery requires a complete, successful capture.")
    output.mkdir()
    (output / "images").mkdir()
    (output / "candidate-baseline").mkdir()
    rows = []
    for metadata in sorted((raw / "captures").rglob("*.visual.json")):
        row = json.loads(metadata.read_text(encoding="utf-8"))
        name = f"{row['id']}.png"
        image = metadata.with_name(name)
        row.update(image=f"images/{name}", dimensions=png_size(image), source=source["web/src"],
                   fixtureTree=source["web/tests"], status="Passed")
        rows.append(row)
        shutil.copyfile(image, output / row["image"])
        if row["critical"]:
            shutil.copyfile(image, output / "candidate-baseline" / name)
    if not rows or len({row["id"] for row in rows}) != len(rows):
        raise SystemExit("Missing or duplicate screenshot metadata.")
    candidates = [row for row in rows if row["critical"]]
    file_json(output / "candidate-baseline" / "candidate.json", {
        "status": "Owner approval pending", "platform": {"Windows": "win32", "Linux": "linux", "Darwin": "darwin"}[platform.system()],
        "source": source, "browser": candidates[0]["browser"], "screenshots": [row["id"] + ".png" for row in candidates],
    })
    if history:
        add_history(rows, history, output)
    if previous:
        add_previous_gallery(rows, previous, output)
    rows.extend({**row, "source": "cd16e05fa932fd589f29c5413269ee28d2aa155d",
                 "fixtureTree": "cc67fd80ed878442ffb94e6e5c940d8f68e4ae74"} for row in LIVE)
    rows.append({"id": "local-backend", "screen": "Sign-in and account", "route": "/prihlasenie, /ucet",
                 "state": "Isolated integration", "mode": "LOCAL_BACKEND_PROVIDER_OFF", "theme": "Light",
                 "status": "See test summary", "source": source["web/src"], "fixtureTree": source["backend"],
                 "fixture": "Existing NextAuthBrowserFixture",
                 "limitations": "See test summary for execution status. Gallery images use deterministic HTTP fixtures or identified historical evidence."})
    row_routes = {row.get("requestedRoute", row["route"]) for row in rows if row["status"] == "Passed"}
    pages = {
        "/" + page.parent.relative_to(WEB / "src/app").as_posix().strip("/.")
        for page in (WEB / "src/app").rglob("page.tsx")
    }
    covered = {page for page in pages if page in row_routes or
               (page == "/moje-jazdy/[rideId]" and any(route.startswith("/moje-jazdy/") for route in row_routes))}
    if covered != pages:
        raise SystemExit(f"Uncovered app pages: {sorted(pages - covered)}")
    inventory = {"pages": sorted(covered), "additional": {
        "/stranka-neexistuje": "Custom 404 from not-found.tsx",
        "/driver-demo-map": "Gated Android bridge response. Provider-off customer export excludes it.",
        "/.well-known/assetlinks.json": "Machine-readable Android App Links response",
        "PREVIEW": "Shared URLs in Next dev. Illustrative trip states, receipt download, recruitment/support forms and payment method choices are preview-only."
    }, "coverage": [{key: row.get(key) for key in ("id", "route", "requestedRoute", "state", "mode", "viewport", "theme", "status")}
                    for row in rows]}
    summary = {"capture": {key: stats[key] for key in ("expected", "unexpected", "flaky", "skipped", "duration")},
               "captureCommand": list(CAPTURE), "source": source,
               "measurement": {"portableImages": sum(bool(row.get("image")) for row in rows),
                               "candidateBaselineBytes": sum(p.stat().st_size for p in (output / "candidate-baseline").glob("*.png"))}}
    if extra_summary:
        summary["verification"] = json.loads(extra_summary.read_text(encoding="utf-8"))
    file_json(output / "test-summary.json", summary)
    file_json(output / "manifest.json", {"source": source, "screenshots": rows})
    file_json(output / "coverage-inventory.json", inventory)
    (output / "OPEN.txt").write_text("Extract all files together. Open review.html in a browser.\n"
        "Use filters and click a screenshot to enlarge it. Capture metadata lives in manifest.json.\n"
        "Direct comparisons are included where archived material exists. Live evidence remains in its original local gallery.\n",
        encoding="utf-8")
    for name in ("gallery.css", "gallery.js"):
        shutil.copyfile(SCRIPTS / "visual-gallery" / name, output / name)
    template = (SCRIPTS / "visual-gallery" / "review.html").read_text(encoding="utf-8")
    # Inline JSON makes file:// usage independent of fetch/CORS.
    payload = json.dumps({"rows": rows, "source": source}, ensure_ascii=False).replace("<", "\\u003c")
    (output / "review.html").write_text(template.replace("<!-- DATA -->", payload), encoding="utf-8")
    archive = output.with_suffix(".zip")
    with zipfile.ZipFile(archive, "x", zipfile.ZIP_DEFLATED) as zipped:
        for path in sorted(output.rglob("*")):
            if path.is_file():
                zipped.write(path, path.relative_to(output).as_posix())
    with TemporaryDirectory() as temp, zipfile.ZipFile(archive) as zipped:
        if zipped.testzip():
            raise SystemExit("ZIP integrity failure")
        zipped.extractall(temp)
        subprocess.run(["node", str(SCRIPTS / "visual-gallery" / "validate.mjs"), str(Path(temp) / "review.html")],
                       cwd=WEB, check=True)
    print(f"Gallery: {output / 'review.html'}\nZIP: {archive} ({archive.stat().st_size:,} bytes)\n"
          f"Directory: {sum(path.stat().st_size for path in output.rglob('*') if path.is_file()):,} bytes")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    for name in ("capture", "export"):
        action = commands.add_parser(name)
        action.add_argument("raw", type=Path)
        action.add_argument("output", type=Path)
        action.add_argument("--history", type=Path, help="Local prior Codex capture root containing web-color-01 and web-live-google")
        action.add_argument("--summary", type=Path, help="Optional sanitized JSON summary of other checks")
        action.add_argument("--previous", type=Path, help="Previous portable gallery directory for archive and same-profile comparisons")
    args = parser.parse_args()
    if args.action == "capture":
        run_capture(args.raw.resolve())
    export(args.raw.resolve(), args.output.resolve(), args.history, args.summary,
           args.previous.resolve() if args.previous else None)


if __name__ == "__main__":
    main()
