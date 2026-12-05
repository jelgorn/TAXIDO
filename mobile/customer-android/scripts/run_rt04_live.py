"""Run RT-04 on one disposable Spring/PostGIS fixture with built debug APKs or the Web app.
Prepare backend test-compile and dependency:build-classpath -Dmdep.outputFile=target/rt04-cp.txt.
Use 'android emulator-5554' or 'web', with optional '--tracking'. Web requires nginx, openssl, Chrome and web/node_modules.
"""
import contextlib
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time

customer = Path(__file__).resolve().parents[1]
repo = customer.parents[1]
backend = repo / "backend"
web = repo / "web"
def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]

def android(config, serial, tracking):
    if not serial.startswith("emulator-") or not serial[9:].isdigit():
        raise ValueError("An isolated emulator is required")
    adb = ["adb", "-s", serial]
    package = "eu.taxido.customer.debug"
    apks = customer / "app/build/outputs/apk"
    for path in [apks / "debug/app-debug.apk", apks / "androidTest/debug/app-debug-androidTest.apk"]:
        subprocess.run(adb + ["install", "-r", str(path)], check=True)
    target = "tcp:" + config.read_text().splitlines()[0].rsplit(":", 1)[1]
    subprocess.run(adb + ["reverse", "--no-rebind", target, target], check=True)
    try:
        subprocess.run(adb + ["shell", "run-as", package, "mkdir", "-p", "files"], check=True)
        subprocess.run(adb + ["shell", "run-as", package, "sh", "-c", "'cat > files/rt04-fixture'"],
                       input=config.read_bytes(), check=True)
        result = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-r", "-e", "rt04", "true", "-e", "class",
            ("eu.taxido.customer.CustomerRealtimeLiveTest#protectedDriverPutAndRevokeReachTheCustomer"
             if tracking else "eu.taxido.customer.CustomerRealtimeLiveTest#activeSnapshotStreamAndCancelWithPaginatedHistoryAndOpenCheckout,"
             "eu.taxido.customer.CustomerStreamDeviceTest"),
            package + ".test/androidx.test.runner.AndroidJUnitRunner"], capture_output=True, timeout=100, check=True)
        if (b"OK (1 test)" if tracking else b"OK (2 tests)") not in result.stdout:
            # Print assertion location only; fixture diagnostics can contain synthetic credentials.
            lines = result.stdout.decode(errors="replace").splitlines()
            locations = [line.strip() for line in lines if line.lstrip().startswith("at eu.taxido.customer.")][:4]
            kinds = [line.split(":")[0] for line in lines if line.startswith(("java.", "kotlinx.", "eu.taxido.", "org.junit."))]
            raise RuntimeError(f"Instrumentation failed: {kinds[:3]}, {locations}")
        if tracking:
            import re
            metrics = re.search(rb"^INSTRUMENTATION_STATUS: rt04-metrics=(attempts=\d+ opens=\d+ snapshots=\d+ booking=0 peak=1)\r?$",
                                result.stdout, re.MULTILINE)
            if not metrics:
                raise RuntimeError("Missing protected Android HTTP measurements")
            print("RT-04 android HTTP:", metrics[1].decode("ascii"))
    finally:
        subprocess.run(adb + ["shell", "run-as", package, "rm", "-f", "files/rt04-fixture"], check=False)
        subprocess.run(adb + ["reverse", "--remove", target], check=True)

