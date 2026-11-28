"""Test the inactive Android vhost with a trusted synthetic loopback certificate."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import http.client
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import unittest


NGINX = os.getenv("D2_TEST_NGINX") or shutil.which("nginx")
OPENSSL = os.getenv("D2_TEST_OPENSSL") or shutil.which("openssl")
HERE = Path(__file__).resolve().parent
ID = "12345678-1234-1234-1234-123456789abc"


class Upstream(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def handle_request(self):
        body = json.dumps({key: self.headers.get(key) for key in (
            "Authorization", "Cookie", "Forwarded", "X-Forwarded-For", "X-Forwarded-Host",
            "X-Forwarded-Port", "X-Forwarded-Proto", "X-Forwarded-Prefix", "X-XSRF-TOKEN"
        )}).encode()
        self.send_response(200)
        self.send_header("Set-Cookie", "synthetic=must-not-cross")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_GET = do_POST = do_PATCH = do_PUT = do_DELETE = do_HEAD = handle_request


@unittest.skipUnless(NGINX and OPENSSL, "Requires local nginx and openssl")
class AndroidIngressTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        scratch = os.getenv("D2_TEST_TEMP")
        folder = Path(cls.enterClassContext(tempfile.TemporaryDirectory(dir=scratch)))
        (folder / "logs").mkdir()
        (folder / "temp").mkdir()
        server = ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(server.shutdown)
        with socket.socket() as port:
            port.bind(("127.0.0.1", 0))
            cls.port = port.getsockname()[1]
        subprocess.run([OPENSSL, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", "/CN=android-staging.invalid", "-addext", "subjectAltName=DNS:android-staging.invalid,IP:127.0.0.1",
            "-keyout", "server.key", "-out", "server.crt"], cwd=folder, check=True, capture_output=True, timeout=20)
        cls.context = ssl.create_default_context(cafile=folder / "server.crt")
        config = (HERE / "nginx-android.conf.example").read_text(encoding="utf-8")
        config = (config.replace("listen 443 ssl;", f"listen 127.0.0.1:{cls.port} ssl;")
            .replace("127.0.0.1:8081", f"127.0.0.1:{server.server_port}")
            .replace("/etc/taxido-staging/tls/android-fullchain.pem", "server.crt")
            .replace("/etc/taxido-staging/tls/android-key.pem", "server.key")
            .replace("/var/log/nginx/taxido-android-access.log", "access.log")
            .replace("/dev/null", "errors.log"))
        (folder / "nginx.conf").write_text("daemon off; master_process off; error_log errors.log emerg; events {} http {\n"
            + config + "\n}", encoding="utf-8")
        args = [NGINX, "-p", folder.as_posix()+"/", "-c", "nginx.conf"]
        check = subprocess.run(args+["-t"], capture_output=True, text=True, timeout=10)
        if check.returncode:
            raise AssertionError(check.stderr)
        process = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                   creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        def stop():
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=10)
        cls.addClassCleanup(stop)
        for _ in range(100):
            try:
                with socket.create_connection(("127.0.0.1", cls.port), .1):
                    return
            except OSError:
                if process.poll() is not None: break
                time.sleep(.05)
        raise AssertionError("Synthetic nginx listener did not start")

    def request(self, method, path, headers=None, context=None, body=None):
        conn = http.client.HTTPSConnection("127.0.0.1", self.port, context=context or self.context, timeout=5)
        try:
            conn.request(method, path, body=body, headers={"Host": "android-staging.invalid", **(headers or {})})
            result = conn.getresponse()
            return result.status, dict(result.getheaders()), result.read()
        finally:
            conn.close()

    def test_exact_mobile_paths_and_methods(self):
        prefix = "/api/v1"
        for method, path in [
            ("POST", "/auth/login"), ("POST", "/auth/refresh"), ("POST", "/auth/logout"),
            ("GET", "/auth/me"), ("POST", "/auth/verification/change-email"),
            ("PATCH", "/customers/me"), ("POST", "/quotes"), ("GET", f"/quotes/{ID}"),
            ("GET", "/bookings?scope=ACTIVE&limit=20"), ("GET", f"/bookings/{ID}/payment"),
            ("GET", f"/bookings/{ID}/assignment"), ("POST", f"/bookings/{ID}/cancel"),
            ("GET", f"/bookings/{ID}/driver-image"), ("POST", f"/bookings/{ID}/rating"),
            ("GET", "/payments/methods"), ("POST", "/payment-intents"),
            ("GET", f"/payment-intents/{ID}"), ("POST", f"/payment-intents/{ID}/reconcile"),
            ("GET", "/drivers/me/active-vehicle"), ("GET", "/drivers/me/profile"), ("GET", "/drivers/me/profile-image"),
            ("GET", "/drivers/me/offers?page=0&size=10"),
            ("GET", "/drivers/me/bookings/history?page=0&size=10"), ("GET", f"/drivers/me/bookings/history/{ID}"),
            ("GET", "/drivers/me/earnings?page=0&size=20"), ("GET", "/drivers/me/earnings/summary"),
            ("GET", "/drivers/me/earnings/sandbox?page=0&size=20"), ("GET", "/drivers/me/earnings/sandbox/summary"),
            ("GET", "/drivers/me/earnings/sandbox/summary?date=2026-10-25"), ("GET", f"/drivers/me/earnings/sandbox/{ID}"),
            ("PATCH", "/drivers/me/presence"), ("PUT", "/drivers/me/location"),
            ("POST", f"/drivers/me/offers/{ID}/accept"), ("POST", f"/drivers/me/bookings/{ID}/complete"),
            ("POST", f"/drivers/me/bookings/{ID}/abort"), ("GET", f"/drivers/me/bookings/{ID}/abort"),
            ("PUT", f"/customers/me/devices/{ID}"), ("DELETE", f"/customers/me/devices/{ID}"),
            ("PUT", f"/drivers/me/devices/{ID}"), ("DELETE", f"/drivers/me/devices/{ID}"),
        ]:
            with self.subTest(method=method, path=path):
                self.assertEqual(200, self.request(method, prefix+path)[0])

    def test_denies_admin_internal_provider_and_normalized_paths(self):
        for method, path in [
            ("GET", "/actuator/health"), ("GET", "/actuator/env"), ("GET", "/api/v1/admin/drivers"),
            ("POST", "/api/v1/bookings"), ("PUT", "/api/v1/DRIVERS/me/location"),
            ("GET", "/api/v1/quotes"), ("POST", f"/api/v1/bookings/{ID}/payment"),
            ("GET", "/api/v1/web/auth/me"), ("GET", "/api/v1/payments/gopay/notifications?id=123"),
            ("GET", "/platba/navrat"), ("GET", f"/api/v1/drivers/me/devices/{ID}"),
            ("POST", f"/api/v1/customers/me/devices/{ID}"), ("DELETE", "/api/v1/customers/me/devices/invalid"),
            ("PUT", f"/api/v1/customers/me/devices/{ID}?accountId=other"),
            ("GET", "/api/v1/%61uth/me"), ("GET", "/api/v1/auth//me"), ("GET", "/api/v1/auth/x/../me"),
            ("GET", "/api/v1/auth/me/"), ("HEAD", "/api/v1/auth/me"),
            ("POST", f"/api/v1/bookings/{ID}/driver-image"), ("GET", f"/api/v1/bookings/{ID}/rating"),
            ("GET", f"/api/v1/bookings/{ID}/driver-image?imageId={ID}"), ("GET", f"/api/v1/bookings/{ID}/driver-contact"),
            ("POST", "/api/v1/drivers/me/profile-image"), ("GET", f"/api/v1/drivers/me/profile-image?driverId={ID}"),
            ("POST", "/api/v1/drivers/me/profile"), ("GET", f"/api/v1/drivers/me/profile?driverId={ID}"),
            ("POST", "/api/v1/drivers/me/earnings/sandbox"),
            ("GET", "/api/v1/drivers/me/earnings/sandbox/internal"),
            ("GET", "/api/v1/drivers/me/bookings/history?driverId=other"),
            ("PATCH", f"/api/v1/drivers/me/bookings/{ID}/abort"), ("GET", f"/api/v1/drivers/me/bookings/{ID}/abort?reason=other"),
            ("GET", "/api/v1/drivers/me/earnings/sandbox/summary?internal=true"),
        ]:
            with self.subTest(method=method, path=path):
                self.assertEqual(404, self.request(method, path)[0])

    def test_bearer_preserved_but_cookies_and_untrusted_forwarded_removed(self):
        status, headers, body = self.request("GET","/api/v1/auth/me",{
            "Authorization":"Bearer fixture", "Cookie":"fixture=secret", "X-XSRF-TOKEN":"fake",
            "Forwarded":"proto=http", "X-Forwarded-For":"spoofed", "X-Forwarded-Host":"spoofed",
            "X-Forwarded-Proto":"http","X-Forwarded-Port":"1234","X-Forwarded-Prefix":"/admin"})
        self.assertEqual(200,status)
        self.assertNotIn("Set-Cookie",headers)
        self.assertEqual({
            "Authorization":"Bearer fixture","Cookie":None,"Forwarded":None,"X-Forwarded-For":"127.0.0.1",
            "X-Forwarded-Host":"android-staging.invalid","X-Forwarded-Port":"443","X-Forwarded-Proto":"https",
            "X-Forwarded-Prefix":None,"X-XSRF-TOKEN":None,
        },json.loads(body))

    def test_rejects_untrusted_tls_wrong_http_host_origin_and_large_body(self):
        with self.assertRaises(ssl.SSLCertVerificationError):
            self.request("GET","/api/v1/auth/me",context=ssl.create_default_context())
        with socket.create_connection(("127.0.0.1", self.port), 5) as peer:
            with self.assertRaises(ssl.SSLCertVerificationError):
                self.context.wrap_socket(peer, server_hostname="wrong.invalid")
        self.assertEqual(404,self.request("GET","/api/v1/auth/me",{"Host":"wrong.invalid"})[0])
        self.assertEqual(403,self.request("GET","/api/v1/auth/me",{"Origin":"https://other.invalid"})[0])
        self.assertEqual(413,self.request("POST","/api/v1/auth/login",body=b"0"*65537)[0])
