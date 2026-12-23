# Measurement aid for CustomerBenchmark against the local synthetic backend: listens on 127.0.0.1:8090 and
# forwards to 127.0.0.1:8081. Point only the measured device at it (adb -s <serial> reverse tcp:8081 tcp:8090).
# Logs method/path/status, never headers or bodies. Ride-history list bodies are replaced with 20 synthetic
# rides so that scrolling can be measured without writing to the dev database.
# Usage: python measurement_history_proxy.py <request-log-file>
import http.client, http.server, json, sys, time, uuid
LOG = sys.argv[1]
def history():
    items = []
    for i in range(20):
        items.append({"bookingId": str(uuid.UUID(int=1000 + i)), "quoteId": str(uuid.UUID(int=2000 + i)), "status": "COMPLETED" if i % 5 else "CANCELLED",
            "createdAt": "2026-%02d-%02dT10:%02d:00Z" % (12 - i // 7, 20 - i % 7, i), "vehicleCategory": "ECONOMY", "grossTotal": 12.5,
            "currency": "EUR", "paymentMethod": "CASH", "stops": [
                {"position": 0, "kind": "PICKUP", "name": None, "formattedAddress": "Testovacia %d, Bratislava" % (i + 1)},
                {"position": 1, "kind": "DROPOFF", "name": "Skušobné miesto %d" % (i + 1), "formattedAddress": None}]})
    return json.dumps({"items": items, "nextCursor": None}).encode()
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def handle_one(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        up = http.client.HTTPConnection("127.0.0.1", 8081, timeout=30)
        up.request(self.command, self.path, body or None, {k: v for k, v in self.headers.items() if k.lower() not in ("connection", "accept-encoding")})
        r = up.getresponse(); data = r.read()
        fake = self.command == "GET" and self.path.startswith("/api/v1/bookings?") and "HISTORY" in self.path and r.status == 200
        if fake: data = history()
        self.send_response_only(r.status)
        for k, v in r.getheaders():
            if k.lower() not in ("content-length", "transfer-encoding", "connection"): self.send_header(k, v)
        self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
        up.close()
        with open(LOG, "a", encoding="utf-8") as f:
            f.write("%.3f %s %s %d%s\n" % (time.time(), self.command, self.path.split("cursor=")[0], r.status, " synthetic" if fake else ""))
    do_GET = do_POST = do_PUT = do_DELETE = do_PATCH = handle_one
http.server.ThreadingHTTPServer(("127.0.0.1", 8090), H).serve_forever()
