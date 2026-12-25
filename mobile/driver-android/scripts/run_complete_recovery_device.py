"""Driver-only COMPLETE recovery on one disposable API 37 AVD against the isolated AndroidCrossAppFixture.

The fixture must run with TAXIDO_STATE_RECOVERY_SERIES=yes (no DEMO flags) and is restarted for every run.
It books each ride through the public Customer API; its relay alone injects the COMPLETE faults:
a committed COMPLETE whose reply is lost, and a COMPLETE request that never reaches Spring.
A lost reply must close by itself; an undelivered request is retried explicitly, the last one after process death.
"""
import argparse, hashlib, json, pathlib, re, subprocess, threading, time, urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[3]
FOLDER = ROOT / '.cache/demo-13-i/c'
PACKAGE = 'eu.taxido.mobile.debug'
SUITE = 'eu.taxido.mobile.RecoverySeriesDeviceTest'


def main(serial, avd, apk_root, rides, out):
    assert 1 <= rides <= 9
    fixture = json.loads((FOLDER / 'device-fixture.json').read_text(encoding='utf-8-sig'))
    assert all(fixture[key].endswith('@example.test') for key in ('email', 'otherEmail', 'customerEmail'))
    out.mkdir(parents=True, exist_ok=True)

    def adb(*args, data=None, timeout=300):
        return subprocess.run(['adb', '-s', serial, *args], input=data, capture_output=True, check=True, timeout=timeout).stdout

    def control(path):
        request = urllib.request.Request('http://127.0.0.1:18131' + path, method='POST',
                                         headers={'Authorization': 'Bearer ' + fixture['controlKey']})
        with urllib.request.urlopen(request, timeout=25) as response:
            return json.load(response)

    def private(name):
        try:
            data = adb('exec-out', 'run-as', PACKAGE, 'cat', 'no_backup/' + name, timeout=30)
        except subprocess.CalledProcessError:
            return None
        return data if data.lstrip().startswith(b'{') else None

    def keep_progress(tag):
        listing = adb('shell', 'run-as', PACKAGE, 'ls', 'no_backup').decode()
        for name in re.findall(r'series-progress-\d+\.json', listing):
            data = private(name)
            if data: (out / f'{tag}-{name}').write_bytes(data)

    def instrument(method, log):
        result = subprocess.run(['adb', '-s', serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'i25C', 'yes',
                                 '-e', 'taxido.capture', 'false', '-e', 'taxidoCompleteRecovery', str(rides),
                                 '-e', 'class', f'{SUITE}#{method}', PACKAGE + '.test/androidx.test.runner.AndroidJUnitRunner'],
                                capture_output=True, timeout=3600).stdout
        (out / log).write_bytes(result)
        keep_progress(method)
        return b'OK (1 test)' in result and b'FAILURES!!!' not in result

    stop = threading.Event()
    settings, mock_mode, provider = {}, None, False
    try:
        assert adb('emu', 'avd', 'name').decode().splitlines()[0].strip() == avd
        assert adb('shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
        settings = {key: adb('shell', *args).decode().strip() for key, args in {
            'size': ('wm', 'size'), 'density': ('wm', 'density'), 'font_scale': ('settings', 'get', 'system', 'font_scale'),
            'rotation_mode': ('wm', 'user-rotation')}.items()}
        for args in [('wm', 'density', '320'), ('wm', 'size', '768x1600'), ('settings', 'put', 'system', 'font_scale', '1'),
                     ('wm', 'user-rotation', 'lock', '0'), ('input', 'keyevent', '82')]:
            adb('shell', *args)
        for variant in ('debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk'):
            adb('install', '-r', str(apk_root / variant))
        for package, variant in [(PACKAGE, 'debug/app-debug.apk'), (PACKAGE + '.test', 'androidTest/debug/app-debug-androidTest.apk')]:
            installed = adb('shell', 'pm', 'path', package).decode().strip().removeprefix('package:')
            assert adb('shell', 'sha256sum', installed).decode().split()[0] == hashlib.sha256((apk_root / variant).read_bytes()).hexdigest()
        adb('shell', 'pm', 'clear', PACKAGE)
        adb('shell', 'run-as', PACKAGE, 'mkdir', '-p', 'no_backup')
        adb('shell', '-T', 'run-as', PACKAGE, 'sh', '-c', "'cat > no_backup/i22-test-fixture.json'", data=json.dumps(fixture).encode())
        adb('logcat', '-c')
        for port in (18130, 18131):
            adb('reverse', f'tcp:{port}', f'tcp:{port}')
        mode = adb('shell', 'appops', 'get', 'com.android.shell', 'android:mock_location').decode()
        match = re.search(r'^MOCK_LOCATION: (allow|deny|ignore|default|foreground)(?:[;\s]|$)', mode, re.M)
        assert match or mode.startswith('No operations.')
        mock_mode = match.group(1) if match else 'default'
        adb('shell', 'appops', 'set', 'com.android.shell', 'android:mock_location', 'allow')
        adb('shell', 'cmd', 'location', 'providers', 'add-test-provider', 'gps', '--requiresSatellite')
        provider = True
        adb('shell', 'cmd', 'location', 'providers', 'set-test-provider-enabled', 'gps', 'true')

        def gps():
            # Same synthetic feed as the paired runner; HOLD stops the samples.
            while not stop.is_set():
                try:
                    if control('/c/gps/feed')['feed'] == 'BASE':
                        adb('shell', 'cmd', 'location', 'providers', 'set-test-provider-location', 'gps',
                            '--location', '48.1235,17.1235', '--accuracy', '10', timeout=10)
                except Exception:
                    pass
                stop.wait(3)
        feed = threading.Thread(target=gps, daemon=True); feed.start()

        started = time.monotonic()
        first = instrument('retriesUnknownCompleteOutcomesInOneProcess', 'complete-recovery-first.log')
        print('Driver first process', 'PASS' if first else 'FAIL', flush=True)
        replacement = private('complete-recovery-replacement.json')
        if not replacement:
            print('The first process did not reach the process replacement; see complete-recovery-first.log', flush=True)
            return 1
        adb('shell', 'am', 'force-stop', PACKAGE)
        print('Driver process replaced with a stored COMPLETE, previous pid', json.loads(replacement)['pid'], flush=True)
        second = instrument('retriesStoredCompleteAfterProcessDeathAndReturnsOnline', 'complete-recovery-second.log')
        print('Driver restored process', 'PASS' if second else 'FAIL', flush=True)
        total = rides + 2
        undelivered = sum(1 for ride in range(1, rides + 1) if ride % 4 == 0)
        lost = rides - undelivered
        dropped = undelivered + 1  # plus the request left stored across the process replacement
        final = control(f'/c/series/focused-final/{total}/{lost}/{dropped}')
        logs = adb('logcat', '-d').decode('utf-8', errors='replace')
        assert not any(value in logs for value in fixture.values())
        assert not re.search(r'"(?:accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b', logs)
        summary = {'status': 'PASS' if first and second else 'FAIL', 'rides': total, 'lostCompleteReplies': lost,
                   'droppedCompleteRequests': dropped, 'serverInvariants': final, 'piiLogScan': 'PASS',
                   'minutes': round((time.monotonic() - started) / 60, 1),
                   'apkSha256': {v: hashlib.sha256((apk_root / v).read_bytes()).hexdigest()
                                 for v in ('debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk')}}
        (out / 'complete-recovery-summary.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
        print('COMPLETE recovery', summary['status'], flush=True)
        return 0 if summary['status'] == 'PASS' else 1
    finally:
        stop.set()
        try: adb('shell', 'am', 'force-stop', PACKAGE)
        except Exception: pass
        if mock_mode is not None:
            try:
                if provider: adb('shell', 'cmd', 'location', 'providers', 'remove-test-provider', 'gps')
            finally:
                adb('shell', 'appops', 'set', 'com.android.shell', 'android:mock_location', mock_mode)
        try: adb('shell', 'run-as', PACKAGE, 'rm', '-f', 'no_backup/i22-test-fixture.json')
        except Exception: pass
        for port in (18130, 18131):
            try: adb('reverse', '--remove', f'tcp:{port}')
            except Exception: pass
        if settings:
            adb('shell', 'wm', 'user-rotation', *settings['rotation_mode'].split())
            for key in ('size', 'density'):
                match = re.search(r'Override (?:size|density): (\S+)', settings[key])
                adb('shell', 'wm', key, match.group(1) if match else 'reset')
            if settings['font_scale'] == 'null': adb('shell', 'settings', 'delete', 'system', 'font_scale')
            else: adb('shell', 'settings', 'put', 'system', 'font_scale', settings['font_scale'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    parser.add_argument('--avd', required=True)
    parser.add_argument('--rides', type=int, default=7, help='Lost COMPLETE outcomes resolved in the first process (1..9)')
    parser.add_argument('--apk-root', type=pathlib.Path, default=ROOT / 'mobile/driver-android/app/build/outputs/apk')
    parser.add_argument('--output-directory', type=pathlib.Path, default=ROOT / '.cache/complete-recovery')
    parser.add_argument('--disposable-emulator', action='store_true', help='Required: clears the Driver app data')
    args = parser.parse_args(); assert args.disposable_emulator
    raise SystemExit(main(args.serial, args.avd, args.apk_root, args.rides, args.output_directory))
