"""Exercise the inactive Android and web vhosts over trusted loopback TLS."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import http.client
import json
import os
from pathlib import Path
from queue import SimpleQueue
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
FRAME = b"id: fixture-9\nevent: booking.changed\ndata: {}\n\n"


class Upstream(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def handle_request(self):
        if self.path.split("?", 1)[0].endswith("/stream"):
            return self.stream()
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        body = json.dumps({key: self.headers.get(key) for key in (
            "Authorization", "Cookie", "Forwarded", "X-Forwarded-For", "X-Forwarded-Host",
            "X-Forwarded-Port", "X-Forwarded-Proto", "X-Forwarded-Prefix", "X-XSRF-TOKEN",
            "X-Realtime-Cursor"
        )}).encode()
        self.send_response(self.server.fixture_status)
        self.send_header("Set-Cookie", "synthetic=must-not-cross")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def stream(self):
        self.server.stream_requests.put((self.path, self.request_version, self.headers))
        cursor = self.headers.get("Last-Event-ID")
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=UTF-8")
        self.send_header("Cache-Control", "private, no-store, no-transform")
        if cursor == "fixture-9":
            self.send_header("X-Accel-Buffering", "no")
        self.send_header("Connection", "close")
        self.send_header("Set-Cookie", "synthetic=must-not-cross")
        self.end_headers()
        self.wfile.write(FRAME)
        self.wfile.flush()
        if cursor == "fixture-abort":
            self.connection.settimeout(5)
            try:
                self.server.aborted_stream.put(self.connection.recv(1))
            except OSError as error:
                self.server.aborted_stream.put(error)
            return
        if self.server.release_heartbeat.wait(10):
            self.wfile.write(b": heartbeat\n\n")

    do_GET = do_POST = do_PATCH = do_PUT = do_DELETE = do_HEAD = handle_request


@unittest.skipUnless(NGINX and OPENSSL, "Requires local nginx and openssl")
class IngressTestCase(unittest.TestCase):
    @classmethod
    def upstream(cls, status):
        server = ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        server.fixture_status = status
        server.stream_requests = SimpleQueue()
        server.aborted_stream = SimpleQueue()
        server.release_heartbeat = threading.Event()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(server.shutdown)
        return server

    @staticmethod
    def free_port():
        with socket.socket() as port:
            port.bind(("127.0.0.1", 0))
            return port.getsockname()[1]

    @classmethod
    def setUpClass(cls):
        scratch = os.getenv("D2_TEST_TEMP")
        folder = Path(cls.enterClassContext(tempfile.TemporaryDirectory(dir=scratch)))
        (folder / "logs").mkdir()
        (folder / "temp").mkdir()
        cls.backend = cls.upstream(200)
        cls.port = cls.free_port()
        subprocess.run([OPENSSL, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", f"/CN={cls.host}", "-addext", f"subjectAltName=DNS:{cls.host},IP:127.0.0.1",
            "-keyout", "server.key", "-out", "server.crt"], cwd=folder, check=True, capture_output=True, timeout=20)
        cls.context = ssl.create_default_context(cafile=folder / "server.crt")
        config = (HERE / f"nginx-{cls.vhost}.conf.example").read_text(encoding="utf-8")
        config = (config.replace("listen 443 ssl", f"listen 127.0.0.1:{cls.port} ssl")
            .replace("127.0.0.1:8081", f"127.0.0.1:{cls.backend.server_port}")
            .replace(f"/etc/taxido-staging/tls/{cls.cert_file}", "server.crt")
            .replace(f"/etc/taxido-staging/tls/{cls.key_file}", "server.key")
            .replace(f"/var/log/nginx/taxido-{cls.vhost}-access.log", "access.log")
            .replace("/dev/null", "errors.log"))
        if cls.vhost == "next":
            cls.http_port = cls.free_port()
            next_upstream = cls.upstream(202)
            config = (config.replace("listen 80 default_server", f"listen 127.0.0.1:{cls.http_port} default_server")
                .replace("127.0.0.1:3001", f"127.0.0.1:{next_upstream.server_port}"))
        (folder / "nginx.conf").write_text(
            "daemon off; master_process off; pid nginx.pid; error_log errors.log emerg; events {} http {\n"
            "map_hash_bucket_size 64; access_log off;\n"
            "client_body_temp_path temp/client; proxy_temp_path temp/proxy; fastcgi_temp_path temp/fastcgi;\n"
            "uwsgi_temp_path temp/uwsgi; scgi_temp_path temp/scgi; gzip on; gzip_types text/event-stream;\n"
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

    def connect(self, context=None):
        return http.client.HTTPSConnection("127.0.0.1", self.port, context=context or self.context, timeout=5)

    def request(self, method, path, headers=None, context=None, body=None):
        conn = self.connect(context)
        try:
            conn.request(method, path, body=body, headers={"Host": self.host, **(headers or {})})
            result = conn.getresponse()
            return result.status, dict(result.getheaders()), result.read()
        finally:
            conn.close()

    def assert_stream(self, path, authorization, cookie):
        for cursor in ("fixture-8", "fixture-9"):
            with self.subTest(cursor=cursor):
                conn = self.connect()
                self.backend.release_heartbeat.clear()
                try:
                    conn.request("GET", path, headers={
                        "Host": self.host, "Accept": "text/event-stream", "Accept-Encoding": "gzip",
                        "Last-Event-ID": cursor, "Authorization": "Bearer fixture", "Cookie": "fixture=session",
                    })
                    result = conn.getresponse()
                    self.assertEqual(200, result.status)
                    self.assertEqual("text/event-stream; charset=UTF-8", result.getheader("Content-Type"))
                    self.assertEqual("private, no-store, no-transform", result.getheader("Cache-Control"))
                    self.assertEqual("no" if cursor == "fixture-9" else None, result.getheader("X-Accel-Buffering"))
                    self.assertIsNone(result.getheader("Content-Encoding"))
                    if cookie is None:
                        self.assertIsNone(result.getheader("Set-Cookie"))
                    self.assertEqual(FRAME, result.read(len(FRAME)))
                    target, version, headers = self.backend.stream_requests.get(timeout=1)
                    self.assertEqual(path, target)
                    self.assertEqual("HTTP/1.1", version)
                    self.assertEqual(cursor, headers.get("Last-Event-ID"))
                    self.assertEqual("text/event-stream", headers.get("Accept"))
                    self.assertEqual(authorization, headers.get("Authorization"))
                    self.assertEqual(cookie, headers.get("Cookie"))
                    self.backend.release_heartbeat.set()
                    self.assertEqual(b": heartbeat\n\n", result.read())
                finally:
                    self.backend.release_heartbeat.set()
                    conn.close()

    def assert_downstream_close_reaches_upstream(self, path):
        conn = self.connect()
        try:
            conn.request("GET", path, headers={"Host": self.host, "Last-Event-ID": "fixture-abort"})
            with conn.getresponse() as result:
                self.assertEqual(200, result.status)
                self.assertEqual(FRAME, result.read(len(FRAME)))
                self.backend.stream_requests.get(timeout=1)
        finally:
            conn.close()
        self.assertEqual(b"", self.backend.aborted_stream.get(timeout=5))


class AndroidIngressTest(IngressTestCase):
    vhost = "android"
    host = "android-staging.invalid"
    cert_file = "android-fullchain.pem"
    key_file = "android-key.pem"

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
            ("PUT", f"/drivers/me/bookings/{ID}/location"), ("GET", f"/bookings/{ID}/driver-location"),
            ("POST", f"/drivers/me/offers/{ID}/accept"), ("POST", f"/drivers/me/bookings/{ID}/complete"),
            ("POST", f"/drivers/me/bookings/{ID}/abort"), ("GET", f"/drivers/me/bookings/{ID}/abort"),
            ("GET", f"/drivers/me/bookings/{ID}/arrival-start-status"),
            ("POST", "/driver-registration/account"), ("GET", "/driver-registration"),
            ("PUT", "/driver-registration/personal"), ("PUT", "/driver-registration/vehicle"),
            *[(method, f"/driver-registration/files/{kind}") for method in ("GET", "PUT")
                for kind in ("PROFILE", "LICENCE_FRONT", "LICENCE_BACK", "VEHICLE")],
            ("POST", "/driver-registration/complete"), ("POST", "/auth/verify-email"),
            ("POST", "/auth/verification/resend"), ("POST", "/auth/password-reset/request"),
            ("PUT", f"/customers/me/devices/{ID}"), ("DELETE", f"/customers/me/devices/{ID}"),
            ("PUT", f"/drivers/me/devices/{ID}"), ("DELETE", f"/drivers/me/devices/{ID}"),
            ("POST", f"/realtime/driver/offers/{ID}/receipts/{ID}"),
            *[("GET", f"/realtime/{role}/{suffix}") for role in ("customer", "driver")
                for suffix in ("snapshot", "active-v2/snapshot", f"events/{ID}", f"active-v2/events/{ID}")],
        ]:
            with self.subTest(method=method, path=path):
                self.assertEqual(200, self.request(method, prefix+path)[0])

    def test_driver_readiness_forwards_bearer(self):
        status, _, body = self.request("GET", "/api/v1/drivers/me/readiness", {
            "Authorization": "Bearer fixture", "Cookie": "fixture=session",
        })
        self.assertEqual(200, status)
        received = json.loads(body)
        self.assertEqual("Bearer fixture", received["Authorization"])
        self.assertIsNone(received["Cookie"])

    def test_driver_arrival_start_status_forwards_bearer(self):
        status, _, body = self.request("GET", f"/api/v1/drivers/me/bookings/{ID}/arrival-start-status", {
            "Authorization": "Bearer fixture", "Cookie": "fixture=session",
        })
        self.assertEqual(200, status)
        received = json.loads(body)
        self.assertEqual("Bearer fixture", received["Authorization"])
        self.assertIsNone(received["Cookie"])

    def test_denies_admin_internal_provider_and_normalized_paths(self):
        for method, path in [
            ("GET", "/actuator/health"), ("GET", "/actuator/env"), ("GET", "/api/v1/admin/drivers"),
            ("POST", f"/api/v1/admin/payments/gopay/operations/{ID}/review"),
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
            ("POST", "/api/v1/drivers/me/readiness"), ("HEAD", "/api/v1/drivers/me/readiness"),
            ("GET", "/api/v1/drivers/me/readiness/"), ("GET", "/api/v1/drivers/me/%72eadiness"),
            ("GET", "/api/v1/drivers/me/readiness?driverId=other"),
            ("POST", "/api/v1/drivers/me/profile-image"), ("GET", f"/api/v1/drivers/me/profile-image?driverId={ID}"),
            ("POST", "/api/v1/drivers/me/profile"), ("GET", f"/api/v1/drivers/me/profile?driverId={ID}"),
            ("POST", "/api/v1/drivers/me/earnings/sandbox"),
            ("GET", "/api/v1/drivers/me/earnings/sandbox/internal"),
            ("GET", "/api/v1/drivers/me/bookings/history?driverId=other"),
            ("PATCH", f"/api/v1/drivers/me/bookings/{ID}/abort"), ("GET", f"/api/v1/drivers/me/bookings/{ID}/abort?reason=other"),
            ("POST", f"/api/v1/drivers/me/bookings/{ID}/arrival-start-status"),
            ("HEAD", f"/api/v1/drivers/me/bookings/{ID}/arrival-start-status"),
            ("GET", f"/api/v1/drivers/me/bookings/{ID}/arrival-start-status/"),
            ("GET", f"/api/v1/drivers/me/bookings/{ID}/%61rrival-start-status"),
            ("GET", f"/api/v1/drivers/me/bookings/{ID}/arrival-start-status?driverId=other"),
            ("GET", "/api/v1/drivers/me/bookings/invalid/arrival-start-status"),
            ("GET", "/api/v1/drivers/me/earnings/sandbox/summary?internal=true"),
            ("PUT", f"/api/v1/bookings/{ID}/driver-location"),
            ("GET", f"/api/v1/drivers/me/bookings/{ID}/location"),
            ("PUT", "/api/v1/drivers/me/bookings/not-uuid/location"),
            ("PUT", f"/api/v1/drivers/me/bookings/{ID}/location?driverId=other"),
            ("GET", f"/api/v1/bookings/{ID}/driver-location/"),
            ("GET", f"/api/v1/bookings/{ID}/driver-location?trackingBooking={ID}"),
            ("GET", "/api/v1/driver-registration/account"), ("POST", "/api/v1/driver-registration"),
            ("GET", "/api/v1/driver-registration/"), ("GET", "/api/v1/driver-registration?accountId=other"),
            ("GET", "/api/v1/driver-registration/files/"), ("GET", f"/api/v1/driver-registration/files/{ID}"),
            ("DELETE", "/api/v1/driver-registration/files/PROFILE"), ("POST", "/api/v1/driver-registration/files/PROFILE"),
            ("PUT", "/api/v1/driver-registration/files/profile"), ("PUT", "/api/v1/driver-registration/files/PROFILE/"),
            ("GET", "/api/v1/driver-registration/files/PROFILE?accountId=other"),
            ("GET", "/api/v1/driver-registration/files/../files/PROFILE"),
            ("GET", "/api/v1/driver-registration/files/..%2F..%2Fpasswd"),
            ("GET", "/var/lib/taxido-staging/driver-files/" + ID), ("GET", "/driver-files/" + ID),
            ("GET", "/api/v1/realtime/customer/stream?access_token=fixture"),
            ("GET", f"/api/v1/realtime/customer/stream?trackingBooking={ID}&trackingBooking={ID}"),
            ("GET", f"/api/v1/realtime/driver/stream?trackingBooking={ID}"),
            ("HEAD", "/api/v1/realtime/customer/stream"),
            ("POST", "/api/v1/realtime/driver/stream"),
            ("GET", "/api/v1/realtime/driver/active-v2/stream"),
            ("GET", "/api/v1/realtime/admin/snapshot"),
            ("GET", "/api/v1/realtime/customer/%73tream"),
            ("GET", "/api/v1/realtime/customer//stream"),
            ("GET", "/api/v1/realtime/customer/stream/"),
            ("GET", "/api/v1/realtime/CUSTOMER/stream"),
            ("GET", "/api/v1/realtime/driver/events/not-uuid"),
            ("POST", f"/api/v1/realtime/customer/offers/{ID}/receipts/{ID}"),
            ("GET", f"/api/v1/realtime/driver/offers/{ID}/receipts/{ID}"),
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
            "X-Forwarded-Prefix":None,"X-XSRF-TOKEN":None,"X-Realtime-Cursor":None,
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

    def test_only_driver_photo_uploads_may_reach_eight_mebibytes(self):
        photo = "/api/v1/driver-registration/files/LICENCE_FRONT"
        headers = {"Authorization": "Bearer fixture", "Content-Type": "image/jpeg", "Cookie": "fixture=session"}
        limit = 8 * 1024 * 1024
        status, answer, body = self.request("PUT", photo, headers, body=b"0" * limit)
        self.assertEqual(200, status)
        self.assertEqual("no-store", answer["Cache-Control"])
        self.assertNotIn("Set-Cookie", answer)
        received = json.loads(body)
        self.assertEqual("Bearer fixture", received["Authorization"])
        self.assertIsNone(received["Cookie"])
        self.assertEqual("127.0.0.1", received["X-Forwarded-For"])
        self.assertEqual(413, self.declared_length(photo, limit + 1))
        for path in ("personal", "vehicle"):
            self.assertEqual(413, self.declared_length("/api/v1/driver-registration/" + path, 65537))

    def declared_length(self, path, length):
        """Sends only the headers, so the refusal must come from the declared length."""
        conn = self.connect()
        try:
            conn.putrequest("PUT", path, skip_host=True)
            for name, value in (("Host", self.host), ("Authorization", "Bearer fixture"), ("Content-Length", str(length))):
                conn.putheader(name, value)
            conn.endheaders()
            return conn.getresponse().status
        finally:
            conn.close()

    def test_driver_and_customer_stream_forward_bearer_and_applied_cursor(self):
        self.assert_stream("/api/v1/realtime/driver/stream", "Bearer fixture", None)
        self.assert_stream(f"/api/v1/realtime/customer/stream?trackingBooking={ID}", "Bearer fixture", None)

    def test_mobile_stream_propagates_downstream_close(self):
        self.assert_downstream_close_reaches_upstream("/api/v1/realtime/driver/stream")

    def test_receipt_forwards_cursor_but_not_cookie_or_csrf(self):
        status, _, body = self.request("POST", f"/api/v1/realtime/driver/offers/{ID}/receipts/{ID}", {
            "Authorization": "Bearer fixture", "Cookie": "fixture=session", "X-XSRF-TOKEN": "fixture",
            "X-Realtime-Cursor": "fixture-8",
        })
        self.assertEqual(200, status)
        received = json.loads(body)
        self.assertEqual("Bearer fixture", received["Authorization"])
        self.assertEqual("fixture-8", received["X-Realtime-Cursor"])
        self.assertIsNone(received["Cookie"])
        self.assertIsNone(received["X-XSRF-TOKEN"])


class WebIngressTest(IngressTestCase):
    vhost = "next"
    host = "staging.invalid"
    cert_file = "fullchain.pem"
    key_file = "privkey.pem"

    def test_customer_stream_on_the_web_origin_forwards_cookie_and_applied_cursor(self):
        self.assert_stream("/api/v1/realtime/customer/stream", None, "fixture=session")
        self.assert_stream(f"/api/v1/realtime/customer/stream?trackingBooking={ID}", None, "fixture=session")

    def test_web_stream_propagates_downstream_close(self):
        self.assert_downstream_close_reaches_upstream("/api/v1/realtime/customer/stream")

    def test_only_customer_realtime_reads_use_the_same_origin_backend_route(self):
        for suffix in ("snapshot", "active-v2/snapshot", f"events/{ID}", f"active-v2/events/{ID}"):
            with self.subTest(suffix=suffix):
                status, _, body = self.request("GET", f"/api/v1/realtime/customer/{suffix}", {
                    "Origin": f"https://{self.host}", "Authorization": "Bearer fixture",
                    "Cookie": "fixture=session", "X-Realtime-Cursor": "fixture-8",
                    "Forwarded": "proto=http", "X-Forwarded-Proto": "http",
                })
                self.assertEqual(200, status)
                received = json.loads(body)
                self.assertEqual("fixture=session", received["Cookie"])
                self.assertEqual("fixture-8", received["X-Realtime-Cursor"])
                self.assertEqual("https", received["X-Forwarded-Proto"])
                self.assertIsNone(received["Forwarded"])
                self.assertIsNone(received["Authorization"])
        for path in ("/", "/api/v1/web/auth/me", f"/api/v1/bookings/{ID}/driver-location"):
            with self.subTest(path=path):
                self.assertEqual(202, self.request("GET", path)[0])

    def test_web_realtime_rejects_wrong_role_method_origin_and_raw_uri(self):
        for method, path in [
            ("GET", "/api/v1/realtime/driver/stream"),
            ("POST", f"/api/v1/realtime/driver/offers/{ID}/receipts/{ID}"),
            ("HEAD", "/api/v1/realtime/customer/snapshot"),
            ("POST", "/api/v1/realtime/customer/stream"),
            ("GET", "/api/v1/realtime/customer/stream/"),
            ("GET", "/api/v1/realtime/customer/stream?token=fixture"),
            ("GET", "/api/v1/realtime/customer/snapshot?token=fixture"),
            ("GET", "/api/v1/realtime/customer/stream?trackingBooking=invalid"),
            ("GET", "/api/v1/realtime/customer/active-v2/events/invalid"),
            ("GET", "/api/v1/realtime/customer/../customer/stream"),
            ("GET", "/api/v1/realtime/customer//stream"),
            ("GET", "/api/v1/%72ealtime/customer/stream"),
            ("GET", "/api/v1/REALTIME/customer/stream"),
        ]:
            with self.subTest(method=method, path=path):
                self.assertEqual(404, self.request(method, path)[0])
        self.assertEqual(403, self.request("GET", "/api/v1/realtime/customer/stream",
            {"Origin": "https://other.invalid"})[0])

    def test_realtime_is_https_only_while_pages_still_redirect(self):
        conn = http.client.HTTPConnection("127.0.0.1", self.http_port, timeout=5)
        try:
            conn.request("GET", "/api/v1/realtime/customer/stream?token=fixture")
            with conn.getresponse() as result:
                self.assertEqual(404, result.status)
                self.assertIsNone(result.getheader("Location"))
                result.read()
            conn.request("GET", "/")
            with conn.getresponse() as result:
                self.assertEqual(308, result.status)
                self.assertEqual(f"https://{self.host}/", result.getheader("Location"))
        finally:
            conn.close()
