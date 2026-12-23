"""I25-B and A regression production Activity/Keystore + real Spring gate. Isolated synthetic fixture, stdin secrets only."""
import argparse, json, pathlib, re, subprocess
ROOT = pathlib.Path(__file__).resolve().parents[3]
APP = 'eu.taxido.customer.debug'

def main(serial):
    folder = ROOT / '.cache/cust03/a'
    fixture = json.loads((folder / 'device-fixture.json').read_text(encoding='utf-8-sig'))
    assert fixture['email'].endswith('@example.test') and fixture['otherEmail'].endswith('@example.test')
    def adb(*args, data=None):
        return subprocess.run(['adb', '-s', serial, *args], input=data, capture_output=True, check=True, timeout=300).stdout
    assert adb('emu', 'avd', 'name').decode().splitlines()[0].strip() == 'taxido_cust02_api37'
    assert adb('shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
    adb('shell', 'wm', 'density', '320')
    adb('shell', 'wm', 'size', '768x1600')
    adb('shell', 'settings', 'put', 'system', 'font_scale', '1')
    adb('shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0')
    adb('shell', 'wm', 'user-rotation', 'lock', '0')
    apk = ROOT / 'mobile/customer-android/app/build/outputs/apk'
    adb('install', '-r', str(apk / 'debug/app-debug.apk'))
    adb('install', '-r', str(apk / 'androidTest/debug/app-debug-androidTest.apk'))
    adb('shell', 'pm', 'clear', APP)
    adb('shell', 'run-as', APP, 'mkdir', '-p', 'no_backup')
    adb('shell', '-T', 'run-as', APP, 'sh', '-c', "'cat > no_backup/i25-a-fixture.json'", data=json.dumps(fixture).encode())
    adb('shell', 'settings', 'put', 'secure', 'show_ime_with_hard_keyboard', '1')
    adb('shell', 'input', 'keyevent', '82')
    for port in (18140, 18141): adb('reverse', f'tcp:{port}', f'tcp:{port}')
    adb('logcat', '-c')
    try:
        for cls, method in [('BookingCreateE2eDeviceTest', 'createLostResponseAccountIsolationAndPrepareProcessDeath'), ('BookingCreateE2eDeviceTest', 'afterHostDeathReadOnlyRecoveryAndExplicitOriginalReplay'), ('RideE2eDeviceTest', 'multipleActiveBookingsCommittedCancelLossAndHistory'), ('RideE2eDeviceTest', 'historyAfterProcessDeathAndQuoteExpiresBeforeConfirmation')]:
            raw = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'i25A', 'yes', '-e', 'class',
                      'eu.taxido.customer.' + cls + '#' + method, APP + '.test/androidx.test.runner.AndroidJUnitRunner')
            text = raw.decode('utf-8', errors='replace')
            (folder / (method + '.log')).write_text(text, encoding='utf-8')
            assert 'OK (1 test)' in text and 'FAILURES!!!' not in text, text[-4000:]
            print(method, 'PASS', flush=True)
            if method.startswith('create') or method.startswith('multiple'): adb('shell', 'am', 'force-stop', APP)
        result = json.loads(adb('exec-out', 'run-as', APP, 'cat', 'no_backup/i25-b-device-results.json'))
        logs = adb('logcat', '-d').decode('utf-8', errors='replace')
        assert not any(value in logs for value in (*fixture.values(), '+421900000025', 'Žofia', 'Testová'))
        assert not re.search(r'"(?:accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b', logs)
        result['piiLogScan'] = 'PASS'
        (ROOT / 'docs/design/cust03-evidence').mkdir(parents=True, exist_ok=True)
        (ROOT / 'docs/design/cust03-evidence/i25-b-e2e-results.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        print('I25-B real Android/Spring/PostgreSQL gate PASS', flush=True)
    finally:
        adb('shell', 'run-as', APP, 'rm', '-f', 'no_backup/i25-a-fixture.json')
        for port in (18140, 18141): adb('reverse', '--remove', f'tcp:{port}')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('--serial', required=True)
    main(parser.parse_args().serial)
