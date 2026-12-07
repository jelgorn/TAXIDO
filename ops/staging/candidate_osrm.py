"""Isolated OSRM Route probe for an already verified closed candidate."""
from decimal import Decimal
import http.client
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys


POINTS = ((17.1112, 48.1486), (17.1170, 48.1465))
ROUTE = "/route/v1/driving/17.1112,48.1486;17.1170,48.1465"
ROUTE += "?alternatives=false&overview=false&steps=false&generate_hints=false"
MAX_BYTES = 262144
SNAP_METERS = 100
FLAGS = {
    "TAXIDO_ROUTING_PROVIDER": "OSRM",
    "TAXIDO_OSRM_ALLOWED_ADDRESSES": "127.0.0.1",
    "TAXIDO_OSRM_ALLOW_LOOPBACK": "true",
    "TAXIDO_OSRM_RETRIES": "0",
}
BASE_URL = "TAXIDO_OSRM_BASE_URL"
COVERAGE = "TAXIDO_OSRM_COVERAGE_FILE"
RESULTS = {
    "OSRM_ROUTE": ("PASS", "Driving route returned verified distances, durations, legs and waypoints."),
    "OSRM_CONNECT": ("BLOCKED", "Check the loopback binding, router startup, image and prepared dataset."),
    "OSRM_CONNECT_TIMEOUT": ("BLOCKED", "The connection deadline expired. Check the loopback listener or bridge."),
    "OSRM_TRANSPORT": ("FAIL", "Connection opened but the HTTP exchange failed. Check router and bridge health."),
    "OSRM_DEADLINE": ("FAIL", "The HTTP exchange exceeded the probe deadline. Check router load or stalled responses."),
    "OSRM_GATEWAY_UNAVAILABLE": ("BLOCKED", "Bridge could not serve the route. Check the router and dataset startup logs."),
    "OSRM_HTTP_ERROR": ("FAIL", "Unexpected HTTP status. Check the ingress, API path and driving profile."),
    "OSRM_NO_ROUTE": ("FAIL", "No route or segment for the public probe points. Check graph coverage, connectivity and car profile."),
    "OSRM_RESPONSE": ("FAIL", "Invalid Route response. Check service identity, media type, result code, metrics and snapping."),
    "OSRM_PROBE_WORKER": ("BLOCKED", "The bounded local probe worker could not execute."),
}


def configuration(path):
    from preflight import ROOT, PrivateFileError, coverage_document_valid, open_private, parse_pairs

    try:
        with open_private(path, ROOT) as stream:
            data = stream.read(4097)
        if len(data) > 4096:
            return None
        env = parse_pairs(data)
        if set(env) != FLAGS.keys() | {BASE_URL, COVERAGE} or any(env[k] != v for k, v in FLAGS.items()):
            return None
        # Numeric loopback only, matching the isolated Spring origin. No DNS, proxy or redirects.
        match = re.fullmatch(r"http://127\.0\.0\.1:([1-9][0-9]{0,4})/?", env[BASE_URL])
        if not match or int(match[1]) > 65535 or not Path(env[COVERAGE]).is_absolute():
            return None
        process_keys = set(env) | {k for k in os.environ if k.startswith("TAXIDO_OSRM_")}
        if any(os.environ.get(k) and os.environ[k] != env.get(k) for k in process_keys):
            return None
        with open_private(env[COVERAGE], ROOT) as stream:
            data = stream.read(MAX_BYTES + 1)
        doc = json.loads(data, parse_float=Decimal, object_pairs_hook=unique_fields)
        if len(data.encode("utf-8")) > MAX_BYTES or not coverage_document_valid(doc):
            return None
        bounds = ("minLongitude", "maxLongitude", "minLatitude", "maxLatitude")
        if any(not valid_number(cell[k], -180, 180, 7) for cell in doc["cells"] for k in bounds):
            return None
        cells = [[*(float(cell[k]) for k in bounds), cell["regionCode"], cell["municipalityCode"]]
                 for cell in doc["cells"]]
        if any(cell_for(point, cells) is None for point in POINTS):
            return None
        return int(match[1]), cells
    except (PrivateFileError, OSError, ValueError, TypeError, KeyError, AttributeError, ArithmeticError, RecursionError):
        return None


