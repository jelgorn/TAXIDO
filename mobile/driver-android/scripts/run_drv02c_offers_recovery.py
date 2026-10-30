"""Actual pending ACCEPT/DECLINE process death using the unchanged isolated I21 backend fixture."""
import argparse
import hashlib
import json
import os
import pathlib
import re
import subprocess
import threading
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[3]
OUT = ROOT / 'docs/design/drv02c-evidence'
APP = 'eu.taxido.mobile.debug'


def main(serial, operation):
    cache = ROOT / '.cache/drv02c' / ('recovery-' + operation.lower())
    cache.mkdir(parents=True, exist_ok=True)
    manifest = ROOT / '.cache/i21/device-fixture.json'
    assert not manifest.exists(), 'An existing I21 fixture must not be overwritten'
    def adb(*args, data=None):
        return subprocess.run(['adb', '-s', serial, *args], input=data, capture_output=True, check=True, timeout=120).stdout
    assert adb('emu', 'avd', 'name').decode().splitlines()[0].strip() == 'taxido_cust03_driver_api37'
    assert adb('shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
    env = dict(os.environ, TAXIDO_D1_TECH='yes', TAXIDO_I21_DEVICE_FIXTURE='yes',
               JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\\Android')
    classpath = 'target/test-classes;target/classes;' + (ROOT / 'backend/target/drv02c-classpath.txt').read_text(encoding='utf-8').strip()
    stop = threading.Event()
    fixture = None
    passed = False
    def control(path):
        request = urllib.request.Request('http://127.0.0.1:18131' + path, method='POST',
                                         headers={'Authorization': 'Bearer ' + fixture['controlKey']})
        with urllib.request.urlopen(request, timeout=40) as response:
            return json.load(response)
    def instrument(method):
        raw = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'drv02aRecovery', 'yes', '-e', 'operation', operation,
                  '-e', 'class', 'eu.taxido.mobile.DriverOffersRecoveryDeviceTest#' + method,
                  APP + '.test/androidx.test.runner.AndroidJUnitRunner')
        (cache / (method + '.log')).write_bytes(raw)
        assert b'OK (1 test)' in raw and b'FAILURES!!!' not in raw and b'INSTRUMENTATION_STATUS_CODE: -3' not in raw, 'Recovery instrumentation failed; inspect private log'
    def launch_pending():
        adb('shell', 'am', 'start', '-W', '-n', APP + '/eu.taxido.mobile.app.MainActivity')
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            adb('shell', 'uiautomator', 'dump', '/sdcard/taxido-drv02a-window.xml')
            tree = adb('shell', 'cat', '/sdcard/taxido-drv02a-window.xml').decode('utf-8')
            if 'Výsledok príkazu nie je potvrdený' in tree:
                return
        raise AssertionError('Normal process bootstrap did not show the original pending command')
    with (cache / 'fixture.log').open('wb') as log:
        process = subprocess.Popen([str(pathlib.Path(env['JAVA_HOME']) / 'bin/java.exe'), '-cp', classpath,
                                    'eu.taxido.backend.AndroidDriverDeviceFixture'], cwd=ROOT / 'backend', env=env,
                                   stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            deadline = time.monotonic() + 90
            while not manifest.exists():
                assert process.poll() is None and time.monotonic() < deadline, 'Isolated I21 fixture did not start'
                time.sleep(.25)
            fixture = json.loads(manifest.read_text(encoding='utf-8'))
            assert all(fixture[key].endswith('@example.test') for key in ('email', 'otherEmail'))
            for path in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']:
                adb('install', '-r', str(ROOT / 'mobile/driver-android/app/build/outputs/apk' / path))
            adb('shell', 'pm', 'clear', APP)
            adb('shell', 'run-as', APP, 'mkdir', '-p', 'no_backup')
            adb('shell', '-T', 'run-as', APP, 'sh', '-c', "'cat > no_backup/i22-test-fixture.json'",
                data=json.dumps(fixture).encode())
            adb('shell', 'wm', 'density', '320'); adb('shell', 'wm', 'size', '768x1600')
            adb('shell', 'settings', 'put', 'system', 'font_scale', '1')
            adb('shell', 'input', 'keyevent', '82')
            for port in [18130, 18131]:
                adb('reverse', f'tcp:{port}', f'tcp:{port}')
            adb('logcat', '-c')
            def gps():
                while not stop.is_set():
                    adb('emu', 'geo', 'fix', '17.1235', '48.1235', '0', '10')
                    stop.wait(3)
            threading.Thread(target=gps, daemon=True).start()
            instrument('prepareLostDecision')
            launch_pending()
            before = adb('exec-out', 'run-as', APP, 'cat', 'no_backup/driver-command.v1')
            before_pid = adb('shell', 'pidof', APP).strip()
            mutations = control('/mutation-count')['count']
            adb('shell', 'am', 'force-stop', APP)
            launch_pending()
            after_pid = adb('shell', 'pidof', APP).strip()
            after = adb('exec-out', 'run-as', APP, 'cat', 'no_backup/driver-command.v1')
            assert before_pid and after_pid and before_pid != after_pid
            assert before == after and mutations == control('/mutation-count')['count']
            # The normal bootstrap proof is complete. Instrumentation must own a single new Activity,
            # rather than adding a second Compose tree over the host-launched Activity.
            adb('shell', 'am', 'force-stop', APP)
            instrument('verifyOriginalReceiptAfterHostProcessDeath')
            assert mutations == control('/mutation-count')['count'], 'Reconciliation replayed a business mutation'
            result = json.loads(adb('exec-out', 'run-as', APP, 'cat', 'no_backup/drv02a-recovery-result.json'))
            logs = adb('logcat', '-d').decode('utf-8', errors='replace')
            assert not any(str(value) in logs for value in (*fixture.values(), '+421900000001', 'Synthetic I21'))
            assert not re.search(r'"(?:accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b|48\.1235|17\.1235|48\.123456|17\.123456', logs)
            result.update(processReplaced=True, ciphertextPreserved=True, bootstrapMutationReplay=False,
                          reconciliationMutationReplay=False, piiLogScan='PASS',
                          ciphertextSha256=hashlib.sha256(before).hexdigest(), instrumentationTests=2)
            result['apkSha256'] = {path: hashlib.sha256((ROOT / 'mobile/driver-android/app/build/outputs/apk' / path).read_bytes()).hexdigest()
                                   for path in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']}
            (OUT / ('process-death-' + operation.lower() + '.json')).write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
            passed = True
            print(operation, 'native process death + read-only original receipt PASS', flush=True)
        finally:
            stop.set()
            if fixture:
                control('/shutdown')
            process.wait(timeout=40)
            if passed:
                server = json.loads((ROOT / '.cache/i21/real-device-server-results.json').read_text(encoding='utf-8'))
                (OUT / ('process-death-' + operation.lower() + '-server-results.json')).write_text(json.dumps(server, indent=2) + '\n', encoding='utf-8')
            for port in [18130, 18131]:
                adb('reverse', '--remove', f'tcp:{port}')
            adb('shell', 'run-as', APP, 'rm', '-f', 'no_backup/i22-test-fixture.json',
                'no_backup/drv02a-offer-recovery.json', 'no_backup/drv02a-recovery-result.json')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    parser.add_argument('--operation', required=True, choices=['ACCEPT', 'DECLINE'])
    args = parser.parse_args()
    main(args.serial, args.operation)
