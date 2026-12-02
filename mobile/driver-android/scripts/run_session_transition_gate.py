#!/usr/bin/env python3
"""Verify Android session bootstrap after externally stopping the fixture process."""

import argparse
import hashlib
import json
import queue
import re
import subprocess
import threading
import time
import uuid
from pathlib import Path


APPS = {
    "customer": ("eu.taxido.customer", "SecureStorageDeviceTest", 3),
    "driver": ("eu.taxido.mobile", "LogoutStorageDeviceTest", 5),
}
SCENARIOS = (
    "logout-ready", "rotating", "prepared", "before-seal", "switch-before-seal",
    "granted-before-write", "logout-granted", "switch-granted", "write-failed",
    "logout-sealed", "logout-complete", "switch-clearing", "switch-cleared", "switch-complete",
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--customer-apks", type=Path, required=True, help="app/outputs/apk directory")
    parser.add_argument("--driver-apks", type=Path, required=True, help="app/outputs/apk directory")
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--raw-output", type=Path, help="directory for synthetic instrumentation output")
    args = parser.parse_args()
    if args.raw_output is not None:
        args.raw_output.mkdir(parents=True, exist_ok=True)
    adb = [args.adb, "-s", args.serial]

    def command(*parts):
        return subprocess.check_output([*adb, *parts], text=True, timeout=90).strip()

    def git(*parts):
        return subprocess.check_output(["git", *parts], text=True).strip()

    if not re.fullmatch(r"emulator-\d+", args.serial) or command("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Select a dedicated Android emulator")
    if git("status", "--porcelain"):
        raise RuntimeError("Record evidence from a clean source revision")
    api = int(command("shell", "getprop", "ro.build.version.sdk"))
    if api != 37:
        raise RuntimeError(f"Expected Android API 37, got {api}")
    result = {
        "sha": git("rev-parse", "HEAD"),
        "git_tree": git("rev-parse", "HEAD^{tree}"),
        "api": api,
        "apps": {},
        "process_boundaries": [],
    }
    run = uuid.uuid4().hex

    def instrument(app, test, *extras):
        pkg = APPS[app][0]
        return [
            *adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", f"{pkg}.{test}",
            *extras, f"{pkg}.debug.test/androidx.test.runner.AndroidJUnitRunner",
        ]

    def phase(app, scenario, name):
        return instrument(
            app, "SessionTransitionDeviceTest#processBoundary",
            "-e", "session_gate_id", run, "-e", "session_gate_case", scenario,
            "-e", "session_gate_phase", name,
        )

    def stop_at_barrier(app, scenario):
        package = APPS[app][0] + ".debug"
        lines = queue.Queue()
        with subprocess.Popen(phase(app, scenario, "prepare"), stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True) as process:
            def read_lines():
                for line in process.stdout:
                    lines.put(line)
                lines.put(None)

            threading.Thread(target=read_lines, daemon=True).start()
            deadline = time.monotonic() + 40
            try:
                while True:
                    try:
                        line = lines.get(timeout=max(0, deadline - time.monotonic()))
                    except queue.Empty:
                        raise RuntimeError(f"{app}/{scenario}: barrier timed out") from None
                    if line is None:
                        raise RuntimeError(f"{app}/{scenario}: process exited before barrier")
                    signal = re.fullmatch(rf"INSTRUMENTATION_STATUS: session_gate=held:{scenario}:(\d+)", line.strip())
                    if signal:
                        old_pid = signal[1]
                        break
                if command("shell", "pidof", package) != old_pid:
                    raise RuntimeError(f"{app}/{scenario}: barrier PID is not the application")
                command("shell", "am", "force-stop", package)
                check = subprocess.run([*adb, "shell", "pidof", package], capture_output=True, text=True, timeout=10)
                if check.returncode != 1 or check.stdout.strip() or check.stderr.strip():
                    raise RuntimeError(f"{app}/{scenario}: old process still present or adb failed")
                return int(old_pid)
            finally:
                if process.poll() is None:
                    process.kill()

    def save_output(name, output):
        if args.raw_output is not None:
            (args.raw_output / f"{name}.txt").write_text(output, encoding="utf-8")

    def probe(app, scenario, old_pid):
        output = subprocess.check_output(phase(app, scenario, "probe"), text=True, timeout=60)
        save_output(f"{app}-{scenario}", output)
        match = re.search(rf"(?m)^INSTRUMENTATION_STATUS: session_gate=probed:{scenario}:(\d+)$", output)
        if not match or "OK (1 test)" not in output or old_pid == int(match[1]):
            raise RuntimeError(f"{app}/{scenario}: bootstrap did not pass in a new PID")
        result["process_boundaries"].append({
            "app": app, "scenario": scenario, "stopped_pid": old_pid, "probe_pid": int(match[1]),
        })
        print(f"{app}/{scenario}: PASS", flush=True)

    try:
        for app, root in (("customer", args.customer_apks), ("driver", args.driver_apks)):
            main_apk = root / "debug/app-debug.apk"
            test_apk = root / "androidTest/debug/app-debug-androidTest.apk"
            result["apps"][app] = {
                "tree": git("rev-parse", f"HEAD:mobile/{app}-android"),
                "debug_sha256": hashlib.sha256(main_apk.read_bytes()).hexdigest(),
                "test_sha256": hashlib.sha256(test_apk.read_bytes()).hexdigest(),
            }
            if command("install", "-r", str(main_apk)) != "Performing Streamed Install\nSuccess":
                raise RuntimeError(f"{app}: app install failed")
            if command("install", "-r", "-t", str(test_apk)) != "Performing Streamed Install\nSuccess":
                raise RuntimeError(f"{app}: instrumentation install failed")
            test, count = APPS[app][1:]
            output = subprocess.check_output(instrument(app, test), text=True, timeout=90)
            save_output(f"{app}-{test}", output)
            if f"OK ({count} tests)" not in output:
                raise RuntimeError(f"{app}/{test}: instrumentation failed")
            result["apps"][app]["storage_instrumentation_cases"] = count
            print(f"{app}/{test}: {count} PASS", flush=True)
            for scenario in SCENARIOS:
                probe(app, scenario, stop_at_barrier(app, scenario))
        isolation = {app: stop_at_barrier(app, "isolation") for app in APPS}
        for app, old_pid in isolation.items():
            probe(app, "isolation", old_pid)
        result["status"] = "PASS"
    except (RuntimeError, subprocess.SubprocessError) as error:
        result["status"] = "FAIL"
        result["error"] = str(error)
        raise
    finally:
        args.evidence.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