def cell_for(point, cells):
    lon, lat = point
    return next(((region, municipality) for west, east, south, north, region, municipality in cells
                 if west < lon < east and south < lat < north), None)


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("Duplicate JSON field")
    return fields


def reject_constant(_token):
    raise ValueError("Non-standard JSON numeric constant")


def valid_number(value, minimum, maximum, digits=None):
    return (type(value) in (int, Decimal) and minimum <= value <= maximum
            and (digits is None or value == round(value, digits)))


def separation(point, snapped):
    lon, lat = map(math.radians, point)
    other_lon, other_lat = map(math.radians, snapped)
    distance = math.sin((other_lat - lat) / 2) ** 2 + (
        math.cos(lat) * math.cos(other_lat) * math.sin((other_lon - lon) / 2) ** 2)
    return 12742000 * math.asin(math.sqrt(min(1, distance)))


def valid_route(value, cells):
    routes, waypoints = value["routes"], value["waypoints"]
    if (value["code"] != "Ok" or not isinstance(routes, list) or len(routes) != 1
            or not isinstance(waypoints, list) or len(waypoints) != len(POINTS)):
        return False
    route = routes[0]
    if not isinstance(route["legs"], list) or len(route["legs"]) != 1:
        return False
    leg = route["legs"][0]
    for metric, maximum in (("distance", 10000000), ("duration", 604800)):
        if not (valid_number(route[metric], Decimal("0.001"), maximum, 3)
                and valid_number(leg[metric], 0, 10000000, 3)
                and abs(route[metric] - leg[metric]) <= 1):
            return False
    for point, waypoint in zip(POINTS, waypoints, strict=True):
        lon, lat = waypoint["location"]
        if not (valid_number(lon, -180, 180, 7) and valid_number(lat, -90, 90, 7)
                and valid_number(waypoint["distance"], 0, SNAP_METERS)):
            return False
        snapped = float(lon), float(lat)
        if separation(point, snapped) > SNAP_METERS + 2 or cell_for(snapped, cells) != cell_for(point, cells):
            return False
    return True


def request_route(port, cells):
    # http.client connects directly and does not follow redirects or use proxy environment variables.
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=1)
    try:
        try:
            connection.connect()
        except TimeoutError:
            return "OSRM_CONNECT_TIMEOUT"
        except OSError:
            return "OSRM_CONNECT"
        connection.sock.settimeout(3)
        connection.request("GET", ROUTE, headers={"Accept": "application/json", "Accept-Encoding": "identity"})
        with connection.getresponse() as response:
            if response.status in {502, 503, 504}:
                return "OSRM_GATEWAY_UNAVAILABLE"
            if response.status not in {200, 400}:
                return "OSRM_HTTP_ERROR"
            if (response.headers.get_content_type() != "application/json"
                    or response.headers.get("Content-Encoding", "identity").lower() != "identity"):
                return "OSRM_RESPONSE"
            body = response.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES or response.length not in (0, None):
                return "OSRM_RESPONSE"
            value = json.loads(body, parse_float=Decimal, parse_constant=reject_constant,
                               object_pairs_hook=unique_fields)
            if response.status == 400 and value["code"] in ("NoRoute", "NoSegment"):
                return "OSRM_NO_ROUTE"
            if response.status == 200 and valid_route(value, cells):
                return "OSRM_ROUTE"
            return "OSRM_RESPONSE"
    except TimeoutError:
        return "OSRM_DEADLINE"
    except (OSError, http.client.HTTPException):
        return "OSRM_TRANSPORT"
    except (ValueError, TypeError, KeyError, IndexError, ArithmeticError, RecursionError):
        return "OSRM_RESPONSE"
    finally:
        connection.close()


def probe(config):
    # A socket timeout alone allows a server to drip-feed bytes indefinitely.
    try:
        result = subprocess.run([sys.executable, "-IB", str(Path(__file__).resolve())],
                                input=json.dumps(config), capture_output=True, text=True, timeout=4)
    except subprocess.TimeoutExpired:
        return "OSRM_DEADLINE"
    except OSError:
        return "OSRM_PROBE_WORKER"
    code = result.stdout.strip()
    return code if result.returncode == 0 and code in RESULTS else "OSRM_PROBE_WORKER"


if __name__ == "__main__":
    print(request_route(*json.load(sys.stdin)))
