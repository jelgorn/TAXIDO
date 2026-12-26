"""Native loopback proxy checks; controlled upstream, no PSP or authentication claim."""
import http.client
import http.server
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import unittest


class Upstream(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        body = json.dumps(dict(self.headers)).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_GET

    def log_message(self, *args):
        pass


class ScenarioAIngressTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.folder = Path(cls.enterClassContext(tempfile.TemporaryDirectory(dir=os.getenv("D2_TEST_TEMP"), prefix="taxido-gopay04a-ingress-")))
        cls.nginx = os.getenv("D2_TEST_NGINX") or shutil.which("nginx") or "C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe"
        cls.marker = cls.folder / "checkout.closed"
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.addClassCleanup(cls.close_server)
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            cls.port = probe.getsockname()[1]
        (cls.folder / "logs").mkdir()
        (cls.folder / "temp").mkdir()
        cls.configure(False)
        cls.start_proxy()
        cls.addClassCleanup(cls.stop_proxy)

    @classmethod
    def start_proxy(cls):
        cls.process = subprocess.Popen([cls.nginx, "-p", cls.folder.as_posix()+"/", "-c", "nginx.conf"], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        for _ in range(100):
            try:
                with socket.create_connection(("127.0.0.1", cls.port), timeout=.1):
                    break
            except OSError:
                time.sleep(.02)
        else:
            raise RuntimeError("Controlled ingress failed startup")

    @classmethod
    def configure(cls, allow):
        restart = hasattr(cls, "process")
        if restart:
            cls.stop_proxy()
        source = Path(__file__).resolve().with_name("Run-GoPaySandboxTunnel.ps1").as_posix()
        command = f". '{source}'; New-GoPayTunnelConfig 'controlled-test.trycloudflare.com' -ScenarioA -AllowNewCheckout:${str(allow).lower()} -CheckoutMarkerPath 'C:/Temp/controlled/checkout.closed'"
        config = subprocess.check_output(["pwsh", "-NoProfile", "-Command", command], encoding="utf-8")
        config = config.replace("C:/Temp/controlled/checkout.closed", f'"{cls.marker.as_posix()}"')
        if os.name != "nt":
            config = "daemon off;\n" + config.replace("http {", "http {\n" + "\n".join(
                f"{kind}_temp_path temp/{kind};" for kind in ("client_body", "proxy", "fastcgi", "uwsgi", "scgi")))
        config = config.replace("127.0.0.1:8180", f"127.0.0.1:{cls.port}")
        config = config.replace("127.0.0.1:8081", f"127.0.0.1:{cls.server.server_port}").replace("127.0.0.1:3001", f"127.0.0.1:{cls.server.server_port}")
        (cls.folder / "nginx.conf").write_text(config, encoding="utf-8")
        subprocess.run([cls.nginx, "-p", cls.folder.as_posix()+"/", "-c", "nginx.conf", "-t"], check=True, capture_output=True)
        if restart:
            cls.start_proxy()

    @classmethod
    def stop_proxy(cls):
        (cls.folder / "stop.conf").write_text("pid nginx.pid; error_log logs/errors.log emerg; events {}", encoding="ascii")
        subprocess.run([cls.nginx, "-p", cls.folder.as_posix()+"/", "-c", "stop.conf", "-s", "quit"], check=True, capture_output=True)
        cls.process.wait(timeout=10)

    @classmethod
    def close_server(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def request(self, path, method="GET", **headers):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
        try:
            connection.request(method, path, headers={"Host": "gopay-tunnel.internal", **headers})
            response = connection.getresponse()
            return response.status, response.read()
        finally:
            connection.close()

    def test_closed_default_and_private_surfaces(self):
        self.configure(False)
        self.assertEqual(503, self.request("/api/v1/payment-intents", "POST")[0])
        for path in ("/api/v1/admin/payments/gopay/backlog", "/api/v1/drivers/me", "/api/v1/control", "/actuator/health", "/swagger-ui", "/v3/api-docs", "/driver-demo-map", "/map-config.json", "/api/v1/auth/registration", "/route/v1/driving/1,2;3,4", "/table/v1/driving/1,2;3,4", "/postgresql", "/api/v1/messages"):
            with self.subTest(path=path):
                self.assertEqual(404, self.request(path)[0])
        self.assertEqual(404, self.request(
            "/api/v1/admin/payments/gopay/operations/00000000-0000-0000-0000-000000000001/review", "POST")[0])
        self.assertEqual(403, self.request("/", Origin="https://untrusted.example")[0])

    def test_forwarding_and_callback_methods(self):
        self.configure(False)
        status, body = self.request("/api/v1/web/auth/csrf", **{"X-Forwarded-Host": "untrusted.example", "X-Forwarded-Proto": "http", "Forwarded": "host=untrusted.example", "X-Forwarded-Prefix": "/admin"})
        self.assertEqual(200, status)
        headers = {k.lower(): v for k, v in json.loads(body).items()}
        self.assertEqual("controlled-test.trycloudflare.com", headers["host"])
        self.assertEqual("controlled-test.trycloudflare.com", headers["x-forwarded-host"])
        self.assertEqual("https", headers["x-forwarded-proto"])
        self.assertEqual("443", headers["x-forwarded-port"])
        self.assertNotIn("forwarded", headers)
        self.assertNotIn("x-forwarded-prefix", headers)
        for method in ("POST", "HEAD"):
            self.assertEqual(405, self.request("/api/v1/payments/gopay/notifications?id=1", method)[0])

    def test_close_new_checkout_keeps_recovery_and_cancel(self):
        self.marker.write_text("CLOSED", encoding="ascii")
        self.configure(True)
        self.assertEqual(503, self.request("/api/v1/payment-intents", "POST")[0])
        self.marker.unlink()
        self.assertEqual(200, self.request("/api/v1/payment-intents", "POST")[0])
        self.marker.write_text("CLOSED", encoding="ascii")
        try:
            self.assertEqual(503, self.request("/api/v1/payment-intents", "POST")[0])
            for path, method in (("/api/v1/payment-intents/11111111-1111-4111-8111-111111111111", "GET"), ("/api/v1/bookings/11111111-1111-4111-8111-111111111111/cancel", "POST"), ("/api/v1/payments/gopay/notifications?id=1", "GET"), ("/platba/navrat", "GET")):
                self.assertEqual(200, self.request(path, method)[0])
        finally:
            self.marker.unlink()
            self.configure(False)


if __name__ == "__main__":
    unittest.main()
