"""I21/MD01: disposable Spring/PostgreSQL, current APK and emulator; no live providers or captures."""
import argparse
import csv
import hashlib
import json
import math
import os
import pathlib
import re
import shutil
import socket
import subprocess
import threading
import time
import urllib.request
import uuid
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[3]
ANDROID = ROOT / 'mobile/driver-android'
APP = 'eu.taxido.mobile.debug'
ORIGIN = 'http://127.0.0.1:18130'
APK_FILES = ('debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk')
BUILD_CONFIG = 'generated/source/buildConfig/debug/eu/taxido/mobile/BuildConfig.java'
APK_IDENTITIES = ((APP, 'debug'), (APP + '.test', 'debugAndroidTest'))
TEST_RUNNER = 'androidx.test.runner.AndroidJUnitRunner'
CONFIG_FIELDS = {'DEBUG', 'APPLICATION_ID', 'BUILD_TYPE', 'VERSION_CODE', 'VERSION_NAME', 'API_BASE_URL',
                 'NAVIGATION_API_KEY', 'PUSH_APIKEY', 'PUSH_APPID', 'PUSH_ENVIRONMENT', 'PUSH_PROJECTID',
                 'PUSH_SENDERID', 'RIDE_TRACKING_ENABLED', 'DRIVER_SSE_ENABLED', 'ADAPTIVE_GPS_ENABLED',
                 'TRACKING_GRANT_ENABLED', 'PLACE_NAMES', 'LOCAL_MEASUREMENT'}
ANDROID_ATTR = '{http://schemas.android.com/apk/res/android}'


def config_fields(text, packaged=False):
    values = {}
    pattern = (r'^\.field public static final (\w+):(Ljava/lang/String;|Z|I)(?: = (.+))?$' if packaged else
               r'^\s*public static final (String|boolean|int) (\w+) = (.+);\s*$')
    for row in text.splitlines():
        match = re.fullmatch(pattern, row)
        if not match:
            continue
        name, kind, value = match.groups() if packaged else (match[2], match[1], match[3])
        if name in values:
            raise RuntimeError('Ambiguous BuildConfig field: ' + name)
        if packaged and name == 'DEBUG' and value is None:
            values[name] = True
            continue
        try:
            if kind in ('String', 'Ljava/lang/String;'):
                values[name] = json.loads(value)
                if not isinstance(values[name], str): raise ValueError()
            elif kind in ('boolean', 'Z'):
                if value == 'Boolean.parseBoolean("true")': value = 'true'
                if value not in ('true', 'false', '0x0', '0x1'): raise ValueError()
                values[name] = value in ('true', '0x1')
            else:
                values[name] = int(value, 0)
        except (ValueError, TypeError):
            raise RuntimeError('Unsupported BuildConfig value for ' + name) from None
    if set(values) != CONFIG_FIELDS:
        raise RuntimeError('Missing or unexpected BuildConfig fields')
    if packaged:
        if text.count('.class public final Leu/taxido/mobile/BuildConfig;') != 1:
            raise RuntimeError('Wrong or ambiguous packaged BuildConfig class')
        # shortcut: accept this toolchain's DEBUG initializer only; verify and update after compiler changes.
        initializer = re.findall(r'\.method static constructor <clinit>\(\)V(.*?)\.end method', text, re.S)
        expected = ['const-string v0, "true"',
                    'invoke-static {v0}, Ljava/lang/Boolean;->parseBoolean(Ljava/lang/String;)Z',
                    'move-result v0', 'sput-boolean v0, Leu/taxido/mobile/BuildConfig;->DEBUG:Z', 'return-void']
        instructions = [r.strip() for r in initializer[0].splitlines() if r.strip() and not r.strip().startswith(('.', '#'))] if len(initializer) == 1 else []
        if instructions != expected:
            raise RuntimeError('Unsupported packaged DEBUG initializer')
    return values


def isolated_config(values, navigation_key="", ride_tracking=False):
    expected = dict(DEBUG=True, APPLICATION_ID=APP, BUILD_TYPE='debug', API_BASE_URL=ORIGIN,
                    NAVIGATION_API_KEY=navigation_key, PUSH_APIKEY='', PUSH_APPID='', PUSH_ENVIRONMENT='test',
                    PUSH_PROJECTID='', PUSH_SENDERID='', RIDE_TRACKING_ENABLED=ride_tracking,
                    DRIVER_SSE_ENABLED=False, ADAPTIVE_GPS_ENABLED=False, TRACKING_GRANT_ENABLED=False,
                    PLACE_NAMES=bool(navigation_key), LOCAL_MEASUREMENT=True)
    for field, value in expected.items():
        if type(values[field]) is not type(value) or values[field] != value:
            raise RuntimeError('Unsafe APK configuration field: ' + field)
    if type(values['VERSION_CODE']) is not int or values['VERSION_CODE'] < 1:
        raise RuntimeError('Invalid APK version')


def file_hash(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def unchanged_artifacts(snapshot):
    if any(not p.is_file() or file_hash(p) != digest for p, digest in snapshot.items()):
        raise RuntimeError('Build artifacts changed after configuration inspection')


def snapshot_build_outputs(build_root, destination, started_ns):
    generated = build_root / BUILD_CONFIG
    apks = [build_root / 'outputs/apk' / name for name in APK_FILES]
    files = [generated, *apks, *(p.with_name('output-metadata.json') for p in apks)]
    if any(not p.is_file() or p.stat().st_mtime_ns < started_ns for p in files):
        raise RuntimeError('Missing or stale debug build output')
    originals = {p: file_hash(p) for p in files}
    snapshot = {}
    for path, digest in originals.items():
        copy = destination / path.relative_to(build_root)
        copy.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, copy)
        snapshot[copy] = digest
    unchanged_artifacts(originals)
    unchanged_artifacts(snapshot)
    return snapshot


def inspect_built_apks(destination, sdk, command, snapshot, navigation_key=""):
    generated = destination / BUILD_CONFIG
    root = destination / 'outputs/apk'
    apks = [root / name for name in APK_FILES]
    source = generated.read_text(encoding='utf-8')
    if 'package eu.taxido.mobile;' not in source:
        raise RuntimeError('Wrong generated BuildConfig package')
    values = config_fields(source)
    isolated_config(values, navigation_key)
    analyzer = sdk / 'cmdline-tools/latest/bin' / ('apkanalyzer.bat' if os.name == 'nt' else 'apkanalyzer')
    aapt = sdk / 'build-tools/36.0.0' / ('aapt2.exe' if os.name == 'nt' else 'aapt2')
    if not analyzer.is_file() or not aapt.is_file():
        raise RuntimeError('Android SDK APK inspection tools are missing')
    packaged = config_fields(command([str(analyzer), 'dex', 'code', '--class', 'eu.taxido.mobile.BuildConfig', str(apks[0])]).decode('utf-8'), packaged=True)
    isolated_config(packaged, navigation_key)
    if values != packaged:
        raise RuntimeError('Generated BuildConfig and packaged APK disagree')
    for apk, (package, variant) in zip(apks, APK_IDENTITIES):
        metadata = json.loads(apk.with_name('output-metadata.json').read_text(encoding='utf-8'))
        elements = metadata.get('elements', [])
        if (metadata.get('applicationId') != package or metadata.get('variantName') != variant or len(elements) != 1
                or elements[0].get('outputFile') != apk.name or elements[0].get('filters') != []):
            raise RuntimeError('Wrong or ambiguous APK variant metadata')
        document = ET.fromstring(command([str(analyzer), 'manifest', 'print', str(apk)]))
        applications = document.findall('application')
        if document.get('package') != package or len(applications) != 1 or applications[0].get(ANDROID_ATTR + 'debuggable') != 'true':
            raise RuntimeError('Wrong APK package or non-debug variant')
        if package == APP:
            if document.get(ANDROID_ATTR + 'versionCode') != str(values['VERSION_CODE']) or document.get(ANDROID_ATTR + 'versionName') != values['VERSION_NAME']:
                raise RuntimeError('APK version and BuildConfig disagree')
            entries = applications[0].findall('meta-data')
            for name, expected in (('com.google.android.geo.API_KEY', navigation_key), ('firebase_messaging_auto_init_enabled', 'false'),
                                   ('firebase_analytics_collection_enabled', 'false')):
                matches = [e for e in entries if e.get(ANDROID_ATTR + 'name') == name]
                if len(matches) != 1 or matches[0].get(ANDROID_ATTR + 'value') != expected:
                    raise RuntimeError('Unsafe provider manifest metadata: ' + name)
        else:
            runners = document.findall('instrumentation')
            if len(runners) != 1 or runners[0].get(ANDROID_ATTR + 'targetPackage') != APP or runners[0].get(ANDROID_ATTR + 'name') != TEST_RUNNER:
                raise RuntimeError('Wrong AndroidTest APK target or runner')
    resources = command([str(aapt), 'dump', 'resources', str(apks[0])]).decode('utf-8')
    if re.search(r'\bstring/google_app_id\b', resources):
        raise RuntimeError('Packaged Firebase automatic initialization resource is forbidden')
    unchanged_artifacts(snapshot)
    return {name: snapshot[root / name] for name in APK_FILES}


