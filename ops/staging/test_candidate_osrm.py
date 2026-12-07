import contextlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import socket
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

import candidate_osrm as osrm
from test_preflight import private_fixture


CELL = {"minLongitude": 17.108, "maxLongitude": 17.12, "minLatitude": 48.145, "maxLatitude": 48.153,
        "regionCode": "BRATISLAVA", "municipalityCode": "528595"}
CELLS = [list(CELL.values())]


def overlay(directory, origin, **overrides):
    coverage = directory / "coverage.json"
    coverage.write_text(json.dumps({"approvalReference": "A3_TEST_ONLY", "cells": [CELL]}), encoding="utf-8")
    private_fixture(coverage)
    env = directory / "osrm.env"
    values = osrm.FLAGS | {osrm.BASE_URL: origin, osrm.COVERAGE: str(coverage)} | overrides
    env.write_text("".join(f"{key}={value}\n" for key, value in values.items()), encoding="utf-8")
    private_fixture(env)
    return env


def valid_response():
    return {"code": "Ok", "waypoints": [{"distance": 0, "location": list(p)} for p in osrm.POINTS],
            "routes": [{"distance": 512.3, "duration": 64.2, "legs": [{"distance": 512.3, "duration": 64.2}]}]}


@contextlib.contextmanager
def endpoint(status, body, headers=None, stall=None):
    paths = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            paths.append(self.path)
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            for name, value in (headers or {}).items():
                self.send_header(name, value)
            self.end_headers()
            if stall:
                # Withhold EOF until the test observes the deadline.
                stall.wait(timeout=6)
            else:
                self.wfile.write(body)

        def log_message(self, *_):
            pass

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
        with contextlib.ExitStack() as cleanup:
            worker = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02})
            worker.start()
            cleanup.callback(worker.join, 2)
            cleanup.callback(server.shutdown)
            if stall:
                cleanup.callback(stall.set)
            yield server.server_port, paths


