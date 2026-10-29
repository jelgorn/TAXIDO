"""Two dedicated API37 AVDs, two real APKs and an isolated Spring/AD03 fixture. No business seeding."""
import argparse, hashlib, json, pathlib, re, subprocess, threading, time, urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[3]
FOLDER = ROOT / '.cache/cust03/c'
OUT = ROOT / 'docs/design/cust03-evidence'

def main(customer, driver):
    assert customer != driver
    fixture = json.loads((FOLDER / 'device-fixture.json').read_text(encoding='utf-8-sig'))
    assert all(fixture[key].endswith('@example.test') for key in ('email', 'otherEmail', 'customerEmail'))
    def adb(serial, *args, data=None, timeout=300):
        return subprocess.run(['adb', '-s', serial, *args], input=data, capture_output=True, check=True, timeout=timeout).stdout
    def control(path):
        request = urllib.request.Request('http://127.0.0.1:18131' + path, method='POST', headers={'Authorization': 'Bearer ' + fixture['controlKey']})
        with urllib.request.urlopen(request, timeout=25) as response: return json.load(response)
    stop = threading.Event(); driver_process = None; driver_log = None
    endpoints = [(customer, 'customer-android', 'eu.taxido.customer.debug', 'i25-c-fixture.json', 'taxido_cust02_api37'),
                 (driver, 'driver-android', 'eu.taxido.mobile.debug', 'i22-test-fixture.json', 'taxido_cust03_driver_api37')]
    try:
        for serial, project, app, name, avd in endpoints:
            assert adb(serial, 'emu', 'avd', 'name').decode().splitlines()[0].strip() == avd
            assert adb(serial, 'shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
            for args in [('wm', 'density', '320'), ('wm', 'size', '768x1600'), ('settings', 'put', 'system', 'font_scale', '1'),
                         ('settings', 'put', 'system', 'accelerometer_rotation', '0'), ('wm', 'user-rotation', 'lock', '0'),
                         ('settings', 'put', 'secure', 'show_ime_with_hard_keyboard', '1'), ('input', 'keyevent', '82')]: adb(serial, 'shell', *args)
            apk = ROOT / 'mobile' / project / 'app/build/outputs/apk'
            adb(serial, 'install', '-r', str(apk / 'debug/app-debug.apk'))
            adb(serial, 'install', '-r', str(apk / 'androidTest/debug/app-debug-androidTest.apk'))
            adb(serial, 'shell', 'pm', 'clear', app)
            adb(serial, 'shell', 'run-as', app, 'mkdir', '-p', 'no_backup')
            adb(serial, 'shell', '-T', 'run-as', app, 'sh', '-c', "'cat > no_backup/" + name + "'", data=json.dumps(fixture).encode())
            adb(serial, 'logcat', '-c')
        for serial, local, host in [(customer, 18140, 18140), (customer, 18141, 18131), (driver, 18130, 18130), (driver, 18131, 18131)]:
            adb(serial, 'reverse', f'tcp:{local}', f'tcp:{host}')
        def gps():
            while not stop.is_set():
                adb(driver, 'emu', 'geo', 'fix', '17.1235', '48.1235', '0', '10', timeout=10)
                stop.wait(3)
        feed = threading.Thread(target=gps, daemon=True); feed.start()
        driver_log = (FOLDER / 'driver-instrumentation.log').open('wb')
        driver_process = subprocess.Popen(['adb', '-s', driver, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'i25C', 'yes', '-e', 'class',
            'eu.taxido.mobile.CustomerCrossAppDeviceTest', 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner'], stdout=driver_log, stderr=subprocess.STDOUT)
        methods = ['customerCreatesCashAndObservesEveryDriverAndroidTransition', 'completedHistoryAfterHostDeathAndRealCancelAcceptRace']
        for method in methods:
            result = adb(customer, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'i25C', 'yes', '-e', 'class',
                'eu.taxido.customer.CrossAppE2eDeviceTest#' + method, 'eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner', timeout=300)
            (FOLDER / (method + '.log')).write_bytes(result)
            assert b'OK (1 test)' in result and b'FAILURES!!!' not in result, 'Customer I25-C instrumentation failed; private stage diagnostics available'
            print('Customer', method, 'PASS', flush=True)
            if method == methods[0]: adb(customer, 'shell', 'am', 'force-stop', 'eu.taxido.customer.debug')
        driver_process.wait(timeout=180); driver_log.close(); driver_log = None
        raw = (FOLDER / 'driver-instrumentation.log').read_text(encoding='utf-8', errors='replace')
        assert 'OK (1 test)' in raw and 'FAILURES!!!' not in raw, 'Driver I25-C instrumentation failed; private diagnostics available'
        control('/c/assert-final')
        for serial, app, name in [(customer, 'eu.taxido.customer.debug', 'customer'), (driver, 'eu.taxido.mobile.debug', 'driver')]:
            result = json.loads(adb(serial, 'exec-out', 'run-as', app, 'cat', 'no_backup/i25-c-' + name + '-results.json'))
            assert result['status'] == 'PASS'
            logs = adb(serial, 'logcat', '-d').decode('utf-8', errors='replace')
            assert not any(value in logs for value in (*fixture.values(), '+421900000025', '+421900000021', '+421900000022', '48.123456', '17.123456'))
            assert not re.search(r'"(?:accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b', logs)
            result['piiLogScan'] = 'PASS'
            (OUT / ('i25-c-' + name + '-results.json')).write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        hashes = {}
        for project in ('customer-android', 'driver-android'):
            for variant in ('debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk'):
                path = ROOT / 'mobile' / project / 'app/build/outputs/apk' / variant
                hashes[project + '/' + variant] = hashlib.sha256(path.read_bytes()).hexdigest()
        (OUT / 'i25-c-apk-sha256.json').write_text(json.dumps(hashes, indent=2) + '\n', encoding='utf-8')
        print('I25-C Android to Android + Spring/AD03/PostgreSQL PASS', flush=True)
    finally:
        stop.set()
        if driver_process and driver_process.poll() is None:
            adb(driver, 'shell', 'am', 'force-stop', 'eu.taxido.mobile.debug')
            try: driver_process.wait(timeout=10)
            except subprocess.TimeoutExpired: driver_process.terminate()
        if driver_log: driver_log.close()
        for serial, _, app, name, _ in endpoints:
            adb(serial, 'shell', 'run-as', app, 'rm', '-f', 'no_backup/' + name)
        for serial, port in [(customer,18140),(customer,18141),(driver,18130),(driver,18131)]: adb(serial, 'reverse', '--remove', f'tcp:{port}')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('--customer', required=True); parser.add_argument('--driver', required=True)
    args = parser.parse_args(); main(args.customer, args.driver)