def finish_fixture(process, shutdown):
    errors = []
    code = process.poll()
    if code is not None:
        return code, ['fixture exited before requested shutdown (code ' + str(code) + ')']
    graceful = shutdown is not None
    try:
        if graceful: shutdown()
        else: process.terminate()  # Abort an incomplete startup; the primary startup error remains a failure.
        code = process.wait(timeout=60)
        if graceful and code != 0:
            errors.append('fixture shutdown exit code ' + str(code))
    except Exception as error:
        errors.append('fixture shutdown failed: ' + type(error).__name__)
        try:
            process.terminate()
            code = process.wait(timeout=15)
        except Exception as fallback:
            errors.append('fixture termination failed: ' + type(fallback).__name__)
            try:
                process.kill()
                code = process.wait(timeout=15)
            except Exception as killed:
                errors.append('fixture kill failed: ' + type(killed).__name__)
    return code, errors


def checked_result(raw, expected=None):
    result = raw.decode('utf-8', errors='replace')
    match = re.search(r'OK \(([1-9][0-9]*) tests?\)', result)
    if (not match or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|'
                              r'INSTRUMENTATION_STATUS_CODE: -[1234]\b', result)
            or (expected is not None and int(match[1]) != expected)):
        raise RuntimeError('Instrumentation failed, skipped or selected an unexpected number of tests; see private log')
    return int(match[1])


def validate_fixture(fixture, full_demo=False):
    emails = (fixture.get('email'), fixture.get('otherEmail'))
    approved = (emails == ('driver@next-auth.example.test', 'driver-two@next-auth.example.test') if full_demo
                else all(isinstance(email, str) and email.endswith('@example.test') for email in emails))
    if not approved:
        raise RuntimeError('Synthetic fixture accounts required')
    if not all(isinstance(fixture.get(k), str) and fixture[k] for k in ('password', 'controlKey', 'driverId')):
        raise RuntimeError('Incomplete isolated fixture schema')
    try:
        uuid.UUID(fixture['driverId'])
    except ValueError:
        raise RuntimeError('Fixture driverId must be a UUID') from None


def checked_pending(data):
    if not 30 <= len(data) <= 2048 or data[0] != 1:
        raise RuntimeError('Missing or invalid encrypted command snapshot')
    return data


def validate_full_app_fixture(fixture):
    validate_fixture(fixture)
    if 'route' in fixture:
        route = fixture['route']
        if (fixture.get('simulationOnly') is not True or not isinstance(route, list) or len(route) != 2 or
                any(not isinstance(p, dict) or set(p) != {'latitude', 'longitude'} or
                    any(type(p[k]) not in (int, float) or not math.isfinite(p[k]) or not -limit <= p[k] <= limit
                        for k, limit in (('latitude', 90), ('longitude', 180))) for p in route)):
            raise RuntimeError('Approved simulated route must contain two finite WGS84 points')
    identity = fixture.get('identity', {})
    if type(identity.get('migration')) is not int or identity['migration'] != 70:
        raise RuntimeError('Full-app requires validated V70 database provenance')
    if (fixture.get('backend') != 'http://127.0.0.1:18160' or fixture.get('control') != 'http://127.0.0.1:18161'
            or fixture.get('controlledCard') != 'TEST_CLASSPATH_ONLY_NO_HOSTED_CHECKOUT'
            or identity.get('driverId') != fixture['driverId']
            or not isinstance(identity.get('springPid'), int) or identity['springPid'] <= 0
            or not str(identity.get('database', '')).startswith('taxido_ad03_')):
        raise RuntimeError('Explicit shared controlled CARD fixture required')


