"""Mandatory Docker integration in the Infra and policy lane."""
import http.client
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest
from uuid import uuid4

import candidate_osrm as osrm


HERE = Path(__file__).resolve().parent
IMAGE = "ghcr.io/project-osrm/osrm-backend@sha256:641770fc71eb46209353a547143b13237bb63bd984cc38ddaa20f6c666bda8dd"
CELLS = [[17.108, 17.12, 48.145, 48.153, "BRATISLAVA", "528595"]]


def docker(*args, timeout=30):
    result = subprocess.run(["docker", *args], capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise AssertionError(f"Docker {args[0]} failed: {result.stderr[-4000:]}")
    return (result.stdout + (result.stderr if args[0] == "logs" else "")).strip()


class RealOsrmTest(unittest.TestCase):
    def test_pinned_car_graph_contract_missing_dataset_and_restart(self):
        project = "taxido-a3-" + uuid4().hex[:12]
        with tempfile.TemporaryDirectory() as directory:
            data = Path(directory)
            shutil.copyfile(HERE / "fixtures" / "osrm-a3.osm", data / "map.osm")
            docker("pull", "--platform", "linux/amd64", IMAGE, timeout=90)
            limits = ("--platform", "linux/amd64", "--cpus", "1", "--memory", "512m", "--pids-limit", "64",
                      "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                      "--tmpfs", "/tmp:rw,noexec,nosuid,size=32m")
            if os.name == "posix":
                # The cap-dropped container must own the private host bind directory.
                limits += ("--user", f"{os.getuid()}:{os.getgid()}")
            for command in (("osrm-extract", "--threads", "1", "-p", "/opt/car.lua", "/data/map.osm"),
                            ("osrm-partition", "--threads", "1", "/data/map.osrm"),
                            ("osrm-customize", "--threads", "1", "/data/map.osrm")):
                # Named preparation containers can be removed even when the Docker CLI times out.
                name = project + "-prepare"
                try:
                    docker("run", "--rm", "--name", name, "--network", "none", *limits,
                           "--volume", f"{data}:/data", IMAGE, *command, timeout=45)
                finally:
                    subprocess.run(["docker", "rm", "-f", name], capture_output=True, timeout=15)

            self.assertEqual(docker("run", "--rm", "--network", "none", *limits, IMAGE, "osrm-routed", "--version"),
                             "v26.11.0")
            broken = project + "-missing"
            router = project + "-router"
            docker("network", "create", project)
            try:
                args = (*limits, "--network", project, "--publish", "127.0.0.1::5000",
                        "--volume", f"{data}:/data:ro", IMAGE, "osrm-routed", "--threads", "1", "--algorithm", "mld")
                docker("run", "-d", "--name", broken, *args, "/data/missing.osrm")
                self.assertNotEqual(docker("wait", broken, timeout=12), "0")
                self.assertIn("missing.osrm", docker("logs", broken))
                docker("run", "-d", "--name", router, *args, "/data/map.osrm")
                first_port = self.ready(router)
                self.assertEqual(osrm.probe((first_port, CELLS)), "OSRM_ROUTE")

                # Check raw, real-provider behavior beyond the preflight's single representative route.
                conn = http.client.HTTPConnection("127.0.0.1", first_port, timeout=2)
                try:
                    conn.request("GET", osrm.ROUTE)
                    with conn.getresponse() as response:
                        self.assertEqual(response.status, 200)
                        route = json.load(response)["routes"][0]
                        self.assertAlmostEqual(route["distance"], 508.0, delta=25)
                        self.assertGreater(route["duration"], 30)
                        self.assertLess(route["duration"], 120)
                    path, options = osrm.ROUTE.split("?")
                    start, end = path.rsplit("/", 1)[1].split(";")
                    conn.request("GET", f"/route/v1/driving/{end};{start}?{options}")
                    with conn.getresponse() as response:
                        self.assertEqual((response.status, json.load(response)["code"]), (400, "NoRoute"))
                finally:
                    conn.close()
                docker("stop", "--time", "2", router)
                self.assertIn(osrm.probe((first_port, CELLS)), {"OSRM_CONNECT", "OSRM_CONNECT_TIMEOUT", "OSRM_TRANSPORT"})
                docker("start", router)
                self.ready(router)
            finally:
                subprocess.run(["docker", "rm", "-f", router, broken], capture_output=True, timeout=20)
                docker("network", "rm", project)

    def ready(self, router):
        deadline = time.monotonic() + 15
        code = None
        while time.monotonic() < deadline:
            if docker("inspect", "-f", "{{.State.Running}}", router, timeout=5) != "true":
                break
            port = int(docker("port", router, "5000/tcp", timeout=5).rsplit(":", 1)[1])
            code = osrm.probe((port, CELLS))
            if code == "OSRM_ROUTE":
                return port
            time.sleep(0.1)
        self.fail(f"OSRM never served a valid route ({code}): {docker('logs', router, timeout=5)[-4000:]}")
