"""Offline CUST-01 capture host and unchanged Customer regression suites on our own AVD."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess
import time

ROOT = pathlib.Path(__file__).resolve().parents[3]

def main(serial):
    cache = ROOT / ".cache/cust01"
    evidence = ROOT / "docs/design/cust01-evidence"
    evidence.mkdir(parents=True, exist_ok=True)
    app = "eu.taxido.customer.debug"
    def adb(*args):
        return subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True, timeout=300).stdout
    assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "taxido_cust01_api37"
    assert adb("shell", "getprop", "ro.build.version.sdk").decode().strip() == "37"
    build = ROOT / "mobile/customer-android/app/build/outputs/apk"
    adb("install", "-r", str(build / "debug/app-debug.apk"))
    adb("install", "-r", str(build / "androidTest/debug/app-debug-androidTest.apk"))
    adb("shell", "svc", "wifi", "disable"); adb("shell", "svc", "data", "disable")
    gates = []
    def instrument(label, name):
        out = adb("shell", "am", "instrument", "-w", "-r", "-e", "cust01Landscape", "yes" if "landscape" in label else "no", "-e", "class", "eu.taxido.customer." + name,
                  app + ".test/androidx.test.runner.AndroidJUnitRunner").decode("utf-8", errors="replace")
        (cache / (label + ".log")).write_text(out, encoding="utf-8")
        match = re.search(r"OK \((\d+) tests?\)", out)
        assert match and "FAILURES!!!" not in out and "INSTRUMENTATION_FAILED" not in out, out[-9000:]
        gates.append({"gate": label, "tests": int(match[1]), "status": "PASS", "failures": 0})
        print(label, "PASS", match[1], flush=True)
    adb("shell", "wm", "fixed-to-user-rotation", "enabled")
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "font_scale", "1")
    adb("shell", "wm", "density", "320")
    try:
        for width in (360, 384):
            adb("shell", "settings", "put", "system", "user_rotation", "0")
            adb("shell", "wm", "size", str(width * 2) + "x1600")
            adb("shell", "input", "keyevent", "82")
            instrument("cust01-" + str(width), "CustomerShellDeviceTest")
            instrument("ds01-" + str(width), "TaxidoComponentDeviceTest")
        adb("shell", "settings", "put", "system", "font_scale", "2")
        adb("shell", "settings", "put", "system", "user_rotation", "1")
        adb("shell", "wm", "user-rotation", "lock", "1")
        time.sleep(2)
        instrument("cust01-landscape", "CustomerShellDeviceTest")
        adb("shell", "wm", "user-rotation", "lock", "1")
        time.sleep(2)
        instrument("ds01-landscape", "TaxidoLandscapeDeviceTest")
    finally:
        adb("shell", "settings", "put", "system", "user_rotation", "0")
        adb("shell", "settings", "put", "system", "font_scale", "1")
        adb("shell", "wm", "fixed-to-user-rotation", "default")
    instrument("i23-ui-keystore", "CustomerUiSuite")
    instrument("i24-route-quote", "RouteUiDeviceTest")
    screenshots = []
    for name in sorted(adb("shell", "run-as", app, "ls", "no_backup").decode().splitlines()):
        name = name.strip()
        if not (name.startswith("cust01-") and name.endswith(".png")): continue
        raw = adb("exec-out", "run-as", app, "cat", "no_backup/" + name)
        assert raw.startswith(b"\x89PNG\r\n\x1a\n")
        (evidence / name).write_bytes(raw)
        screenshots.append({"file": name, "sha256": hashlib.sha256(raw).hexdigest(), "bytes": len(raw),
            "functional": "FUNCTIONAL_PASS", "accessibility": "NEOVERENÉ; automated semantics/focus/touch checks PASS",
            "visual": "VISUAL_APPROVAL_PENDING", "visualReferenceMatch": "PENDING", "liveProvider": "BLOCKED"})
    assert len(screenshots) == 69, "Expected all three window configurations"
    result = {"status": "PASS", "api": 37, "avd": "taxido_cust01_api37", "gates": gates, "screenshots": screenshots,
              "limits": ["Synthetic capture host; production FLAG_SECURE unchanged", "Not physical TalkBack/OEM", "No live Google", "Reference review pending"]}
    (evidence / "device-results.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print("Captured", len(screenshots), "synthetic screenshots", flush=True)

if __name__ == "__main__":
    parser = argparse.ArgumentParser(); parser.add_argument("--serial", required=True)
    main(parser.parse_args().serial)