def main(args):
    if not re.fullmatch(r'emulator-\d+', args.serial):
        raise RuntimeError('An isolated emulator is required')
    if args.fixture_file and not pathlib.Path(args.fixture_file).is_file():
        raise RuntimeError('Required fixture file is missing')
    full_demo = args.gate == 'demo01'
    full_app = args.gate == 'fullapp'
    interactive = getattr(args, 'interactive', False)
    persistent_userdata = getattr(args, 'persistent_userdata', None)
    if full_app and (not args.fixture_file or not getattr(args, 'demo_node', None) or not getattr(args, 'demo_web', None)
                     or args.test_class or args.recover_lost_accept or interactive or persistent_userdata
                     or os.environ.get('TAXIDO_FULL_APP_E2E') != 'confirm-isolated-controlled-card-only'):
        raise RuntimeError('Start FULL-APP-E2E-01 through the isolated HTTPS launcher')
    if full_demo and (not args.fixture_file or not getattr(args, 'demo_node', None) or not getattr(args, 'demo_web', None)
                      or args.test_class or args.recover_lost_accept):
        raise RuntimeError('Start DEMO-01 through the shared HTTPS launcher')
    if interactive and not full_demo:
        raise RuntimeError('Interactive mode requires DEMO-01')
    google_navigation = getattr(args, 'google_navigation', False)
    navigation_key = ''
    if google_navigation:
        if not full_demo or not interactive or not persistent_userdata or os.environ.get('TAXIDO_ROUTING_PROVIDER') != 'GOOGLE':
            raise RuntimeError('Live Google requires explicit interactive persistent Local Demo')
        text = (ANDROID / 'local.properties').read_text(encoding='utf-8')
        keys = re.findall(r'^taxido\.debug\.navigation\.apiKey=([A-Za-z0-9_-]{20,200})\s*$', text, re.M)
        if len(keys) != 1:
            raise RuntimeError('Configure the restricted debug Navigation key in ignored local.properties')
        navigation_key = keys[0]
    fixture_group = 'i21' if args.gate == 'drv02c' else args.gate
    output = (ROOT / '.cache' / args.gate / ('gate-' + str(time.time_ns()))).absolute()
    output.mkdir(parents=True)
    env = dict(os.environ)
    env.setdefault('GRADLE_USER_HOME', 'C:/Android/Gradle/user-home')
    env.setdefault('ANDROID_HOME', 'C:/Android/Sdk')
    env['JAVA_TOOL_OPTIONS'] = (env.get('JAVA_TOOL_OPTIONS', '') + ' -Dfile.encoding=UTF-8 -Djdk.net.unixdomain.tmpdir=C:/Android').strip()
    android_build = ANDROID
    if os.name == 'nt':
        # Use the checkout's existing subst alias, matching its Kotlin incremental-cache roots.
        for letter in 'DEFGHIJKLMNOPQRSTUVWXYZ':
            alias = pathlib.Path(letter + ':/')
            if alias.exists() and alias.samefile(ROOT):
                android_build = alias / 'mobile/driver-android'
                break
    results = []
    process = None
    browser = None
    browser_exit = None
    emulator = None
    emulator_boot = None
    workspace = output / 'private'
    workspace_owned = False
    snapshot_root = workspace / 'apk-snapshot'
    preflight_passed = False
    attempts = []
    installed_verified = False
    quarantine = {}
    fixture = None
    cleanup_required = False
    reverses = []
    stop = threading.Event()
    gps_errors = []
    feed = None
    errors = []
    cleanup_errors = []
    hashes = {}
    snapshot = {}
    installed = {}
    installed_paths = {}
    fixture_exit = None
    api_level = None
    phase = 'assemble'

    def command(argv, timeout=120, data=None):
        completed = subprocess.run(argv, input=data, capture_output=True, timeout=timeout, env=env)
        if completed.returncode:
            raise RuntimeError('Local command failed (output redacted): ' + ' '.join(str(a) for a in argv[:7]))
        return completed.stdout

    def adb(*argv, data=None, timeout=120):
        return command(['adb', '-s', args.serial, *argv], timeout, data)

    def console_owner():
        port = int(args.serial.split('-')[1])
        script = ("$ErrorActionPreference='Stop'; [Console]::OutputEncoding=[Text.Encoding]::UTF8; "
                  f"$ids=@(Get-NetTCPConnection -ErrorAction Stop | Where-Object {{ $_.LocalPort -eq {port} -and $_.State -eq 'Listen' }} "
                  "| Select-Object -ExpandProperty OwningProcess -Unique); "
                  "if ($ids.Count -gt 1) { throw 'Ambiguous emulator console owner' }; "
                  "if ($ids.Count -eq 1) { Get-CimInstance Win32_Process -Filter ('ProcessId='+$ids[0]) "
                  "| Select-Object ProcessId,ParentProcessId,CommandLine | ConvertTo-Json -Compress }")
        raw = command(['powershell.exe', '-NoProfile', '-NonInteractive', '-Command', script], timeout=15)
        return json.loads(raw) if raw.strip() else None

    def assert_owned_emulator():
        if (emulator_boot is None or emulator.poll() is not None or
                adb('shell', 'cat', '/proc/sys/kernel/random/boot_id', timeout=10).strip() != emulator_boot):
            raise RuntimeError('Emulator ownership could not be verified; manual isolation required')

    def package_present(package):
        rows = adb('shell', 'pm', 'list', 'packages', '--user', '0', package).splitlines()
        if any(not re.fullmatch(rb'package:[A-Za-z0-9_.]+', row) for row in rows):
            raise RuntimeError('Package presence could not be verified')
        return ('package:' + package).encode() in rows

    def control(path):
        origin = 'http://127.0.0.1:18161' if full_demo or full_app else 'http://127.0.0.1:18131'
        headers = {'X-Fixture-Key': fixture['controlKey']} if full_demo else {'Authorization': 'Bearer ' + fixture['controlKey']}
        request = urllib.request.Request(origin + path, method='POST', headers=headers)
        with urllib.request.urlopen(request, timeout=45) as response:
            return json.load(response)

    def build(argv, cwd, name, timeout=900):
        nonlocal phase
        phase = name
        with (output / (name + '.log')).open('wb') as log:
            completed = subprocess.run(argv, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=timeout)
        if completed.returncode:
            raise RuntimeError(name + ' failed; inspect ignored local log')

    def instrument(name, selector, expected=None, extra=()):
        nonlocal phase
        phase = name
        if process and process.poll() is not None:
            raise RuntimeError('Fixture exited before instrumentation')
        print(name + ': ' + selector, flush=True)
        raw = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'captureScreenshots', 'false',
                  '-e', 'class', selector, *extra, APP + '.test/' + TEST_RUNNER, timeout=900)
        (output / (name + '.log')).write_bytes(raw)
        count = checked_result(raw, expected)
        if process and process.poll() is not None:
            raise RuntimeError('Fixture exited during instrumentation')
        results.append({'scenario': name, 'selector': selector, 'tests': count, 'status': 'PASS'})
        print(name + ': PASS (' + str(count) + ')', flush=True)

    def wait_until(predicate, seconds, message):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            if predicate():
                return
            stop.wait(.15)
        raise RuntimeError(message)

    def ui_nodes():
        dump = subprocess.run(['adb', '-s', args.serial, 'shell', 'uiautomator', 'dump',
                               '/sdcard/taxido-gate-window.xml'], capture_output=True, timeout=20)
        if dump.returncode:
            return []
        return list(ET.fromstring(adb('shell', 'cat', '/sdcard/taxido-gate-window.xml')).iter('node'))

    def wait_ui(expected, allow_restored_session=False):
        wait_until(lambda: any(n.get('package') == APP and (
                       n.get('text') == expected or n.get('resource-id') == expected or (allow_restored_session and n.get('resource-id') == 'driver-screen'))
                   for n in ui_nodes()),
                   40, 'Current workspace did not reach the expected recovery state')

    def launch(expected, allow_restored_session=False):
        adb('shell', 'am', 'start', '-W', '-n', APP + '/eu.taxido.mobile.app.MainActivity')
        wait_ui(expected, allow_restored_session)

    def tap_notification(title):
        adb('shell', 'cmd', 'statusbar', 'expand-notifications')
        def tap():
            node = next((n for n in ui_nodes() if n.get('text') == title), None)
            if node is None:
                return False
            bounds = [int(v) for v in re.findall(r'\d+', node.get('bounds', ''))]
            if len(bounds) != 4:
                raise RuntimeError('Notification node has no usable bounds')
            adb('shell', 'input', 'tap', str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))
            return True
        wait_until(tap, 25, 'Required system notification is not reachable')
        wait_ui('Ste online')

    def private(name):
        return adb('exec-out', 'run-as', APP, 'cat', 'no_backup/' + name)

    def pids():
        raw = subprocess.run(['adb', '-s', args.serial, 'shell', 'pidof', APP], capture_output=True, timeout=10)
        return raw.stdout.decode().split()

    def kill_process():
        current = pids()
        if len(current) != 1 or not current[0].isdigit():
            raise RuntimeError('Expected exactly one foreground application PID')
        previous = current[0]
        # UID-scoped SIGKILL preserves notification/PendingIntent state; package force-stop does not.
        adb('shell', 'run-as', APP, 'kill', '-9', previous)
        wait_until(lambda: subprocess.run(['adb', '-s', args.serial, 'shell', 'test', '-d', '/proc/' + previous],
                                          capture_output=True, timeout=10).returncode == 1,
                   15, 'Original application PID is still alive')
        return previous

    def clear_test_app():
        if adb('shell', 'pm', 'clear', APP).strip() != b'Success':
            raise RuntimeError('Test application data cleanup was not confirmed')

    try:
        phase = 'snapshot-workspace'
        workspace.mkdir(mode=0o700)
        workspace_owned = True
        if os.name == 'nt':
            sid = next(csv.reader(command(['whoami', '/user', '/fo', 'csv', '/nh']).decode('ascii', errors='replace').splitlines()))[1]
            if not re.fullmatch(r'S-1-[0-9-]+', sid):
                raise RuntimeError('Could not identify the current Windows account for snapshot ACL')
            command(['icacls', str(workspace), '/inheritance:r', '/grant:r', '*' + sid + ':(OI)(CI)F'])
        build_workspace = (android_build.parents[1] / workspace.relative_to(ROOT))
        init_script = workspace / 'gate-build.gradle'
        init_script.write_text("gradle.beforeProject { p ->\n"
                               "    if (p.path == ':app') p.layout.buildDirectory.set(new File(System.getenv('TAXIDO_GATE_APP_BUILD')))\n"
                               "}\n", encoding='ascii')
        env['TAXIDO_GATE_APP_BUILD'] = str(build_workspace / 'gradle-app')
        started_ns = time.time_ns()
        provider_args = [] if google_navigation else ['-Ptaxido.synthetic=true', '-Ptaxido.synthetic.baseUrl=' + ORIGIN]
        # The gate measures dispatch alone, so location sharing with the customer is switched off here.
        provider_args += ['-Ptaxido.uat.rideTracking=false', '-Ptaxido.uat.trackingGrant=false']
        build([str(android_build / 'gradlew.bat'), '-p', str(android_build), ':app:assembleDebug',
               ':app:assembleDebugAndroidTest', '--rerun-tasks', '--init-script',
               str(build_workspace / init_script.name), *provider_args], android_build, 'assemble')
        phase = 'snapshot-preparation'
        snapshot = snapshot_build_outputs(workspace / 'gradle-app', snapshot_root, started_ns)
        phase = 'apk-preflight'
        hashes = inspect_built_apks(snapshot_root, pathlib.Path(env['ANDROID_HOME']), command, snapshot, navigation_key)
        preflight_passed = True
        phase = 'emulator-preflight'
        if any(env.get(key) for key in ('ADB_SERVER_SOCKET', 'ANDROID_ADB_SERVER_ADDRESS', 'ANDROID_ADB_SERVER_PORT', 'ADB_SERVER_PORT')):
            raise RuntimeError('Disposable emulator requires the default local ADB server')
        avd = env.get('TAXIDO_GATE_AVD', 'TAXIDO_API_37')
        if avd != 'TAXIDO_API_37':
            raise RuntimeError('TAXIDO_GATE_AVD must name the dedicated TAXIDO_API_37 template')
        if any(row.split()[:1] == [args.serial.encode()] for row in command(['adb', 'devices']).splitlines()):
            raise RuntimeError('Emulator serial already in use; manual isolation required')
        if persistent_userdata:
            private = env.get('TAXIDO_LOCAL_DEMO_PRIVATE')
            avd_data = pathlib.Path(persistent_userdata)
            if (not interactive or not full_demo or not private or
                    env.get('TAXIDO_PERSISTENT_DEMO') != 'confirm-persistent-local-demo' or
                    avd_data.resolve() != pathlib.Path(private).resolve() / 'android-TAXIDO_API_37' or
                    (avd_data / 'taxido-demo-owner.txt').read_text(encoding='utf-8') !=
                    'TAXIDO_API_37|taxido_demo_local|127.0.0.1:18160'):
                raise RuntimeError('Persistent userdata requires the owned interactive Local Demo directory')
            avd_data_arg = str(avd_data.resolve())
        else:
            avd_data = workspace / 'avd-data'
            avd_data.mkdir()
            avd_data_arg = str(build_workspace / avd_data.name)
        emulator_exe = pathlib.Path(env['ANDROID_HOME']) / 'emulator' / ('emulator.exe' if os.name == 'nt' else 'emulator')
        with (output / 'emulator.log').open('wb') as log:
            emulator = subprocess.Popen([str(emulator_exe), '-avd', avd, '-port', args.serial.split('-')[1],
                                         '-datadir', avd_data_arg, '-data', str(pathlib.Path(avd_data_arg) / 'userdata-qemu.img'),
                                         '-no-snapshot', *([] if interactive else ['-no-window']), '-no-audio', '-gpu', 'swiftshader'],
                                        env=env, stdout=log, stderr=subprocess.STDOUT,
                                        creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' and not interactive else 0)

        def emulator_ready():
            if emulator.poll() is not None:
                raise RuntimeError('Disposable emulator exited; inspect ignored emulator log')
            try:
                return adb('shell', 'getprop', 'sys.boot_completed', timeout=10).strip() == b'1'
            except (RuntimeError, subprocess.TimeoutExpired):
                return False

        wait_until(emulator_ready, 180, 'Disposable emulator boot timed out')
        owner = console_owner()
        if (not owner or emulator.pid not in (owner['ProcessId'], owner['ParentProcessId']) or
                avd_data_arg.replace('\\', '/').casefold() not in owner['CommandLine'].replace('\\', '/').casefold() or
                adb('shell', 'getprop', 'ro.kernel.qemu').strip() != b'1'):
            raise RuntimeError('Disposable emulator console owner not confirmed; manual isolation required')
        boot = adb('shell', 'cat', '/proc/sys/kernel/random/boot_id', timeout=10).strip()
        uuid.UUID(boot.decode('ascii'))
        emulator_boot = boot
        assert_owned_emulator()
        api_level = int(adb('shell', 'getprop', 'ro.build.version.sdk'))
        avd_identity = adb('emu', 'avd', 'name').decode('ascii').split()
        if avd_identity != [avd, 'OK'] or api_level != 37:
            raise RuntimeError('ADB target must be TAXIDO_API_37 on API 37')
        if adb('reverse', '--list').strip():
            raise RuntimeError('Use a dedicated emulator without existing reverse mappings')
        if not persistent_userdata and any(package_present(package) for package, _ in APK_IDENTITIES):
            raise RuntimeError('Test packages already present; manual isolation required')
        if args.fixture_file:
            manifest = pathlib.Path(args.fixture_file)
        else:
            manifest = ROOT / '.cache' / fixture_group / 'device-fixture.json'
            if manifest.exists():
                raise RuntimeError('Existing fixture must not be overwritten; close its owner first')
            for port in (18130, 18131):
                with socket.socket() as probe:
                    if probe.connect_ex(('127.0.0.1', port)) == 0:
                        raise RuntimeError('Isolated fixture ports are already in use')
            classpath_file = output / 'fixture-classpath.txt'
            build([shutil.which('mvn.cmd') or 'mvn', '-B', '-ntp', 'test-compile', 'dependency:build-classpath',
                   '-Dmdep.includeScope=test', '-Dmdep.outputFile=../' + classpath_file.relative_to(ROOT).as_posix()],
                  ROOT / 'backend', 'fixture-compile')
            env['TAXIDO_' + fixture_group.upper() + '_DEVICE_FIXTURE'] = 'yes'
            if fixture_group == 'i21':
                env['TAXIDO_I21_FIXTURE_SCENARIO'] = (args.operation + '_RECOVERY' if args.gate == 'drv02c' else
                    'ACCEPT_RECOVERY' if args.recover_lost_accept else 'I21')
            dependencies = classpath_file.read_text(encoding='utf-8').strip()
            classpath = 'target/test-classes;target/classes;' + dependencies
            if not all(pathlib.Path(p).is_file() for p in dependencies.split(';')):
                raise RuntimeError('Generated fixture dependency classpath contains missing files')
            phase = 'fixture-startup'
            fixture_class = {'i21': 'AndroidDriverDeviceFixture', 'md01': 'AndroidPushDeviceFixture',
                             'earn02': 'AndroidEarningsDeviceFixture',
                             'i22': 'AndroidActiveRideDeviceFixture'}[fixture_group]
            with (output / 'fixture.log').open('wb') as log:
                process = subprocess.Popen(['java', '-Xmx512m', '-cp', classpath, 'eu.taxido.backend.' + fixture_class],
                                           cwd=ROOT / 'backend', env=env, stdout=log, stderr=subprocess.STDOUT,
                                           creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0)
            def fixture_ready():
                if process.poll() is not None:
                    raise RuntimeError('Isolated Spring fixture exited; inspect ignored fixture log')
                return manifest.is_file()
            wait_until(fixture_ready, 180, 'Isolated Spring fixture startup timed out')
        phase = 'fixture-contract'
        fixture = json.loads(manifest.read_text(encoding='utf-8-sig'))
        validate_fixture(fixture, full_demo)
        if full_app:
            validate_full_app_fixture(fixture)
            if manifest.resolve() != pathlib.Path(env['TAXIDO_NEXT_AUTH_READY']).resolve():
                raise RuntimeError('Shared CARD manifest path mismatch')
        if full_demo:
            if (manifest.resolve() != pathlib.Path(env['TAXIDO_NEXT_AUTH_READY']).resolve()
                    or fixture.get('backend') != 'http://127.0.0.1:18160'
                    or fixture.get('control') != 'http://127.0.0.1:18161'
                    or env.get('TAXIDO_NEXT_FULL_DEMO') != ('interactive' if interactive else 'yes')):
                raise RuntimeError('Shared DEMO-01 manifest or loopback origin mismatch')
            shared_identity = control('/demo01/identity')
            if persistent_userdata and shared_identity['database'] != 'taxido_demo_local':
                raise RuntimeError('Persistent userdata cannot use a disposable database')
            if shared_identity['migration'] not in (31, 32, 33, 35):
                raise RuntimeError('DEMO-01 requires a supported Flyway V31/V32/V33/V35 schema')
        else:
            control('/evidence')
        phase = 'install'
        for name, (package, variant) in zip(APK_FILES, APK_IDENTITIES):
            assert_owned_emulator()
            if not persistent_userdata and package_present(package):
                raise RuntimeError('Test package appeared before installation; manual isolation required')
            unchanged_artifacts(snapshot)
            path = snapshot_root / 'outputs/apk' / name
            attempts.append({'path': str(path), 'sha256': hashes[name], 'package': package, 'variant': variant})
            adb('install', '-t', *(['-r'] if persistent_userdata else []), str(path))
        phase = 'installed-artifact-check'
        assert_owned_emulator()
        for name, (package, _) in zip(APK_FILES, APK_IDENTITIES):
            locations = adb('shell', 'pm', 'path', package).decode('utf-8').splitlines()
            if len(locations) != 1 or not re.fullmatch(r'package:/data/app/[A-Za-z0-9_~./=+-]+/base\.apk', locations[0]):
                raise RuntimeError('Wrong or ambiguous installed test APK')
            installed_path = locations[0].removeprefix('package:')
            digest = adb('shell', 'sha256sum', installed_path).decode('utf-8').split()[0]
            if digest != hashes[name]:
                raise RuntimeError('Installed APK does not match the inspected artifact')
            installed[package] = digest
            installed_paths[package] = installed_path
        unchanged_artifacts(snapshot)
        installed_verified = True
        cleanup_required = not persistent_userdata
        phase = 'fixture-transfer'
        if not persistent_userdata:
            clear_test_app()
        adb('shell', 'run-as', APP, 'mkdir', '-p', 'no_backup')
        names = ([] if interactive else ['demo01-test-fixture.json'] if full_demo else
                 ['earn02-test-fixture.json'] if args.gate == 'earn02' else
                 ['md01-test-fixture.json'] if args.gate == 'md01' else
                 ['i22-test-fixture.json', 'i20-test-fixture.json'] if args.gate in ('drv02c', 'i22') else
                 ['i21-test-fixture.json', 'i20-test-fixture.json'])
        for name in names:
            adb('shell', '-T', 'run-as', APP, 'sh', '-c', "'cat > no_backup/" + name + "'",
                data=json.dumps(fixture).encode())
        for port, host in ((18130, 18160), (18131, 18161)) if full_demo or full_app else ((18130, 18130), (18131, 18131)):
            if interactive and port == 18131:
                continue
            adb('reverse', 'tcp:' + str(port), 'tcp:' + str(host))
            reverses.append(port)
        adb('logcat', '-c')
        def gps():
            try:
                motion_started = None
                motion_done = False
                while not stop.is_set():
                    position = ['17.1', '48.1'] if full_demo else ['17.1235', '48.1235']
                    fraction = 0
                    shared = None
                    if full_app and 'route' in fixture:
                        shared = control('/fullapp/state')
                        if shared['status'] == 'IN_PROGRESS':
                            if motion_started is None: motion_started = time.monotonic()
                            fraction = min(1, (time.monotonic() - motion_started) / 15)
                        elif motion_done: fraction = 1
                        pickup, dropoff = fixture['route']
                        position = [str(pickup[k] + (dropoff[k] - pickup[k]) * fraction) for k in ('longitude', 'latitude')]
                    adb('emu', 'geo', 'fix', *position, '0', '10')
                    if shared and fraction == 1 and shared['phase'] == 'STARTED_SEEN' and not motion_done:
                        control('/fullapp/simulated-motion'); motion_done = True
                    stop.wait(3)
            except Exception:
                gps_errors.append(True)
        if args.gate != 'earn02':
            feed = threading.Thread(target=gps, daemon=True)
            feed.start()
        if full_app:
            phase = 'shared-card-browser-and-apk'
            with (manifest.parent / 'full-app-browser.log').open('wb') as log:
                browser = subprocess.Popen([args.demo_node, 'node_modules/@playwright/test/cli.js', 'test',
                    '--config', 'playwright.full-app.config.ts'], cwd=args.demo_web, env=env, stdout=log, stderr=subprocess.STDOUT,
                    creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0)
            instrument('browser-card-lost-accept', 'eu.taxido.mobile.LiveDriverDeviceTest#fullAppBrowserBookingAcceptsWithResponseLoss',
                       1, ('-e', 'fullAppE2e', 'yes'))
            launch('driver-pending-command')
            ciphertext = checked_pending(private('driver-command.v1'))
            business_posts = control('/fullapp/state')['businessPosts']
            previous = kill_process()
            launch('driver-pending-command')
            current = pids()
            if (len(current) != 1 or current[0] == previous or private('driver-command.v1') != ciphertext
                    or control('/fullapp/state')['businessPosts'] != business_posts):
                raise RuntimeError('Shared CARD process/pending/no-replay invariant failed')
            control('/recover')
            instrument('browser-card-restored-lifecycle', 'eu.taxido.mobile.LiveDriverDeviceTest#fullAppRestoredProcessCompletesBrowserRide',
                       1, ('-e', 'fullAppE2e', 'yes'))
            browser_exit = browser.wait(timeout=75)
            if browser_exit:
                raise RuntimeError('Shared CARD browser failed; inspect protected browser log')
            proof = json.loads((manifest.parent / 'full-app-browser-evidence.json').read_text(encoding='utf-8'))
            server = control('/fullapp/verify')
            if (proof.get('status') != 'PASS' or proof.get('identity') != fixture['identity'] or server['identity'] != fixture['identity']
                    or proof.get('bookingId') != server['bookingId'] or server.get('status') != 'PASS' or server['businessPosts'] != 4):
                raise RuntimeError('Browser/APK/database shared identity or single lifecycle failed')
            results.append({'scenario': 'shared-controlled-card', 'status': 'PASS', 'browserExitCode': browser_exit,
                            'oldPid': int(previous), 'newPid': int(current[0]), 'server': server, 'browser': proof})
        elif full_demo and interactive:
            launch('Prihlásenie vodiča', allow_restored_session=bool(persistent_userdata))
            print('Local Customer Web: https://127.0.0.1:8443', flush=True)
            print('Synthetic accounts and password: ' + str(manifest), flush=True)
            stop_file = manifest.parent / 'stop-demo'
            print('Stop: create ' + str(stop_file), flush=True)
            wait_until(stop_file.is_file, 6600, 'Interactive demo reached its local time limit')
            results.append({'scenario': 'interactive-local-stack', 'status': 'PASS', 'identity': shared_identity})
        elif full_demo:
            phase = 'shared-browser-and-apk'
            with (manifest.parent / 'demo01-browser.log').open('wb') as log:
                browser = subprocess.Popen([args.demo_node, 'node_modules/@playwright/test/cli.js', 'test',
                    '--config', 'playwright.booking-create.config.ts', '--grep', 'REAL FULL DEMO'],
                    cwd=args.demo_web, env=env, stdout=log, stderr=subprocess.STDOUT,
                    creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0)
            instrument('browser-bookings-on-driver-apk',
                'eu.taxido.mobile.LiveDriverDeviceTest#browserBookingsCompleteAndSettleInActualDriverWorkspace',
                1, ('-e', 'demo01', 'yes'))
            browser_exit = browser.wait(timeout=75)
            if browser_exit:
                raise RuntimeError('DEMO-01 browser gate failed; inspect protected browser log')
            proofs = [json.loads(p.read_text(encoding='utf-8')) for p in
                      (manifest.parent / 'booking-create-browser-results').rglob('demo01-evidence.json')]
            if ({p['ride']['payment_method'] for p in proofs} != {'CASH', 'CARD'} or len(proofs) != 2
                    or any(p['identity'] != shared_identity or p['web'] != 'PASS' or p['android'] != 'PASS' for p in proofs)):
                raise RuntimeError('Both browser/APK proofs must identify the same Spring and PostgreSQL instance')
            launch('Ste offline')
            previous = kill_process()
            launch('Ste offline')
            current = pids()
            if len(current) != 1 or current[0] == previous:
                raise RuntimeError('Driver process replacement was not verified')
            instrument('persisted-ledger-and-account-switch',
                'eu.taxido.mobile.LiveDriverDeviceTest#fullDemoRestartAndForeignDriverIsolation',
                1, ('-e', 'demo01', 'yes'))
            results.append({'scenario': 'shared-cash-card', 'status': 'PASS', 'browserExitCode': browser_exit,
                            'oldPid': int(previous), 'newPid': int(current[0]), 'rides': proofs})
        elif args.test_class:
            extra = ('-e', 'drv02aRecovery', 'yes', '-e', 'operation', args.operation) if args.gate == 'drv02c' else ()
            instrument('selected-diagnostic', args.test_class, extra=extra)
        elif args.gate == 'earn02':
            instrument('earnings-compose', 'eu.taxido.mobile.EarningsUiDeviceTest', 3)
            instrument('earnings-navigation', 'eu.taxido.mobile.DriverScreenDeviceTest', 7)
            instrument('active-ride-and-offer-ui', 'eu.taxido.mobile.ActiveRideUiDeviceTest,eu.taxido.mobile.DriverOffersUiDeviceTest', 13)
            instrument('earnings-recorded-confirmed', 'eu.taxido.mobile.LiveEarningsDeviceTest#recordedThenConfirmed',
                       1, ('-e', 'earn02', 'yes'))
            launch('Ste offline')
            previous = kill_process()
            launch('Ste offline')
            current = pids()
            if len(current) != 1 or current[0] == previous:
                raise RuntimeError('Earnings process replacement was not verified')
            instrument('earnings-restarted-owner', 'eu.taxido.mobile.LiveEarningsDeviceTest#restoredSessionLoadsConfirmedEarnings',
                       1, ('-e', 'earn02', 'yes'))
            results.append(dict(scenario='earnings-ledger-and-process', status='PASS',
                                oldPid=int(previous), newPid=int(current[0]), serverEvidence=control('/earnings-verify')))
        elif args.gate == 'i21':
            instrument('permission-matrix', 'eu.taxido.mobile.AndroidLocationPermissionDeviceTest', 1)
            for test, count in (('DriverUiDeviceTest', 1), ('LoginUiDeviceTest', 5),
                                ('SecureStorageDeviceTest', 3), ('DriverScreenDeviceTest', 7)):
                instrument(test, 'eu.taxido.mobile.' + test, count)
            instrument('real-auth', 'eu.taxido.mobile.LiveAuthDeviceTest#realLoginRestartRotationMeLogoutAndAccountBoundary', 1)
            if args.recover_lost_accept:
                instrument('lost-accept', 'eu.taxido.mobile.LiveDriverDeviceTest#redesignedWorkspaceCompletesSystemOfferOnIsolatedBackend',
                           1, ('-e', 'drvFinishE2e', 'lose-accept'))
                previous = private('drv-finish-pid').strip().decode()
                control('/recover')
                instrument('restore-accept', 'eu.taxido.mobile.LiveDriverDeviceTest#restoredProcessCompletesAssignedSystemRideWithoutReplay',
                           1, ('-e', 'drvFinishE2e', 'restore'))
            else:
                instrument('scheduler-decisions-lifecycle', 'eu.taxido.mobile.LiveDriverDeviceTest#schedulerOffersForegroundGpsDeclineAcceptAndActualResponseLoss', 1)
                instrument('prepare-auth', 'eu.taxido.mobile.LiveAuthDeviceTest#prepareProcessDeath', 1, ('-e', 'prepareDeath', 'yes'))
                instrument('prepare-pending', 'eu.taxido.mobile.LiveDriverDeviceTest#preparePendingProcessDeath', 1, ('-e', 'i21Death', 'yes'))
                phase = 'i21-process-death'
                launch('driver-pending-command')
                before = private('driver-command.v1')
                mutations = control('/mutation-count')['count']
                previous = kill_process()
                launch('driver-pending-command')
                current = pids()
                if len(current) != 1 or current[0] == previous or private('driver-command.v1') != before:
                    raise RuntimeError('I21 process replacement/pending ciphertext invariant failed')
                if mutations != control('/mutation-count')['count']:
                    raise RuntimeError('I21 bootstrap replayed a business mutation')
                results.append({'scenario': 'pending-process-death', 'status': 'PASS', 'oldPid': int(previous), 'newPid': int(current[0])})
        elif args.gate in ('drv02c', 'i22'):
            offers = args.gate == 'drv02c'
            extra = ('-e', 'drv02aRecovery', 'yes', '-e', 'operation', args.operation) if offers else ()
            instrument('prepare-original-recovery', 'eu.taxido.mobile.DriverOffersRecoveryDeviceTest#prepareLostDecision'
                       if offers else 'eu.taxido.mobile.I22DeviceSuite', 1 if offers else 16, extra)
            phase = 'historical-process-death'
            launch('driver-pending-command')
            before = checked_pending(private('driver-command.v1'))
            context_name = 'drv02a-offer-recovery.json' if offers else 'i22-process-context.json'
            original = json.loads(private(context_name))
            digest = hashlib.sha256(before).hexdigest()
            if original['ciphertextSha256'] != digest:
                raise RuntimeError('Phase A/native ciphertext identity mismatch')
            def mutations():
                return control('/mutation-count')['count'] if offers else control('/transport')['mobileMutations']
            mutation_count = mutations()
            revoked_pid = None
            original_pid = pids()
            if len(original_pid) != 1 or not original_pid[0].isdigit():
                raise RuntimeError('Original recovery process is ambiguous')
            if not offers:
                for permission in ('android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION'):
                    assert_owned_emulator()
                    adb('shell', 'pm', 'revoke', APP, permission)
                wait_until(lambda: subprocess.run(['adb', '-s', args.serial, 'shell', 'test', '-d', '/proc/' + original_pid[0]],
                                                  capture_output=True, timeout=10).returncode == 1,
                           15, 'Permission revoke did not terminate the original PID')
                launch('driver-pending-command')
                revoked_pid = pids()
                if len(revoked_pid) != 1 or revoked_pid == original_pid:
                    raise RuntimeError('Permission-revoke process replacement failed')
                if private('driver-command.v1') != before or mutations() != mutation_count:
                    raise RuntimeError('Permission-revoke bootstrap changed original intent or replayed a mutation')
            previous = kill_process()
            launch('driver-pending-command')
            current = pids()
            if len(current) != 1 or current[0] == previous or private('driver-command.v1') != before or mutations() != mutation_count:
                raise RuntimeError('Recovery bootstrap identity/ciphertext/no-replay invariant failed')
            if subprocess.run(['adb', '-s', args.serial, 'shell', 'test', '-d', '/proc/' + str(original['phaseAPid'])],
                              capture_output=True, timeout=10).returncode != 1:
                raise RuntimeError('Native Phase A PID is still alive')
            host = {'oldPid': int(previous), 'newPid': int(current[0]), 'oldPidConfirmedDead': True,
                    'phaseAPid': original['phaseAPid'], 'phaseAPidConfirmedDead': True, 'ciphertextSha256': digest,
                    'permissionRevokePid': int(revoked_pid[0]) if revoked_pid else None}
            adb('shell', '-T', 'run-as', APP, 'sh', '-c', "'cat > no_backup/recovery-host.json'", data=json.dumps(host).encode())
            # Default instrumentation starts its own fresh Activity/Compose owner, after normal bootstrap was verified.
            instrument('restore-original-recovery', 'eu.taxido.mobile.DriverOffersRecoveryDeviceTest#verifyOriginalReceiptAfterHostProcessDeath'
                       if offers else 'eu.taxido.mobile.LiveActiveRideRecoveryDeviceTest#restoredCompleteAReplayPreservesBAndContactIsolation', 1, extra)
            native = json.loads(private('drv02a-recovery-result.json' if offers else 'i22-device-results.json'))
            if native.get('status') != 'PASS' or native['inspectorPid'] == original['phaseAPid']:
                raise RuntimeError('Native recovery identity/result failed')
            transport = control('/transport')
            if offers and (mutations() != mutation_count or transport['commands'] != [args.operation.lower() + ':200'] or transport['dropped'] != 1):
                raise RuntimeError('Original offer decision was replayed or response loss was not committed')
            results.append(dict(scenario='original-process-recovery', status='PASS', **host,
                                inspectorPid=native['inspectorPid'], originalPid=int(original_pid[0]),
                                ciphertextPreserved=True, bootstrapMutationReplay=False, transport=transport,
                                serverEvidence=control('/evidence')))
        else:
            instrument('notification-ui', 'eu.taxido.mobile.NotificationUiDeviceTest', 1)
            selector = 'eu.taxido.mobile.PushDeviceTest#isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch'
            instrument('permission-tap-expiry-account', selector, 1)
            # Compose's coroutine-test handler cannot attach after Application startup. Only the lifecycle probes attach.
            launch('Ste online')
            instrument('prepare-notification-process', 'eu.taxido.mobile.PushDeviceTest#prepareNotificationForActualProcessDeath',
                       1, ('--no-restart',))
            phase = 'md01-process-death'
            before = {name: private(name) for name in ('push.v1', 'push-open.v1')}
            notifications = adb('shell', 'cmd', 'notification', 'list')
            original = json.loads(private('md01-recovery.json'))
            required = [key for key in notifications.splitlines() if APP.encode() in key and
                        ('|' + original['eventId'] + '|').encode() in key]
            if len(required) != 1:
                raise RuntimeError('Required recovery notifications are not present before process death')
            reads = control('/push/read-count')['count']
            previous = kill_process()
            if original['phaseAPid'] != int(previous):
                raise RuntimeError('Killed PID differs from the completed Phase A assertion owner')
            after_notifications = adb('shell', 'cmd', 'notification', 'list')
            if any(key not in after_notifications.splitlines() for key in required):
                raise RuntimeError('Process termination removed a required system notification')
            tap_notification('MD01 · opakovaný event')
            current = pids()
            if len(current) != 1 or current[0] == previous:
                raise RuntimeError('System PendingIntent did not start a new application PID')
            # Production bootstrap withdraws old offer notifications while session ownership is unverified.
            restored_notifications = adb('shell', 'cmd', 'notification', 'list')
            if any(key in restored_notifications.splitlines() for key in required):
                raise RuntimeError('Bootstrap did not withdraw old offer notifications')
            if reads != control('/push/read-count')['count']:
                raise RuntimeError('Rejected restored notification selected an offer detail')
            control('/push/no-post')
            if any(private(name) != data for name, data in before.items()):
                raise RuntimeError('Restored notification changed context ciphertext or admission ledger')
            host = {'oldPid': int(previous), 'newPid': int(current[0]), 'notificationsPreserved': True,
                    'systemTaps': 1, 'oldNotificationsWithdrawn': True, 'detailReads': reads}
            adb('shell', '-T', 'run-as', APP, 'sh', '-c', "'cat > no_backup/md01-host-recovery.json'",
                data=json.dumps(host).encode())
            instrument('actual-process-recovery', 'eu.taxido.mobile.PushDeviceTest#afterActualProcessDeathContextRemainsBoundToCurrentOwner',
                       1, ('--no-restart', '-e', 'md01Recovery', 'yes'))
            inspector = private('md01-recovered-pid').strip().decode()
            if not inspector.isdigit() or previous == inspector:
                raise RuntimeError('MD01 recovery did not use a new PID')
            # Recovery logs out after checking both files in-process; the open ledger must survive logout too.
            if before['push-open.v1'] != private('push-open.v1'):
                raise RuntimeError('Rejected recovery taps changed the persisted admission ledger')
            results.append({'scenario': 'notification-process-death', 'status': 'PASS', 'oldPid': int(previous), 'newPid': int(current[0]),
                            'inspectorPid': int(inspector),
                            'systemNotificationsPreserved': True})
            workspace_selector = 'eu.taxido.mobile.DriverWorkspaceDeviceTest#'
            focused = ('identicalIntentCannotBeReadmittedAfterAnEpochChange',
                       'anUncertainPresenceCommandBlocksATapAlreadyBeingVerified',
                       'syntheticNotificationTapsKeepEveryActiveRideControlAndDeferAnUnfinishedRead')
            instrument('workspace-regressions-scripted-transport', ','.join(workspace_selector + method for method in focused), 3)
            instrument('recovery-warning-ui', 'eu.taxido.mobile.NavigationRecoveryUiDeviceTest#inconsistentWarningRemainsAfterTheTransientFailureIsCleared', 1)
        if gps_errors:
            phase = 'gps-feed'
            raise RuntimeError('Synthetic emulator GPS feed failed')
        phase = 'privacy-log-scan'
        logs = adb('logcat', '-d').decode('utf-8', errors='replace')
        if browser:
            logs += (manifest.parent / ('full-app-browser.log' if full_app else 'demo01-browser.log')).read_text(encoding='utf-8', errors='replace')
        if any(fixture[k] in logs for k in ('password', 'controlKey')) or re.search(
                r'"(?:accessToken|refreshToken|firebaseInstallationId)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b|'
                r'Synthetic I2[12]|\+4219000000(?:01|21|22)|(?<![\d.])(?:48\.123[45]|17\.123[45])\d*', logs):
            raise RuntimeError('Device privacy log scan failed (content redacted)')
    except (Exception, KeyboardInterrupt) as error:
        errors.append({'phase': phase, 'error': 'Interrupted' if isinstance(error, KeyboardInterrupt) else str(error)})
        if args.gate in ('drv02c', 'i22') and installed_verified:
            diagnostics = {}
            allowed = {'stage', 'session', 'sessionFailure', 'shiftPresent', 'shift', 'gps', 'fresh', 'busy',
                       'pending', 'section', 'active', 'ride', 'contact', 'contactFailure', 'failure', 'online', 'consent', 'profile'}
            for name in ('md02-i22-state.json', 'md02-auth-state.json', 'drv01-click-state.json', 'drv01-wait-state.json'):
                try:
                    assert_owned_emulator()
                    state = json.loads(private(name))
                    diagnostics[name] = {key: value for key, value in state.items() if key in allowed}
                except Exception:
                    pass  # Missing bounded state diagnostics must not mask the original failure.
            try:
                diagnostics['transport'] = control('/transport')
                diagnostics['serverEvidence'] = control('/evidence')
            except Exception:
                pass
            (output / 'device-failure-state.json').write_text(json.dumps(diagnostics, indent=2) + '\n', encoding='utf-8')
    finally:
        if browser and browser.poll() is None:
            try:
                command(['taskkill', '/PID', str(browser.pid), '/T', '/F'], timeout=15) if os.name == 'nt' else browser.terminate()
                browser.wait(timeout=15)
            except Exception as error:
                cleanup_errors.append('Browser shutdown failed: ' + type(error).__name__)
        stop.set()
        if feed:
            feed.join(timeout=15)
        if attempts and not installed_verified and not persistent_userdata:
            for attempt in reversed(attempts):
                package = attempt['package']
                try:
                    assert_owned_emulator()
                    if package_present(package):
                        try:
                            adb('shell', 'am', 'force-stop', package)
                        except Exception as error:
                            cleanup_errors.append('quarantine stop failed for ' + package + ': ' + type(error).__name__)
                        assert_owned_emulator()
                        if adb('uninstall', package).strip() != b'Success' or package_present(package):
                            raise RuntimeError('Uninstall was not confirmed')
                    quarantine[package] = 'ABSENT'
                except (Exception, KeyboardInterrupt) as error:
                    quarantine[package] = 'UNVERIFIED'
                    cleanup_errors.append('CRITICAL: quarantine failed for ' + package + ' (' + type(error).__name__ + '); manual isolation required')
        if cleanup_required:
            try:
                assert_owned_emulator()
                clear_test_app()
            except Exception as error:
                cleanup_errors.append('device app-data cleanup failed: ' + type(error).__name__)
            try:
                assert_owned_emulator()
                adb('shell', 'rm', '-f', '/sdcard/taxido-gate-window.xml')
            except Exception as error:
                cleanup_errors.append('device UI metadata cleanup failed: ' + type(error).__name__)
        for port in reverses:
            try:
                assert_owned_emulator()
                adb('reverse', '--remove', 'tcp:' + str(port))
            except Exception as error:
                cleanup_errors.append('reverse ' + str(port) + ' cleanup failed: ' + type(error).__name__)
        if process:
            fixture_exit, fixture_errors = finish_fixture(process, (lambda: control('/shutdown')) if fixture else None)
            cleanup_errors.extend(fixture_errors)
        if emulator and emulator.poll() is None:
            try:
                assert_owned_emulator()
                adb('emu', 'kill', timeout=15)
                emulator.wait(timeout=30)
            except (Exception, KeyboardInterrupt) as error:
                cleanup_errors.append('Disposable emulator shutdown failed: ' + type(error).__name__)
                try:
                    if emulator.poll() is None:
                        command(['taskkill', '/PID', str(emulator.pid), '/T', '/F'], timeout=15)
                    emulator.wait(timeout=15)
                except Exception as fallback:
                    cleanup_errors.append('CRITICAL: disposable emulator termination failed: ' + type(fallback).__name__)
        if workspace_owned:
            try:
                if (emulator and (emulator.poll() is None or console_owner() is not None)) or workspace.resolve() != output.resolve() / 'private':
                    raise RuntimeError('Workspace ownership or emulator shutdown not confirmed')
                shutil.rmtree(workspace)
            except Exception as error:
                cleanup_errors.append('Private workspace cleanup failed: ' + type(error).__name__)
    result = {'status': 'FAIL' if errors or cleanup_errors else 'PASS',
              'scope': 'FULL_APP_E2E_01' if full_app else 'TARGETED_DIAGNOSTIC' if args.test_class or args.recover_lost_accept else
                       'DRV02C_' + args.operation if args.gate == 'drv02c' else args.gate.upper(),
              'scenarios': results, 'apkSha256': hashes, 'installedApkSha256': installed,
              'installedApkPaths': installed_paths,
              'configurationPreflight': 'PASS' if preflight_passed else 'FAIL', 'fixtureExitCode': fixture_exit,
              'browserExitCode': browser_exit,
              'apiLevel': api_level, 'avd': avd if api_level is not None else None, 'adbSerial': args.serial,
              'installationAttempts': attempts, 'instrumentationRunner': TEST_RUNNER,
              'installedArtifactVerification': 'PASS' if installed_verified else 'FAIL' if attempts else 'NOT_RUN',
              'quarantine': quarantine,
              'errors': errors, 'cleanupErrors': cleanup_errors,
              'screenshots': 'OFF', 'liveFirebase': 'NOT_RUN', 'liveGoogle': 'NOT_RUN'}
    (output / 'results.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    if result['status'] != 'PASS':
        details = [e['phase'] + ': ' + e['error'] for e in errors] + cleanup_errors
        raise RuntimeError('Gate failed: ' + '; '.join(details))
    print(result['scope'] + ' PASS; results: ' + str(output / 'results.json'), flush=True)


def cli():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gate', required=True, choices=('i21', 'md01', 'drv02c', 'i22', 'earn02', 'demo01', 'fullapp'))
    parser.add_argument('--interactive', action='store_true')
    parser.add_argument('--google-navigation', action='store_true')
    parser.add_argument('--persistent-userdata')
    parser.add_argument('--demo-node')
    parser.add_argument('--demo-web')
    parser.add_argument('--operation', choices=('ACCEPT', 'DECLINE'))
    parser.add_argument('--serial', required=True)
    parser.add_argument('--fixture-file', help='Explicit externally owned fresh fixture; caller must shut it down')
    parser.add_argument('--test-class', help='Targeted diagnostic only, never a complete gate')
    parser.add_argument('--recover-lost-accept', action='store_true')
    options = parser.parse_args()
    if (options.gate == 'drv02c') != (options.operation is not None):
        parser.error('Select --operation only with drv02c; it is required for that gate')
    if options.test_class and options.recover_lost_accept:
        parser.error('Select either test-class or recover-lost-accept')
    if options.recover_lost_accept and options.gate != 'i21':
        parser.error('recover-lost-accept requires i21')
    try:
        main(options)
        return 0
    except Exception as error:
        print('GATE FAIL: ' + str(error), flush=True)
        return 1


if __name__ == '__main__':
    raise SystemExit(cli())