def browser(config, work, fixture, log, tracking):
    app_port, tls_port = port(), port()
    origin = config.read_text().splitlines()[0]
    host = "https://127.0.0.1:" + str(tls_port)
    (work / "logs").mkdir()
    (work / "temp").mkdir()
    subprocess.run([os.environ.get("D2_TEST_OPENSSL", "openssl"), "req", "-x509", "-newkey", "rsa:2048", "-nodes",
        "-days", "1", "-subj", "/CN=127.0.0.1", "-addext", "subjectAltName=IP:127.0.0.1", "-keyout", "server.key",
        "-out", "server.crt"], cwd=work, stdout=log, stderr=log, check=True)
    conf = (repo / "ops/staging/nginx-next.conf.example").read_text()
    conf = (conf.replace("https://staging.invalid", host).replace("staging.invalid", "127.0.0.1")
        .replace("listen 443 ssl", f"listen 127.0.0.1:{tls_port} ssl").replace("listen 80 ", f"listen 127.0.0.1:{port()} ")
        .replace("http://127.0.0.1:8081", origin).replace("127.0.0.1:3001", f"127.0.0.1:{app_port}")
        .replace("/etc/taxido-staging/tls/fullchain.pem","server.crt").replace("/etc/taxido-staging/tls/privkey.pem","server.key")
        .replace("/var/log/nginx/taxido-next-access.log","access.log").replace("/dev/null","errors.log"))
    (work / "nginx.conf").write_text("daemon off; master_process off; events {} http { map_hash_bucket_size 64;\n" + conf + "\n}")
    env = {**os.environ, "NEXT_PUBLIC_BACKEND_ENABLED":"true", "NEXT_PUBLIC_CUSTOMER_SSE_ENABLED":"true",
           "NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED":str(tracking).lower(),
           "TAXIDO_WEB_PREVIEW":"false", "TAXIDO_BACKEND_ORIGIN":origin, "NEXT_TELEMETRY_DISABLED":"1"}
    with contextlib.ExitStack() as stack:
        def start(command, cwd):
            proc = subprocess.Popen(command, cwd=cwd, env=env, stdout=log, stderr=log)
            def stop():
                proc.terminate()
                proc.wait(timeout=20)
            stack.callback(stop)
            return proc
        # Run production Next so closing this process also closes its listener.
        subprocess.run(["node", "node_modules/next/dist/bin/next", "build"], cwd=web, env=env, stdout=log, stderr=log, check=True)
        start(["node", "node_modules/next/dist/bin/next", "start", "-H", "127.0.0.1", "-p", str(app_port)], web)
        start([os.environ.get("D2_TEST_NGINX", "nginx"), "-p", work.as_posix()+"/", "-c", "nginx.conf"], work)
        for listener in [app_port, tls_port]:
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                try:
                    with socket.create_connection(("127.0.0.1",listener), .2): break
                except OSError: time.sleep(.2)
            else: raise RuntimeError("Private loopback listener failed")
        with subprocess.Popen(["node", "scripts/customer-realtime-live.mjs", str(config), host],
                cwd=web, stdout=subprocess.PIPE, stdin=subprocess.PIPE, stderr=log) as probe:
            try:
                # The probe signals only after Chrome receives the stream headers.
                import threading
                ready = threading.Event()
                def read_ready():
                    if probe.stdout.readline().strip() == b"READY": ready.set()
                threading.Thread(target=read_ready, daemon=True).start()
                deadline = time.monotonic() + 45
                while not ready.wait(.1):
                    if probe.poll() is not None or time.monotonic() >= deadline: raise RuntimeError("Browser subscription failed")
                if not tracking:
                    fixture.stdin.write(b"cancel\n")
                    fixture.stdin.flush()
                result = probe.wait(timeout=65 if tracking else 45)
                lines = probe.stdout.read().decode().splitlines()
                if result:
                    import re
                    stages = [line for line in lines if re.fullmatch(r"STAGE [a-z-]+|FAIL \d+( \d+)*", line)]
                    raise RuntimeError(f"Browser assertions failed: {stages}")
                if tracking:
                    import json
                    metrics = next(line[8:] for line in lines if line.startswith("METRICS "))
                    print("RT-04 web HTTP:", json.loads(metrics))
            finally:
                if probe.poll() is None: probe.kill()

def main():
    args = sys.argv[1:]
    tracking = "--tracking" in args
    if tracking:
        args.remove("--tracking")
    mode, *args = args
    if (mode == "android" and len(args) != 1) or (mode == "web" and args) or mode not in {"android","web"}:
        raise ValueError("Use android SERIAL or web")
    cp = os.pathsep.join([str(backend / "target/test-classes"), str(backend / "target/classes"),
        (backend / "target/rt04-cp.txt").read_text(encoding="utf-8").strip()])
    with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as log:
        work = Path(directory)
        config = work / "fixture"
        subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", directory,
            str(customer / "scripts/CustomerRealtimeFixture.java")], check=True)
        with subprocess.Popen(["java", "-Xmx512m", "-cp", directory + os.pathsep + cp,
            "eu.taxido.backend.CustomerRealtimeFixture", str(config)] + (["tracking"] if tracking else []), cwd=backend, stdin=subprocess.PIPE,
            stdout=log, stderr=log) as fixture:
            try:
                deadline = time.monotonic() + 180
                while not config.exists() or len(config.read_text().splitlines()) != (6 if tracking else 5):
                    if fixture.poll() is not None or time.monotonic() >= deadline:
                        raise RuntimeError("Isolated fixture failed to initialize")
                    time.sleep(.25)
                if mode == "web": browser(config, work, fixture, log, tracking)
                else: android(config, args[0], tracking)
            finally:
                fixture.communicate(input=b"\n", timeout=60)
    print("PASS RT-04", mode, "protected tracking" if tracking else "account-only", "loopback Spring/PostGIS")

if __name__ == "__main__":
    main()
