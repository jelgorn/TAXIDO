"""Dedicated API37 DRV-02C render/interaction gates; preserve all historical evidence."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[3]
OUT = ROOT / 'docs/design/drv02c-evidence'
CACHE = ROOT / '.cache/drv02c/device'


def main(serial):
    CACHE.mkdir(parents=True, exist_ok=True)
    def adb(*args):
        return subprocess.run(['adb', '-s', serial, *args], capture_output=True, check=True, timeout=900).stdout
    assert adb('emu', 'avd', 'name').decode().splitlines()[0].strip() == 'taxido_cust03_driver_api37'
    assert adb('shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
    apk = ROOT / 'mobile/driver-android/app/build/outputs/apk'
    apk_hashes = {}
    for path in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']:
        apk_hashes[path] = hashlib.sha256((apk / path).read_bytes()).hexdigest()
        adb('install', '-r', str(apk / path))
    results = []
    def run(label, classes):
        raw = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                  ','.join('eu.taxido.mobile.' + name for name in classes),
                  'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
        text = raw.decode('utf-8', errors='replace')
        (CACHE / (label + '.log')).write_text(text, encoding='utf-8')
        match = re.search(r'OK \((\d+) tests?\)', text)
        assert match and 'FAILURES!!!' not in text and 'INSTRUMENTATION_STATUS_CODE: -3' not in text, label + ' failed; see private log'
        results.append({'gate': label, 'tests': int(match[1]), 'status': 'PASS'})
        print(label, match[1], 'PASS', flush=True)
    try:
        adb('shell', 'wm', 'density', '320')
        adb('shell', 'settings', 'put', 'system', 'font_scale', '1')
        adb('shell', 'input', 'keyevent', '82')
        for size in ['768x1600', '720x1600', '1600x768']:
            adb('shell', 'wm', 'size', size)
            run('navigation-recovery-' + size, ['NavigationRecoveryUiDeviceTest'])
            run('active-ride-' + size, ['ActiveRideUiDeviceTest'])
            adb('shell', 'settings', 'put', 'system', 'font_scale', '2')
            run('native-dialog-font200-' + size, ['ActiveRideLargeFontDeviceTest', 'NavigationRecoveryUiDeviceTest#retryConfirmationUsesRealSystemFontAndAllContentAndControlsScrollTogether'])
            adb('shell', 'settings', 'put', 'system', 'font_scale', '1')
        adb('shell', 'wm', 'size', '768x1600')
        run('shell-security-operations', ['DriverShellUiDeviceTest', 'SecureStorageDeviceTest', 'DriverUiDeviceTest',
            'DriverOffersUiDeviceTest', 'ShiftUiDeviceTest', 'NotificationUiDeviceTest', 'NavigationUiDeviceTest'])
        screenshots = OUT / 'screenshots'
        screenshots.mkdir(exist_ok=True)
        names = adb('shell', 'run-as', 'eu.taxido.mobile.debug', 'ls', 'no_backup').decode().splitlines()
        records = []
        for name in names:
            if not re.fullmatch(r'drv02c-[a-zA-Z0-9._-]+\.png', name):
                continue
            data = adb('exec-out', 'run-as', 'eu.taxido.mobile.debug', 'cat', 'no_backup/' + name)
            (screenshots / name).write_bytes(data)
            records.append({'file': 'screenshots/' + name, 'sha256': hashlib.sha256(data).hexdigest()})
        (OUT / 'screenshots.json').write_text(json.dumps(records, indent=2) + '\n', encoding='utf-8')
        (OUT / 'device-results.json').write_text(json.dumps({'status': 'PASS', 'api': 37, 'gates': results,
            'totalTests': sum(item['tests'] for item in results), 'screenshots': len(records),
            'apkSha256': apk_hashes, 'physicalTalkBack': 'NOT_RUN', 'physicalOem': 'NOT_RUN', 'liveGoogle': 'BLOCKED'}, indent=2) + '\n', encoding='utf-8')
    finally:
        adb('shell', 'wm', 'size', '768x1600')
        adb('shell', 'settings', 'put', 'system', 'font_scale', '1')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    main(parser.parse_args().serial)