class OsrmProbeTest(unittest.TestCase):
    def test_explicit_closed_loopback_configuration(self):
        with tempfile.TemporaryDirectory() as work:
            directory = Path(work)
            origin = "http://127.0.0.1:15000"
            self.assertEqual(osrm.configuration(overlay(directory, origin)), (15000, CELLS))
            for bad in ("http://router:5000", "http://127.0.0.1:65536", "https://127.0.0.1:15000",
                        "http://secret@127.0.0.1:15000", "http://127.0.0.1:15000/?key=secret",
                        "http://127.0.0.2:15000", "http://10.0.0.2:15000", "http://127.0.0.1:15 000/"):
                with self.subTest(origin=bad):
                    self.assertIsNone(osrm.configuration(overlay(directory, bad)))
            for extra in ({"TAXIDO_ROUTING_PROVIDER": "GOOGLE"}, {"TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED": "true"},
                          {"TAXIDO_OSRM_RETRIES": "1"}, {"TAXIDO_GOPAY_ENABLED": "true"}):
                self.assertIsNone(osrm.configuration(overlay(directory, origin, **extra)))
            file = overlay(directory, origin)
            with patch.object(osrm.os, "environ", os.environ | {"TAXIDO_OSRM_RESPONSE_TIMEOUT": "PT10S"}):
                self.assertIsNone(osrm.configuration(file))
            (directory / "coverage.json").write_text('{"approvalReference":"secret","cells":[]}', encoding="utf-8")
            self.assertIsNone(osrm.configuration(file))

    def test_valid_contract_and_fixed_request_ignore_proxy_settings(self):
        good = json.dumps(valid_response()).encode()
        proxy = os.environ.get("HTTP_PROXY")
        if proxy is None:
            self.addCleanup(os.environ.pop, "HTTP_PROXY")
        else:
            self.addCleanup(os.environ.__setitem__, "HTTP_PROXY", proxy)
        os.environ["HTTP_PROXY"] = "http://127.0.0.1:1"
        with endpoint(200, good) as (port, paths):
            self.assertEqual(osrm.probe((port, CELLS)), "OSRM_ROUTE")
            self.assertEqual(osrm.probe((port, CELLS)), "OSRM_ROUTE")
            self.assertEqual(paths, [osrm.ROUTE, osrm.ROUTE])

    def test_non_finite_json_tokens_are_rejected_anywhere_in_the_route(self):
        for token in ("NaN", "Infinity", "-Infinity"):
            value = float(token)
            for fields in ({"weight": value}, {"duration": value}, {"metadata": {"values": [value]}}):
                response = valid_response()
                response["routes"][0].update(fields)
                with self.subTest(token=token, field=next(iter(fields))), endpoint(
                        200, json.dumps(response).encode()) as (port, paths):
                    self.assertEqual(osrm.probe((port, CELLS)), "OSRM_RESPONSE")
                    self.assertEqual(paths, [osrm.ROUTE])

    def test_quoted_non_finite_text_is_valid_json(self):
        response = valid_response()
        response["routes"][0]["metadata"] = {"values": ["NaN", "Infinity", "-Infinity"]}
        with endpoint(200, json.dumps(response).encode()) as (port, paths):
            self.assertEqual(osrm.probe((port, CELLS)), "OSRM_ROUTE")
            self.assertEqual(paths, [osrm.ROUTE])

    def test_http_and_response_failures(self):
        good = valid_response()
        missing = dict(good, routes=[{"duration": 64.2}])
        negative = dict(good, routes=[good["routes"][0] | {"distance": -1}])
        invalid_waypoints = dict(good, waypoints=list(reversed(good["waypoints"])))
        for status, body, headers, expected in (
            (302, b"", {"Location": "http://127.0.0.1:1"}, "OSRM_HTTP_ERROR"),
            (404, b"private-response", {}, "OSRM_HTTP_ERROR"),
            (500, b"private-response", {}, "OSRM_HTTP_ERROR"),
            (502, b"private-response", {}, "OSRM_GATEWAY_UNAVAILABLE"),
            (400, b'{"code":"NoRoute"}', {}, "OSRM_NO_ROUTE"),
            (400, b'{"code":"NoSegment"}', {}, "OSRM_NO_ROUTE"),
            (200, b'{"code":"NoRoute"}', {}, "OSRM_RESPONSE"),
            (200, b'{"code":"Ok","routes":[]}', {}, "OSRM_RESPONSE"),
            (200, b'{"invalid":', {}, "OSRM_RESPONSE"),
            (200, b'{"code":"NoRoute","code":"Ok"}', {}, "OSRM_RESPONSE"),
            (200, json.dumps(good).encode() + b" {}", {}, "OSRM_RESPONSE"),
            (200, json.dumps(missing).encode(), {}, "OSRM_RESPONSE"),
            (200, json.dumps(negative).encode(), {}, "OSRM_RESPONSE"),
            (200, json.dumps(invalid_waypoints).encode(), {}, "OSRM_RESPONSE"),
            (200, json.dumps(good).encode(), {"Content-Encoding": "gzip"}, "OSRM_RESPONSE"),
            (200, json.dumps(good).encode(), {"Content-Length": "4096"}, "OSRM_RESPONSE"),
            (200, b"x" * (osrm.MAX_BYTES + 1), {}, "OSRM_RESPONSE"),
        ):
            with self.subTest(status=status, expected=expected), endpoint(status, body, headers) as (port, paths):
                self.assertEqual(osrm.probe((port, CELLS)), expected)
                self.assertEqual(paths, [osrm.ROUTE])

    def test_no_listener_and_stalled_response_are_bounded(self):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            self.assertIn(osrm.probe((sock.getsockname()[1], CELLS)), {"OSRM_CONNECT", "OSRM_CONNECT_TIMEOUT"})
        with endpoint(200, b"", stall=threading.Event()) as (port, paths):
            start = time.monotonic()
            self.assertEqual(osrm.probe((port, CELLS)), "OSRM_DEADLINE")
            self.assertLess(time.monotonic() - start, 5)
            self.assertEqual(paths, [osrm.ROUTE])
