"""Two dedicated API37 AVDs, two real APKs and an isolated Spring/AD03 fixture. No business seeding."""
import argparse, hashlib, json, os, pathlib, re, subprocess, threading, time, urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[3]
FOLDER = ROOT / '.cache/demo-13-i/c'
OUT = ROOT / '.cache/demo-13-i/results'

def main(customer, driver, customer_avd, driver_avd, customer_apk_root, driver_apk_root, tracking=False, history=False, earnings=False, detail=False, routes=False, termination=False, push=False, recovery=False, offer_exit=None, gps_outage=False, series=False):
    assert customer != driver
    fixture = json.loads((FOLDER / 'device-fixture.json').read_text(encoding='utf-8-sig'))
    assert all(fixture[key].endswith('@example.test') for key in ('email', 'otherEmail', 'customerEmail'))
    def adb(serial, *args, data=None, timeout=300):
        return subprocess.run(['adb', '-s', serial, *args], input=data, capture_output=True, check=True, timeout=timeout).stdout
    def control(path):
        request = urllib.request.Request('http://127.0.0.1:18131' + path, method='POST', headers={'Authorization': 'Bearer ' + fixture['controlKey']})
        with urllib.request.urlopen(request, timeout=25) as response: return json.load(response)
    stop = threading.Event(); driver_process = None; driver_log = None
    OUT.mkdir(parents=True, exist_ok=True)
    endpoints = [(customer, 'customer-android', 'eu.taxido.customer.debug', 'i25-c-fixture.json', customer_avd),
                 (driver, 'driver-android', 'eu.taxido.mobile.debug', 'i22-test-fixture.json', driver_avd)]
    apk_roots = {'customer-android': customer_apk_root, 'driver-android': driver_apk_root}
    settings = {}
    mock_location_mode = None
    mock_provider = False
    try:
        for serial, project, app, name, avd in endpoints:
            assert adb(serial, 'emu', 'avd', 'name').decode().splitlines()[0].strip() == avd
            assert adb(serial, 'shell', 'getprop', 'ro.build.version.sdk').decode().strip() == '37'
            settings[serial] = {key: adb(serial, 'shell', *args).decode().strip() for key, args in {
                'size': ('wm', 'size'), 'density': ('wm', 'density'), 'font_scale': ('settings', 'get', 'system', 'font_scale'),
                'accelerometer_rotation': ('settings', 'get', 'system', 'accelerometer_rotation'),
                'user_rotation': ('settings', 'get', 'system', 'user_rotation'),
                'rotation_mode': ('wm', 'user-rotation'),
                'show_ime_with_hard_keyboard': ('settings', 'get', 'secure', 'show_ime_with_hard_keyboard')}.items()}
            for args in [('wm', 'density', '320'), ('wm', 'size', '768x1600'), ('settings', 'put', 'system', 'font_scale', '1'),
                         ('settings', 'put', 'system', 'accelerometer_rotation', '0'), ('wm', 'user-rotation', 'lock', '0'),
                         ('settings', 'put', 'secure', 'show_ime_with_hard_keyboard', '1'), ('input', 'keyevent', '82')]: adb(serial, 'shell', *args)
            apk = apk_roots[project]
            adb(serial, 'install', '-r', str(apk / 'debug/app-debug.apk'))
            adb(serial, 'install', '-r', str(apk / 'androidTest/debug/app-debug-androidTest.apk'))
            for package, variant in [(app, 'debug/app-debug.apk'), (app + '.test', 'androidTest/debug/app-debug-androidTest.apk')]:
                installed = adb(serial, 'shell', 'pm', 'path', package).decode().strip().removeprefix('package:')
                assert re.fullmatch(r'/data/app/[A-Za-z0-9_=/+~.-]+/base.apk', installed)
                assert adb(serial, 'shell', 'sha256sum', installed).decode().split()[0] == hashlib.sha256((apk / variant).read_bytes()).hexdigest()
            adb(serial, 'shell', 'pm', 'clear', app)
            adb(serial, 'shell', 'run-as', app, 'mkdir', '-p', 'no_backup')
            adb(serial, 'shell', '-T', 'run-as', app, 'sh', '-c', "'cat > no_backup/" + name + "'", data=json.dumps(fixture).encode())
            adb(serial, 'logcat', '-c')
        for serial, local, host in [(customer, 18140, 18140), (customer, 18141, 18131), (driver, 18130, 18130), (driver, 18131, 18131)]:
            adb(serial, 'reverse', f'tcp:{local}', f'tcp:{host}')
        controlled_gps = tracking or gps_outage or series
        if controlled_gps:
            # The emulator's GNSS simulator can repeat its last fix indefinitely. Use
            # Android's test provider on this disposable AVD to stop samples on demand.
            mode = adb(driver, 'shell', 'appops', 'get', 'com.android.shell', 'android:mock_location').decode()
            match = re.search(r'^MOCK_LOCATION: (allow|deny|ignore|default|foreground)(?:[;\s]|$)', mode, re.M)
            assert match or mode.startswith('No operations.')
            mock_location_mode = match.group(1) if match else 'default'
            adb(driver, 'shell', 'appops', 'set', 'com.android.shell', 'android:mock_location', 'allow')
            adb(driver, 'shell', 'cmd', 'location', 'providers', 'add-test-provider', 'gps', '--requiresSatellite')
            mock_provider = True
            adb(driver, 'shell', 'cmd', 'location', 'providers', 'set-test-provider-enabled', 'gps', 'true')
        def gps():
            points = {'BASE': ('17.1235', '48.1235'), 'MOVED': ('17.1250', '48.1250'),
                      'ARRIVED': ('17.1265', '48.1265'), 'IN_PROGRESS': ('17.1280', '48.1280'),
                      'SECOND': ('17.1295', '48.1295')}
            locked = False
            while not stop.is_set():
                stage = control('/c/gps/feed')['feed'] if controlled_gps else 'BASE'
                if stage == 'PAUSE' and not locked:
                    adb(driver, 'shell', 'input', 'keyevent', '223', timeout=10)
                    locked = True
                elif stage in points:
                    if locked:
                        adb(driver, 'shell', 'input', 'keyevent', '224', timeout=10)
                        adb(driver, 'shell', 'input', 'keyevent', '82', timeout=10)
                        locked = False
                    longitude, latitude = points[stage]
                    if controlled_gps:
                        adb(driver, 'shell', 'cmd', 'location', 'providers', 'set-test-provider-location', 'gps',
                            '--location', f'{latitude},{longitude}', '--accuracy', '10', timeout=10)
                    else:
                        adb(driver, 'emu', 'geo', 'fix', longitude, latitude, '0', '10', timeout=10)
                stop.wait(3)
        feed = threading.Thread(target=gps, daemon=True); feed.start()
        mode = ['-e', 'i25C', 'yes', '-e', 'taxido.capture', 'false']
        if tracking: mode += ['-e', 'demo03', 'yes']
        if history: mode += ['-e', 'demo04History', 'yes']
        if earnings: mode += ['-e', 'demo04Earnings', 'yes']
        if detail: mode += ['-e', 'demo05Detail', 'yes']
        if routes: mode += ['-e', 'demo06Routes', 'yes']
        if push: mode += ['-e', 'demo08Push', 'yes']
        if recovery: mode += ['-e', 'demo09Recovery', 'yes']
        if offer_exit: mode += ['-e', 'i25COfferExit', offer_exit]
        if gps_outage: mode += ['-e', 'taxidoGpsOutage', 'yes']
        if series: mode += ['-e', 'taxidoSeries', 'yes']
        if series and os.environ.get('TAXIDO_SERIES_GALLERY') == 'yes': mode += ['-e', 'seriesGallery', 'yes']
        def start_driver(method, log, suite='CustomerCrossAppDeviceTest'):
            stream = (FOLDER / log).open('wb')
            process = subprocess.Popen(['adb', '-s', driver, 'shell', 'am', 'instrument', '-w', '-r', *mode, '-e', 'class',
                'eu.taxido.mobile.' + suite + '#' + method,
                'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner'], stdout=stream, stderr=subprocess.STDOUT)
            return process, stream
        def check_driver(process, stream, log):
            process.wait(timeout=180)
            stream.close()
            raw = (FOLDER / log).read_text(encoding='utf-8', errors='replace')
            assert 'OK (1 test)' in raw and 'FAILURES!!!' not in raw, 'Driver I25-C instrumentation failed; private diagnostics available'
        driver_log_name = 'driver-instrumentation.log'
        first_driver = 'driverAbortsAssignedAndLosesArrivedResponse' if termination else 'realCustomerAndroidToDriverAndroidLifecycleAndCancelRace'
        series_suite = 'RecoverySeriesDeviceTest'
        if series:
            first_driver = 'completesConsecutiveRidesWithoutRestart'
        driver_process, driver_log = start_driver(first_driver, driver_log_name, series_suite if series else 'CustomerCrossAppDeviceTest')
        if termination:
            methods = ['customerCancelsAndObservesBothDriverAborts', 'customerBooksIndependentRideAfterAbortRecovery']
        else:
            methods = ['customerCreatesCardAndObservesEveryDriverAndroidTransition', 'completedHistoryAfterHostDeathAndRealCancelAcceptRace']
            if tracking: methods.insert(1, 'finishesActiveTrackingAfterProcessDeath')
        if offer_exit: methods = methods[:1]
        if series:
            methods = []
            def customer_ride(ride):
                return ['adb', '-s', customer, 'shell', 'am', 'instrument', '-w', '-r', *mode, '-e', 'seriesRide', str(ride), '-e', 'class',
                    'eu.taxido.customer.CrossAppE2eDeviceTest#booksOneRideOfTheDriverSeries', 'eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner']
            def check_customer(ride, result):
                (FOLDER / f'series-customer-{ride}.log').write_bytes(result)
                assert b'OK (1 test)' in result and b'FAILURES!!!' not in result, f'Customer series ride {ride} failed'
                print('SERIES ride', ride, 'PASS', flush=True)
                adb(customer, 'shell', 'am', 'force-stop', 'eu.taxido.customer.debug')
            for ride in range(1, 10):
                assert driver_process.poll() is None, 'Driver process ended before ride ' + str(ride)
                check_customer(ride, subprocess.run(customer_ride(ride), capture_output=True, timeout=600).stdout)
            waiting = subprocess.Popen(customer_ride(10), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            check_driver(driver_process, driver_log, driver_log_name)
            old = adb(driver, 'shell', 'run-as', 'eu.taxido.mobile.debug', 'cat', 'no_backup/series-replacement.json')
            adb(driver, 'shell', 'am', 'force-stop', 'eu.taxido.mobile.debug')
            print('SERIES driver process replaced during ride 10, previous pid', json.loads(old)['pid'], flush=True)
            driver_log_name = 'driver-restart-instrumentation.log'
            driver_process, driver_log = start_driver('restoresTheRideAfterProcessReplacementAndTakesTheNext', driver_log_name, series_suite)
            check_customer(10, waiting.communicate(timeout=600)[0])
            for ride in range(11, 21):
                check_customer(ride, subprocess.run(customer_ride(ride), capture_output=True, timeout=600).stdout)
        for method in methods:
            result = adb(customer, 'shell', 'am', 'instrument', '-w', '-r', *mode, '-e', 'class',
                'eu.taxido.customer.CrossAppE2eDeviceTest#' + method, 'eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner', timeout=300)
            (FOLDER / (method + '.log')).write_bytes(result)
            assert b'OK (1 test)' in result and b'FAILURES!!!' not in result, 'Customer I25-C instrumentation failed; private stage diagnostics available'
            print('Customer', method, 'PASS', flush=True)
            if method != methods[-1]: adb(customer, 'shell', 'am', 'force-stop', 'eu.taxido.customer.debug')
            if push and method == methods[0]:
                app = 'eu.taxido.customer.debug'
                def private_json(name):
                    return json.loads(adb(customer, 'exec-out', 'run-as', app, 'cat', 'no_backup/' + name))
                payload = private_json('demo08-tap.json')
                before = private_json('i25-c-prepared.json')
                assert payload['eventType'] == 'CAPTURED' and payload['bookingId'] == before['bookingId']
                assert all(re.fullmatch(r'[a-f0-9-]{36}', payload[key]) for key in ('eventId', 'bookingId', 'contextId'))
                assert re.fullmatch(r'[0-9T:.Z-]+', payload['expiresAt'])
                # The instrumented phase tested a real PendingIntent. This explicit input
                # exercises the same Activity route while no Customer process is alive.
                adb(customer, 'shell', 'am', 'start', '-W', '-n', app + '/eu.taxido.customer.app.MainActivity',
                    '-a', 'eu.taxido.customer.RIDE_NOTIFICATION:' + payload['eventId'],
                    '--es', 'booking', payload['bookingId'], '--es', 'context', payload['contextId'],
                    '--es', 'type', payload['eventType'], '--es', 'expires', payload['expiresAt'])
                deadline = time.monotonic() + 40
                while time.monotonic() < deadline:
                    try:
                        hierarchy = adb(customer, 'exec-out', 'uiautomator', 'dump', '/dev/tty', timeout=10).decode('utf-8', errors='replace')
                        if 'Detail jazdy' in hierarchy and 'Jazda dokončená' in hierarchy:
                            break
                    except subprocess.SubprocessError:
                        pass
                    time.sleep(0.5)
                else:
                    raise AssertionError('Cold Customer push did not open the verified booking')
                current = adb(customer, 'shell', 'pidof', app).decode().strip()
                assert current.isdigit() and int(current) != before['pid']
                (OUT / 'demo08-cold-start.json').write_text(json.dumps({
                    'status': 'PASS', 'processReplaced': True, 'input': 'controlled notification intent',
                    'verifiedCompletedDetail': True, 'screenshots': False
                }, indent=2) + '\n', encoding='utf-8')
                adb(customer, 'shell', 'run-as', app, 'rm', '-f', 'no_backup/demo08-tap.json')
                adb(customer, 'shell', 'am', 'force-stop', app)
            if (history or termination) and method == methods[0]:
                check_driver(driver_process, driver_log, driver_log_name)
                print('Driver pending abort before process death PASS' if termination else
                      'Driver pending earning before process death PASS' if earnings else 'Driver pending and captured history PASS', flush=True)
                adb(driver, 'shell', 'am', 'force-stop', 'eu.taxido.mobile.debug')
                driver_log_name = 'driver-restart-instrumentation.log'
                next_driver = 'driverRecoversOriginalAbortAfterProcessDeathAndCompletesNextRide' if termination else 'historySurvivesDriverProcessDeathAndShowsTheSecondRide'
                driver_process, driver_log = start_driver(next_driver, driver_log_name)
        check_driver(driver_process, driver_log, driver_log_name)
        driver_log = None
        if series:
            control('/c/series/final')
        elif not offer_exit:
            control('/c/termination/final' if termination else '/c/assert-final')
        for serial, app, name in ([] if series else [(customer, 'eu.taxido.customer.debug', 'customer')]) + [(driver, 'eu.taxido.mobile.debug', 'driver')]:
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
                path = apk_roots[project] / variant
                hashes[project + '/' + variant] = hashlib.sha256(path.read_bytes()).hexdigest()
        (OUT / 'i25-c-apk-sha256.json').write_text(json.dumps(hashes, indent=2) + '\n', encoding='utf-8')
        print('I25-C Android to Android + Spring/AD03/PostgreSQL PASS', flush=True)
    finally:
        stop.set()
        if 'feed' in locals():
            feed.join(timeout=30)
        if driver_process and driver_process.poll() is None:
            adb(driver, 'shell', 'am', 'force-stop', 'eu.taxido.mobile.debug')
            try: driver_process.wait(timeout=10)
            except subprocess.TimeoutExpired: driver_process.terminate()
        if driver_log: driver_log.close()
        if mock_location_mode is not None:
            try:
                if mock_provider:
                    adb(driver, 'shell', 'cmd', 'location', 'providers', 'remove-test-provider', 'gps')
            finally:
                adb(driver, 'shell', 'appops', 'set', 'com.android.shell', 'android:mock_location', mock_location_mode)
                adb(driver, 'shell', 'input', 'keyevent', '224')
        for serial, _, app, name, _ in endpoints:
            adb(serial, 'shell', 'run-as', app, 'rm', '-f', 'no_backup/' + name)
        if push:
            # The opt-in test lowers an actual channel's importance on the disposable Customer AVD.
            adb(customer, 'shell', 'pm', 'clear', 'eu.taxido.customer.debug')
        if history:
            adb(driver, 'shell', 'run-as', 'eu.taxido.mobile.debug', 'rm', '-f', 'no_backup/i25-c-driver-history.json')
        if termination:
            adb(driver, 'shell', 'run-as', 'eu.taxido.mobile.debug', 'rm', '-f', 'no_backup/demo07-driver-pending.json')
        for serial, port in [(customer,18140),(customer,18141),(driver,18130),(driver,18131)]: adb(serial, 'reverse', '--remove', f'tcp:{port}')
        for serial, saved in settings.items():
            mode = saved['rotation_mode'].split()
            assert mode == ['free'] or len(mode) == 2 and mode[0] == 'lock' and mode[1] in ('0', '1', '2', '3')
            adb(serial, 'shell', 'wm', 'user-rotation', *mode)
            for key in ('size', 'density'):
                match = re.search(r'Override (?:size|density): (\S+)', saved[key])
                adb(serial, 'shell', 'wm', key, match.group(1) if match else 'reset')
            for key in ('font_scale', 'accelerometer_rotation', 'user_rotation', 'show_ime_with_hard_keyboard'):
                namespace = 'secure' if key == 'show_ime_with_hard_keyboard' else 'system'
                if saved[key] == 'null': adb(serial, 'shell', 'settings', 'delete', namespace, key)
                else: adb(serial, 'shell', 'settings', 'put', namespace, key, saved[key])
        (OUT / 'restored-settings.json').write_text(json.dumps(settings, indent=2), encoding='utf-8')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('--customer', required=True); parser.add_argument('--driver', required=True)
    parser.add_argument('--customer-avd', default='taxido_cust02_api37'); parser.add_argument('--driver-avd', default='taxido_cust03_driver_api37')
    parser.add_argument('--work-directory', type=pathlib.Path, default=FOLDER); parser.add_argument('--output-directory', type=pathlib.Path, default=OUT)
    parser.add_argument('--customer-apk-root', type=pathlib.Path, default=ROOT / 'mobile/customer-android/app/build/outputs/apk')
    parser.add_argument('--driver-apk-root', type=pathlib.Path, default=ROOT / 'mobile/driver-android/app/build/outputs/apk')
    parser.add_argument('--disposable-emulators', action='store_true', help='Required: fixture clears only disposable emulator app data')
    scenario = parser.add_mutually_exclusive_group()
    scenario.add_argument('--tracking', action='store_true', help='Exercise both APKs with the explicit DEMO-03 fixture and opt-in APKs')
    scenario.add_argument('--history', action='store_true', help='Exercise both APKs with the explicit DEMO-04-H fixture')
    scenario.add_argument('--earnings', action='store_true', help='Exercise Demo Sandbox earnings and pending process recovery')
    scenario.add_argument('--detail', action='store_true', help='Exercise Customer identity, payment, rating and history on V43')
    scenario.add_argument('--routes', action='store_true', help='Exercise route draft, quote and Driver projections on V43')
    scenario.add_argument('--termination', action='store_true', help='Exercise DEC-04 cancellation, abort and process recovery on V56')
    scenario.add_argument('--push', action='store_true', help='Exercise DEMO-08 with the local HTTP v1 adapter and controlled Android delivery')
    scenario.add_argument('--recovery', action='store_true', help='Exercise DEMO-09 outages over the full paired tracking lifecycle')
    scenario.add_argument('--offer-exit', choices=['decline', 'expiry'], help='Verify the next dispatch offer and Customer cancellation in isolation')
    parser.add_argument('--gps-outage', action='store_true', help='Stop the Driver GPS feed before and during the first offer')
    scenario.add_argument('--series', action='store_true', help='Consecutive rides of one Driver process with outages and one process replacement')
    args = parser.parse_args(); assert args.disposable_emulators
    FOLDER, OUT = args.work_directory, args.output_directory
    main(args.customer, args.driver, args.customer_avd, args.driver_avd, args.customer_apk_root, args.driver_apk_root,
         tracking=args.tracking or args.termination or args.recovery, history=args.history or args.earnings or args.detail or args.routes,
         earnings=args.earnings or args.detail or args.routes, detail=args.detail or args.routes, routes=args.routes,
         termination=args.termination, push=args.push, recovery=args.recovery, offer_exit=args.offer_exit, gps_outage=args.gps_outage, series=args.series)
