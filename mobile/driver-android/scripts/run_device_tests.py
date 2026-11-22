"""Validate the single production Driver UI on an isolated Android emulator."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[3]
CACHE = ROOT / '.cache/driver-android/device'
PACKAGE = 'eu.taxido.mobile.debug'
UI_CLASSES = [
    'DriverScreenDeviceTest', 'DriverWorkspaceDeviceTest', 'DriverBindingDeviceTest', 'DriverEntryDeviceTest',
    'DriverComponentsDeviceTest', 'DriverShellUiDeviceTest', 'DriverUiDeviceTest', 'DriverOffersUiDeviceTest',
    'ActiveRideUiDeviceTest', 'LoginUiDeviceTest', 'NavigationRecoveryUiDeviceTest', 'NavigationUiDeviceTest',
    'RideSharingUiDeviceTest', 'ShiftUiDeviceTest', 'NotificationUiDeviceTest', 'SecureStorageDeviceTest',
]


def main(serial, capture_screenshots=False):
    assert serial.startswith('emulator-'), 'Use an isolated emulator, not a personal device'
    CACHE.mkdir(parents=True, exist_ok=True)

    def adb(*args):
        return subprocess.run(['adb', '-s', serial, *args], capture_output=True, check=True, timeout=900).stdout

    def run(label, classes):
        capture = ('-e', 'captureScreenshots', str(capture_screenshots).lower())
        raw = adb('shell', 'am', 'instrument', '-w', '-r', *capture, '-e', 'class',
                  ','.join('eu.taxido.mobile.' + name for name in classes),
                  PACKAGE + '.test/androidx.test.runner.AndroidJUnitRunner')
        (CACHE / (label + '.log')).write_bytes(raw)
        result = raw.decode('utf-8', errors='replace')
        match = re.search(r'OK \(([1-9][0-9]*) tests?\)', result)
        assert match and not re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[1234]\b', result), label + ' failed or skipped; see local log'
        print(label, match[1], 'PASS', flush=True)
        return {'gate': label, 'tests': int(match[1]), 'status': 'PASS'}

    apk_root = ROOT / 'mobile/driver-android/app/build/outputs/apk'
    hashes = {}
    for path in ['debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk']:
        apk = apk_root / path
        hashes[path] = hashlib.sha256(apk.read_bytes()).hexdigest()
        adb('install', '-r', '-t', str(apk))
    original_font = adb('shell', 'settings', 'get', 'system', 'font_scale').decode().strip()
    size = adb('shell', 'wm', 'size').decode()
    original_size = re.search(r'Override size: (\d+x\d+)', size)
    results = []
    try:
        adb('shell', 'settings', 'put', 'system', 'font_scale', '1')
        results.append(run('ui', UI_CLASSES))
        adb('shell', 'settings', 'put', 'system', 'font_scale', '2')
        adb('shell', 'am', 'force-stop', PACKAGE)
        results.append(run('font200', ['DriverFontScaleDeviceTest',
            'NavigationRecoveryUiDeviceTest#retryConfirmationUsesRealSystemFontAndAllContentAndControlsScrollTogether']))
        adb('shell', 'wm', 'size', '1600x768')
        results.append(run('landscape-font200', ['DriverLandscapeDeviceTest']))
        if capture_screenshots:
            images = CACHE / 'screenshots'
            images.mkdir(exist_ok=True)
            for name in adb('shell', 'run-as', PACKAGE, 'ls', 'no_backup').decode().splitlines():
                if re.fullmatch(r'(?:driver-ui-|drv02c-)[a-zA-Z0-9._-]+\.png', name):
                    (images / name.removeprefix('driver-ui-')).write_bytes(adb('exec-out', 'run-as', PACKAGE, 'cat', 'no_backup/' + name))
        (CACHE / 'results.json').write_text(json.dumps({'gates': results, 'apkSha256': hashes,
            'realAndroidBackendE2e': 'NOT_RUN', 'physicalGps': 'NOT_RUN', 'realFcm': 'NOT_RUN',
            'liveGoogleNavigation': 'NOT_RUN'}, indent=2) + '\n', encoding='utf-8')
    finally:
        adb('shell', 'wm', 'size', original_size[1] if original_size else 'reset')
        adb('shell', 'settings', 'put', 'system', 'font_scale', original_font)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    parser.add_argument('--capture-screenshots', action='store_true')
    args = parser.parse_args()
    main(args.serial, args.capture_screenshots)
