"""Run DS-01 only on its own offline emulator; preserve synthetic screenshot evidence."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess
import time

ROOT = pathlib.Path(__file__).resolve().parents[2]


def run_gate(serial, product, capture_screenshots=False):
    if product == "driver":
        import importlib.util
        spec = importlib.util.spec_from_file_location("driver_device_tests", ROOT / "mobile/driver-android/scripts/run_device_tests.py")
        runner = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(runner)
        return runner.main(serial, capture_screenshots)
    if capture_screenshots:
        raise ValueError('Use --capture-screenshots with --product driver')
    package = "eu.taxido.customer" if product == "customer" else "eu.taxido.mobile"
    app = package + ".debug"
    cache = ROOT / ".cache/ds01"
    cache.mkdir(parents=True, exist_ok=True)
    evidence = ROOT / f"docs/design/ds01-evidence/{product}-android"
    evidence.mkdir(parents=True, exist_ok=True)

    def adb(*args):
        return subprocess.run(["adb", "-s", serial, *args], capture_output=True, check=True, timeout=300).stdout

    assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "taxido_ds01_api37", "Use the dedicated DS01 emulator only"
    adb("shell", "svc", "wifi", "disable")
    adb("shell", "svc", "data", "disable")
    build = ROOT / f"mobile/{product}-android/app/build/outputs/apk"
    adb("install", "-r", str(build / "debug/app-debug.apk"))
    adb("install", "-r", str(build / "androidTest/debug/app-debug-androidTest.apk"))
    results = []

    def instrument(label, classes):
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", classes,
                     app + ".test/androidx.test.runner.AndroidJUnitRunner").decode("utf-8", errors="replace")
        (cache / f"{product}-{label}.log").write_text(output, encoding="utf-8")
        match = re.search(r"OK \((\d+) tests?\)", output)
        assert match and "FAILURES!!!" not in output and "INSTRUMENTATION_FAILED" not in output, output[-7000:]
        results.append({"gate": label, "tests": int(match[1]), "failures": 0, "status": "PASS"})
        print(product, label, "PASS", match[1], flush=True)

    try:
        adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
        adb("shell", "settings", "put", "system", "user_rotation", "0")
        adb("shell", "settings", "put", "system", "font_scale", "1")
        adb("shell", "wm", "density", "320")
        for width in (360, 384):
            adb("shell", "wm", "size", f"{width * 2}x1600")
            adb("shell", "input", "keyevent", "82")
            instrument(f"components-{width}dp", package + ".TaxidoComponentDeviceTest")
        adb("shell", "settings", "put", "system", "font_scale", "2.0")
        adb("shell", "settings", "put", "system", "user_rotation", "1")
        # Bounded platform configuration propagation; never waits on a domain command.
        time.sleep(2)
        instrument("landscape-os-font200", package + ".TaxidoLandscapeDeviceTest")
    finally:
        adb("shell", "settings", "put", "system", "user_rotation", "0")
        adb("shell", "settings", "put", "system", "font_scale", "1")
    if product == "customer":
        instrument("i23-ui-security", package + ".CustomerUiSuite")
        instrument("i24-route-ui", package + ".RouteUiDeviceTest")
    else:
        classes = ["LoginUiDeviceTest", "DriverUiDeviceTest", "ActiveRideUiDeviceTest",
                   "NotificationUiDeviceTest", "ShiftUiDeviceTest", "NavigationUiDeviceTest", "SecureStorageDeviceTest"]
        instrument("driver-ui-security", ",".join(package + "." + name for name in classes))
    names = adb("shell", "run-as", app, "ls", "no_backup").decode().splitlines()
    names = [name.strip() for name in names if name.startswith("ds01-") and name.endswith(".png")]
    assert len(names) == 34, f"Expected 34 isolated screenshots, got {len(names)}"
    screenshots = []
    for name in sorted(names):
        raw = adb("exec-out", "run-as", app, "cat", "no_backup/" + name)
        assert raw.startswith(b"\x89PNG\r\n\x1a\n")
        (evidence / name).write_bytes(raw)
        screenshots.append({"file": name, "sha256": hashlib.sha256(raw).hexdigest(), "bytes": len(raw)})
    result = {"status": "PASS", "product": product, "api": 37, "emulator": "taxido_ds01_api37",
              "network": "wifi and mobile data disabled; Driver legacy notification UI uses loopback base only; provider credentials empty",
              "portraitDp": [360, 384], "portraitFontScale": [1, 2],
              "landscape": "real OS orientation with font_scale=2",
              "gates": results, "screenshots": screenshots,
              "limits": ["not physical TalkBack", "not Google/Firebase live", "not real Spring E2E"]}
    (evidence / "results.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8", newline="\n")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--product", choices=["customer", "driver"], required=True)
    parser.add_argument("--capture-screenshots", action="store_true", help="Opt-in Driver capture and export")
    args = parser.parse_args()
    run_gate(args.serial, args.product, args.capture_screenshots)
