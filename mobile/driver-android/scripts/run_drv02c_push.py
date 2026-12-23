"""Original MD01 notification tap/account/process recovery with isolated push provider; no Firebase calls."""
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
APP = 'eu.taxido.mobile.debug'
OUT = ROOT / 'docs/design/drv02c-evidence'


def main(serial):
    cache = ROOT / '.cache/drv02c/push'
    cache.mkdir(parents=True, exist_ok=True)
    OUT.mkdir(parents=True, exist_ok=True)
    manifest = ROOT / '.cache/md01/device-fixture.json'
    assert not manifest.exists(), 'An existing MD01 fixture must not be overwritten'
    def adb(*args, data=None):
        return subprocess.run(['adb', '-s', serial, *args], input=data, capture_output=True, check=True, timeout=300).stdout
    assert adb('emu', 'avd', 'name').decode().splitlines()[0].strip() == 'taxido_cust03_driver_api37'
    assert adb('shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
    env = dict(os.environ, TAXIDO_D1_TECH='yes', TAXIDO_MD01_DEVICE_FIXTURE='yes',
               JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\\Android')
    dependencies = (ROOT / 'backend/target/drv02c-classpath.txt').read_text(encoding='utf-8').strip()
    assert all(pathlib.Path(p).is_file() for p in dependencies.split(';')), 'Regenerate the local fixture classpath'
    classpath = 'target/test-classes;target/classes;' + dependencies
    fixture = None
    stop = threading.Event()
    passed = False
    def control(path):
        request = urllib.request.Request('http://127.0.0.1:18131' + path, method='POST',
                                         headers={'Authorization': 'Bearer ' + fixture['controlKey']})
        with urllib.request.urlopen(request, timeout=40) as response:
            return json.load(response)
    def instrument(label, classes, expected, extra=()):
        raw = adb('shell', 'am', 'instrument', '-w', '-r', *extra, '-e', 'class', classes,
                  APP + '.test/androidx.test.runner.AndroidJUnitRunner')
        (cache / (label + '.log')).write_bytes(raw)
        assert f'OK ({expected} test'.encode() in raw and b'FAILURES!!!' not in raw and b'INSTRUMENTATION_STATUS_CODE: -3' not in raw, label + ' failed; private sanitized stage log available'
        print(label, expected, 'PASS', flush=True)
    with (cache / 'fixture.log').open('wb') as log:
        process = subprocess.Popen([str(pathlib.Path(env['JAVA_HOME']) / 'bin/java.exe'), '-cp', classpath,
                                    'eu.taxido.backend.AndroidPushDeviceFixture'], cwd=ROOT / 'backend', env=env,
                                   stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            deadline = time.monotonic() + 90
            while not manifest.exists():
                assert process.poll() is None and time.monotonic() < deadline, 'Isolated MD01 startup failed'
                time.sleep(.25)
            fixture = json.loads(manifest.read_text())
            assert all(fixture[key].endswith('@example.test') for key in ('email', 'otherEmail'))
            for path in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']:
                adb('install', '-r', str(ROOT / 'mobile/driver-android/app/build/outputs/apk' / path))
            adb('shell', 'pm', 'clear', APP)
            adb('shell', 'run-as', APP, 'mkdir', '-p', 'no_backup')
            adb('shell', '-T', 'run-as', APP, 'sh', '-c', "'cat > no_backup/md01-test-fixture.json'", data=json.dumps(fixture).encode())
            adb('shell', 'wm', 'density', '320')
            adb('shell', 'wm', 'size', '768x1600')
            adb('shell', 'settings', 'put', 'system', 'font_scale', '1')
            adb('shell', 'input', 'keyevent', '82')
            for port in [18130, 18131]:
                adb('reverse', f'tcp:{port}', f'tcp:{port}')
            adb('logcat', '-c')
            def gps():
                while not stop.is_set():
                    adb('emu', 'geo', 'fix', '17.1235', '48.1235', '0', '10')
                    stop.wait(3)
            feed = threading.Thread(target=gps, daemon=True)
            feed.start()
            instrument('push-tap', 'eu.taxido.mobile.PushDeviceTest#isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch', 1)
            result = json.loads(adb('exec-out', 'run-as', APP, 'cat', 'no_backup/md01-device-results.json'))
            def launch_ready():
                adb('shell', 'am', 'start', '-W', '-n', APP + '/eu.taxido.mobile.app.MainActivity')
                deadline = time.monotonic() + 30
                while time.monotonic() < deadline:
                    adb('shell', 'uiautomator', 'dump', '/sdcard/taxido-drv02c-push-window.xml')
                    tree = adb('shell', 'cat', '/sdcard/taxido-drv02c-push-window.xml').decode('utf-8')
                    if 'DRIVER \u00b7' in tree:
                        return
                raise AssertionError('Push recovery bootstrap did not authenticate')
            launch_ready()
            before = adb('exec-out', 'run-as', APP, 'cat', 'no_backup/push.v1')
            before_pid = adb('shell', 'pidof', APP).strip()
            adb('shell', 'am', 'force-stop', APP)
            launch_ready()
            after_pid = adb('shell', 'pidof', APP).strip()
            assert before_pid and after_pid and before_pid != after_pid
            assert before == adb('exec-out', 'run-as', APP, 'cat', 'no_backup/push.v1')
            control('/push/no-post')
            adb('shell', 'am', 'force-stop', APP)
            instrument('push-process-death', 'eu.taxido.mobile.PushDeviceTest#afterActualProcessDeathContextRemainsBoundToCurrentOwner', 1,
                       ('-e', 'md01Recovery', 'yes'))
            result.update(processReplaced=True, ciphertextPreserved=True, bootstrapMutationReplay=False, tests=2,
                          realFirebase='NOT_RUN', provider='isolated local stub')
            logs = adb('logcat', '-d').decode(errors='replace')
            assert not any(str(value) in logs for value in (*fixture.values(), 'Synthetic I22A', 'Synthetic I22B', '+421900000021', '+421900000022'))
            assert not re.search(r'"(?:accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b|48\.1234|48\.1235|17\.1234|17\.1235', logs)
            result.update(status='PASS', piiLogScan='PASS')
            result['apkSha256'] = {p: hashlib.sha256((ROOT / 'mobile/driver-android/app/build/outputs/apk' / p).read_bytes()).hexdigest()
                                   for p in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']}
            (OUT / 'push-device-results.json').write_text(json.dumps(result, indent=2) + '\n')
            passed = True
        finally:
            stop.set()
            if fixture:
                control('/shutdown')
            else:
                process.terminate()
            process.wait(timeout=45)
            if passed:
                result = json.loads((ROOT / '.cache/md01/server-results.json').read_text())
                (OUT / 'push-server-results.json').write_text(json.dumps(result, indent=2) + '\n')
            if fixture:
                for port in [18130, 18131]:
                    adb('reverse', '--remove', f'tcp:{port}')
                adb('shell', 'run-as', APP, 'rm', '-f', 'no_backup/md01-test-fixture.json')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    main(parser.parse_args().serial)
