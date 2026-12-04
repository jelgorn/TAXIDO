"""Run the loopback Spring/PostGIS contract test on an explicitly selected emulator.

Requires the Driver debug and instrumentation APKs, backend test-compile, and
dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/rt03-cp.txt.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

driver = Path(__file__).resolve().parents[1]
backend = driver.parents[1] / "backend"
serial = sys.argv[1]
if not serial.startswith("emulator-"):
    raise SystemExit("Select an isolated Android emulator.")
adb = ["adb", "-s", serial]
package = "eu.taxido.mobile.debug"
apk = driver / "app/build/outputs/apk"
for path in [apk / "debug/app-debug.apk", apk / "androidTest/debug/app-debug-androidTest.apk"]:
    subprocess.run(adb + ["install", "-r", str(path)], check=True)
classpath = os.pathsep.join([str(backend / "target/test-classes"), str(backend / "target/classes"),
                             (backend / "target/rt03-cp.txt").read_text(encoding="utf-8").strip()])
with tempfile.TemporaryDirectory() as work:
    config = Path(work) / "fixture"
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", classpath, "-d", work,
                    str(driver / "scripts/DriverRealtimeFixture.java")], check=True)
    with tempfile.TemporaryFile() as log, subprocess.Popen(
        ["java", "-Xmx512m", "-cp", work + os.pathsep + classpath, "eu.taxido.backend.DriverRealtimeFixture", str(config)],
        cwd=backend, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT,
    ) as fixture:
        try:
            deadline = time.monotonic() + 180
            while not config.exists() or not config.stat().st_size:
                if fixture.poll() is not None or time.monotonic() >= deadline:
                    raise RuntimeError("Isolated backend fixture could not start.")
                time.sleep(0.25)
            address, email, password = config.read_text().splitlines()
            port = "tcp:" + address.rsplit(":", 1)[1]
            subprocess.run(adb + ["reverse", "--no-rebind", port, port], check=True)
            forwarded = port
            payload = "\n".join([address, email, password])
            subprocess.run(adb + ["shell", "run-as", package, "mkdir", "-p", "files"], check=True)
            subprocess.run(adb + ["shell", "run-as", package, "sh", "-c", "'cat > files/rt03-fixture'"],
                           input=payload.encode(), check=True)
            result = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-e", "rt03", "true",
                                    "-e", "class", "eu.taxido.mobile.DriverRealtimeDeviceTest",
                                    package + ".test/androidx.test.runner.AndroidJUnitRunner"],
                                    capture_output=True, text=True, timeout=100, check=True)
            if "OK (1 test)" not in result.stdout:
                print(result.stdout)
                raise RuntimeError("Driver realtime instrumentation failed.")
            print("PASS DriverRealtimeDeviceTest (101 settled rides, snapshot, stream and presence proof)")
        finally:
            subprocess.run(adb + ["shell", "run-as", package, "rm", "-f", "files/rt03-fixture"], check=False)
            if "forwarded" in locals():
                subprocess.run(adb + ["reverse", "--remove", forwarded], check=False)
            fixture.communicate(input=b"\n", timeout=45)
