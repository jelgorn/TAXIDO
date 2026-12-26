"""Offline host regressions for APK configuration, identity, fixture lifecycle and device cleanup."""
import unittest
import pathlib
import subprocess
import sys
import tempfile

from run_integration_gate import checked_result, validate_fixture, validate_full_app_fixture


class IntegrationGateTest(unittest.TestCase):
    def test_full_app_rejects_stale_or_unverified_database_migration_identity(self):
        fixture = dict(email='a@example.test', otherEmail='b@example.test', password='test-only', controlKey='test-only',
                       driverId='00000000-0000-0000-0000-000000000001', backend='http://127.0.0.1:18160',
                       control='http://127.0.0.1:18161', controlledCard='TEST_CLASSPATH_ONLY_NO_HOSTED_CHECKOUT',
                       identity=dict(migration=77, driverId='00000000-0000-0000-0000-000000000001', springPid=1, database='taxido_ad03_test'))
        validate_full_app_fixture(fixture)
        for migration in (41, 42, 45, 46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 75, None, '77', 77.0, True):
            with self.subTest(migration=migration), self.assertRaises(RuntimeError):
                validate_full_app_fixture(dict(fixture, identity=dict(fixture['identity'], migration=migration)))

    def test_full_app_requires_a_shared_controlled_provider_and_driver_identity(self):
        fixture = dict(email='a@example.test', otherEmail='b@example.test', password='test-only', controlKey='test-only',
                       driverId='00000000-0000-0000-0000-000000000001', backend='http://127.0.0.1:18160',
                       control='http://127.0.0.1:18161', controlledCard='TEST_CLASSPATH_ONLY_NO_HOSTED_CHECKOUT',
                       identity=dict(migration=77, driverId='00000000-0000-0000-0000-000000000001', springPid=1, database='taxido_ad03_test'))
        validate_full_app_fixture(fixture)
        route = [dict(latitude=49.074748, longitude=19.308005), dict(latitude=49.073861, longitude=19.307856)]
        validate_full_app_fixture(dict(fixture, route=route, simulationOnly=True))
        for points, simulated in ((route, False), (route[:1], True),
                                  ([dict(latitude=float('nan'), longitude=19), route[1]], True),
                                  ([dict(latitude=91, longitude=19), route[1]], True),
                                  ([dict(latitude=True, longitude=19), route[1]], True)):
            with self.subTest(points=points, simulated=simulated), self.assertRaises(RuntimeError):
                validate_full_app_fixture(dict(fixture, route=points, simulationOnly=simulated))
        for key, value in (('backend', 'https://live.invalid'), ('controlledCard', 'GOPAY'), ('identity', {})):
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                validate_full_app_fixture(dict(fixture, **{key: value}))

    def test_google_key_requires_the_explicit_expected_key_and_preserves_default_rejection(self):
        values = dict(CONFIG, NAVIGATION_API_KEY='synthetic-navigation-key-no-access', PLACE_NAMES=True)
        gate.isolated_config(values, 'synthetic-navigation-key-no-access')
        with self.assertRaises(RuntimeError):
            gate.isolated_config(values)
        with self.assertRaises(RuntimeError):
            gate.isolated_config(values, 'another-synthetic-key-no-access')

    def test_missing_fixture_fails_before_contacting_a_device(self):
        with tempfile.TemporaryDirectory() as temporary:
            result = subprocess.run([sys.executable, '-B', str(pathlib.Path(__file__).with_name('run_integration_gate.py')),
                                     '--gate', 'md01', '--serial', 'emulator-9998', '--fixture-file',
                                     str(pathlib.Path(temporary) / 'missing.json')], capture_output=True, timeout=10)
        self.assertNotEqual(0, result.returncode)
        self.assertIn(b'Required fixture file is missing', result.stdout)

    def test_requires_positive_exact_test_count(self):
        self.assertEqual(1, checked_result(b'OK (1 test)', 1))
        self.assertEqual(9, checked_result(b'OK (9 tests)', 9))
        for output, expected in ((b'OK (0 tests)', None), (b'OK (1 test)', 2), (b'No tests found', None)):
            with self.subTest(output=output), self.assertRaises(RuntimeError):
                checked_result(output, expected)

    def test_rejects_failures_and_skips_even_alongside_ok(self):
        for failure in (b'FAILURES!!!', b'INSTRUMENTATION_FAILED', b'INSTRUMENTATION_ABORTED',
                        b'INSTRUMENTATION_STATUS_CODE: -1', b'INSTRUMENTATION_STATUS_CODE: -2',
                        b'INSTRUMENTATION_STATUS_CODE: -3', b'INSTRUMENTATION_STATUS_CODE: -4'):
            with self.subTest(failure=failure), self.assertRaises(RuntimeError):
                checked_result(failure + b'\nOK (1 test)', 1)

    def test_fixture_contract_requires_synthetic_complete_accounts(self):
        valid = dict(email='a@example.test', otherEmail='b@example.test', password='test-only',
                     controlKey='test-only', driverId='00000000-0000-0000-0000-000000000001')
        validate_fixture(valid)
        for key in valid:
            broken = valid.copy()
            del broken[key]
            with self.subTest(missing=key), self.assertRaises(RuntimeError):
                validate_fixture(broken)
        with self.assertRaises(RuntimeError):
            validate_fixture(dict(valid, email='a@example.com'))
        with self.assertRaises(RuntimeError):
            validate_fixture(dict(valid, driverId='invalid'))

    def test_demo01_allows_only_the_shared_fixture_driver_pair(self):
        fixture = dict(email='driver@next-auth.example.test', otherEmail='driver-two@next-auth.example.test',
                       password='test-only', controlKey='test-only', driverId='00000000-0000-0000-0000-000000000001')
        validate_fixture(fixture, full_demo=True)
        for other in ('another@next-auth.example.test', 'driver@example.test', 'driver@next-auth.example.test'):
            with self.subTest(other=other), self.assertRaises(RuntimeError):
                validate_fixture(dict(fixture, otherEmail=other), full_demo=True)



# Host-only fixtures. No adb, Gradle, Java, Docker or network process is started.
import contextlib
import json
import hashlib
import io
import os
import types
from unittest.mock import patch
import run_integration_gate as gate

CONFIG = dict(DEBUG=True, APPLICATION_ID=gate.APP, BUILD_TYPE='debug', VERSION_CODE=1,
              VERSION_NAME='0.1.0', API_BASE_URL='http://127.0.0.1:18130', NAVIGATION_API_KEY='',
              PUSH_APIKEY='', PUSH_APPID='', PUSH_ENVIRONMENT='test', PUSH_PROJECTID='',
              PUSH_SENDERID='', RIDE_TRACKING_ENABLED=False, DRIVER_SSE_ENABLED=False,
              ADAPTIVE_GPS_ENABLED=False, TRACKING_GRANT_ENABLED=False, PLACE_NAMES=False,
              LOCAL_MEASUREMENT=True, WEB_BASE_URL='')


def java_config(values):
    rows = ['package eu.taxido.mobile;', 'public final class BuildConfig {']
    for name, value in values.items():
        kind = 'boolean' if isinstance(value, bool) else 'int' if isinstance(value, int) else 'String'
        literal = json.dumps(value)
        if name == 'DEBUG': literal = 'Boolean.parseBoolean(' + json.dumps(str(value).lower()) + ')'
        rows.append(f'  public static final {kind} {name} = {literal};')
    return '\n'.join(rows + ['}'])


def dex_config(values):
    rows = ['.class public final Leu/taxido/mobile/BuildConfig;', '.super Ljava/lang/Object;']
    for name, value in values.items():
        kind = 'Z' if isinstance(value, bool) else 'I' if isinstance(value, int) else 'Ljava/lang/String;'
        suffix = '' if name == 'DEBUG' else ' = ' + json.dumps(value)
        rows.append(f'.field public static final {name}:{kind}{suffix}')
    rows.extend(['.method static constructor <clinit>()V', '.registers 1',
                 'const-string v0, ' + json.dumps(str(values.get('DEBUG', False)).lower()),
                 'invoke-static {v0}, Ljava/lang/Boolean;->parseBoolean(Ljava/lang/String;)Z',
                 'move-result v0', 'sput-boolean v0, Leu/taxido/mobile/BuildConfig;->DEBUG:Z',
                 'return-void', '.end method'])
    return '\n'.join(rows).encode()


def manifest(package, debug=True, target=None, google_key=''):
    body = f'<application android:debuggable="{str(debug).lower()}"><meta-data android:name="com.google.android.geo.API_KEY" android:value="{google_key}"/><meta-data android:name="firebase_messaging_auto_init_enabled" android:value="false"/><meta-data android:name="firebase_analytics_collection_enabled" android:value="false"/></application>'
    if target: body += f'<instrumentation android:name="androidx.test.runner.AndroidJUnitRunner" android:targetPackage="{target}"/>'
    return (f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}" android:versionCode="1" android:versionName="0.1.0">' + body + '</manifest>').encode()


class FixtureProcess:
    def __init__(self, host): self.host = host; self.stopping = False; self.waits = 0
    def poll(self): return self.host.early_exit if self.host.instrumented and self.host.early_exit is not None else None
    def wait(self, timeout):
        self.waits += 1
        if self.host.fixture_timeout and self.waits == 1: raise subprocess.TimeoutExpired('fixture', timeout)
        return self.host.fixture_exit
    def terminate(self): self.host.terminated = True
    def kill(self): self.host.killed = True


class EmulatorProcess:
    pid = 8001
    returncode = None

    def poll(self): return self.returncode
    def wait(self, timeout): return self.returncode
    def kill(self): self.returncode = 1


class GateHost:
    def __init__(self, *, gate_name='i21', default=False, **faults):
        self.temporary = tempfile.TemporaryDirectory(prefix='taxido-gate-host-ž test-')
        self.root = pathlib.Path(self.temporary.name)
        self.android = self.root / 'mobile/driver-android'; self.android.mkdir(parents=True)
        self.sdk = self.root / 'sdk'
        for relative in ('cmdline-tools/latest/bin/apkanalyzer.bat' if os.name == 'nt' else 'cmdline-tools/latest/bin/apkanalyzer',
                         'build-tools/36.0.0/aapt2.exe' if os.name == 'nt' else 'build-tools/36.0.0/aapt2'):
            tool = self.sdk / relative; tool.parent.mkdir(parents=True, exist_ok=True); tool.touch()
        (self.root / 'backend').mkdir()
        self.props = 'taxido.debug.baseUrl=http://127.0.0.1:18130\n'
        self.source = CONFIG.copy(); self.dex = CONFIG.copy()
        self.fixture_exit = 0; self.early_exit = None; self.fixture_timeout = False
        self.fail_transfer = None; self.fail_test = None; self.fail_cleanup = False
        self.stale_source = False; self.missing_source = False; self.stale_apk = False
        self.wrong_variant = False; self.test_target = gate.APP; self.google_key = ''
        self.resource_app_id = False; self.swap_apk = False; self.swap_before_install = False
        self.bad_installed_hash = False; self.terminated = False; self.killed = False
        self.occupied_serial = False; self.preexisting_package = None; self.lose_ownership = False
        self.avd_name = 'TAXIDO_API_37'
        self.fail_uninstall = None
        self.build_root = self.android / 'app/build'
        self.emulator = EmulatorProcess(); self.avd_data = None
        self.installed_bytes = {}; self.uninstalls = []
        self.commands = []; self.installs = []; self.clears = 0; self.transfers = 0
        self.instrumented = False; self.spawned = False; self.controls = []
        self.pid = '1231'; self.dead = False; self.tapped = False; self.clock = 0
        self.memory = {'push.v1': b'ciphertext', 'push-open.v1': b'ledger-v2',
                       'md01-recovery.json': json.dumps({'eventId':'event-test','phaseAPid':1231}).encode(),
                       'md01-recovered-pid': b'1232', 'driver-command.v1': b'\x01' + b'host-ciphertext' * 24}
        self.args = types.SimpleNamespace(gate=gate_name, serial='emulator-5554', fixture_file=None,
                                         test_class=None if default else 'host.Unit', recover_lost_accept=False, operation=None)
        self.__dict__.update(faults)
        self.fixture = dict(email='a@example.test', otherEmail='b@example.test', password='host-test-password',
                            controlKey='host-test-control', driverId='00000000-0000-0000-0000-000000000001')
        self.process = FixtureProcess(self)
    @property
    def apk(self): return self.build_root / 'outputs/apk/debug/app-debug.apk'
    @property
    def generated(self): return self.build_root / gate.BUILD_CONFIG
    def build(self):
        self.generated.parent.mkdir(parents=True, exist_ok=True)
        self.generated.write_text(java_config(self.source), encoding='utf-8')
        if self.missing_source: self.generated.unlink()
        elif self.stale_source: os.utime(self.generated, (1, 1))
        for variant, folder, file, package in [('debug','debug','app-debug.apk',gate.APP),
                ('debugAndroidTest','androidTest/debug','app-debug-androidTest.apk',gate.APP+'.test')]:
            p=self.build_root/'outputs/apk'/folder/file; p.parent.mkdir(parents=True,exist_ok=True)
            p.write_bytes((file + '-host-artifact').encode())
            if self.stale_apk: os.utime(p,(1,1))
            meta=dict(applicationId=package,variantName='release' if self.wrong_variant else variant,
                      elements=[dict(type='SINGLE',filters=[],versionCode=1,versionName='0.1.0',outputFile=file)])
            p.with_name('output-metadata.json').write_text(json.dumps(meta),encoding='utf-8')
    def popen(self,*a,**k):
        if '-avd' in a[0]:
            self.avd_data = a[0][a[0].index('-datadir')+1]
            return self.emulator
        self.spawned=True
        group = 'i21' if self.args.gate == 'drv02c' else self.args.gate
        p=self.root/'.cache'/group/'device-fixture.json';p.parent.mkdir(parents=True,exist_ok=True)
        p.write_text(json.dumps(self.fixture),encoding='utf-8')
        if self.swap_before_install:
            next(self.root.glob('.cache/*/gate-*/private/apk-snapshot/outputs/apk/debug/app-debug.apk')).write_bytes(b'swapped-after-preflight')
        return self.process
    def urlopen(self,request,**kwargs):
        path=request.full_url.rsplit(':18131',1)[-1]; self.controls.append(path)
        if path=='/shutdown': self.process.stopping=True
        return io.BytesIO(json.dumps({'count':0, 'mobileMutations':0, 'commands':[(self.args.operation or 'ACCEPT').lower()+':200'], 'dropped':1}).encode())
    def run(self, argv, **kwargs):
        a=list(map(str,argv)); self.commands.append(a); out=b''; code=0
        if 'gradlew' in a[0]:
            self.build_root = pathlib.Path(kwargs['env']['TAXIDO_GATE_APP_BUILD'])
            self.build()
        elif a[0]=='whoami': out=b'"host-account","S-1-5-21-1"\n'
        elif a[0]=='powershell.exe' and self.emulator.returncode is None:
            out=json.dumps(dict(ProcessId=8002, ParentProcessId=8001, CommandLine=self.avd_data)).encode()
        elif a[0]=='taskkill': self.emulator.kill()
        elif 'mvn' in a[0]:
            output=next(x.split('=',1)[1] for x in a if x.startswith('-Dmdep.outputFile='))
            p=(self.root/'backend'/output).resolve();p.parent.mkdir(parents=True,exist_ok=True)
            dependency=self.root/'dependency.jar';dependency.write_bytes(b'host');p.write_text(str(dependency),encoding='utf-8')
        elif 'apkanalyzer' in a[0]:
            if 'dex' in a: out=dex_config(self.dex)
            elif 'manifest' in a:
                out=manifest(gate.APP+'.test',target=self.test_target) if 'androidTest' in a[-1] else manifest(gate.APP,google_key=self.google_key)
                if self.swap_apk: pathlib.Path(a[-1]).write_bytes(b'swapped-during-inspection')
        elif 'aapt2' in a[0]: out=b'resource string/google_app_id' if self.resource_app_id else b'no provider resource'
        elif a[0]=='adb':
            if a[1:]==['devices']: out=b'emulator-5554\tdevice\n' if self.occupied_serial else b''
            elif '/proc/sys/kernel/random/boot_id' in a:
                out=b'wrong' if self.lose_ownership and self.installs else b'00000000-0000-0000-0000-000000000001'
            elif a[-3:]==['emu','avd','name']: out=(self.avd_name+'\r\r\nOK\r\n').encode()
            elif 'ro.kernel.qemu' in a: out=b'1\n'
            elif 'sys.boot_completed' in a: out=b'1\n'
            elif 'ro.build.version.sdk' in a: out=b'37\n'
            elif 'install' in a:
                self.installs.append(a[-1])
                package = gate.APP + ('.test' if a[-1].endswith('androidTest.apk') else '')
                self.installed_bytes[package] = pathlib.Path(a[-1]).read_bytes()
            elif 'uninstall' in a:
                self.uninstalls.append(a[-1])
                if self.fail_uninstall == a[-1]: code=1
                else: self.installed_bytes.pop(a[-1], None); out=b'Success\n'
            elif 'list' in a and 'packages' in a:
                if a[-1] in self.installed_bytes or a[-1] == self.preexisting_package:
                    out=('package:'+a[-1]+'\n').encode()
            elif a[-2:]==['emu','kill']: self.emulator.returncode=0
            elif a[-4:]==['shell','pm','clear',gate.APP]:
                self.clears+=1;code=1 if self.fail_cleanup and self.clears>1 else 0;out=b'Success\n'
            elif 'pm' in a and 'path' in a: out=('package:/data/app/'+a[-1]+'/base.apk\n').encode()
            elif 'sha256sum' in a:
                package = gate.APP + ('.test' if '.test/' in a[-1] else '')
                digest = '0'*64 if self.bad_installed_hash in (True, package) else hashlib.sha256(self.installed_bytes[package]).hexdigest()
                out=(digest+'  '+a[-1]+'\n').encode()
            elif any('cat > no_backup/' in x for x in a):
                self.transfers+=1
                name = a[-1].split('no_backup/', 1)[1].strip("'")
                self.memory[name]=kwargs['input']
                if self.transfers==self.fail_transfer:code=1
            elif 'instrument' in a:
                self.instrumented=True
                selector=a[a.index('class')+1]
                failed=self.fail_test is not None and self.fail_test in selector
                count=3 if selector.count(',')==2 else 1
                count = {'eu.taxido.mobile.LoginUiDeviceTest':5, 'eu.taxido.mobile.SecureStorageDeviceTest':3,
                         'eu.taxido.mobile.DriverScreenDeviceTest':7, 'eu.taxido.mobile.I22DeviceSuite':16}.get(selector, count)
                if 'prepareLostDecision' in selector or 'I22DeviceSuite' in selector:
                    name = 'drv02a-offer-recovery.json' if self.args.gate == 'drv02c' else 'i22-process-context.json'
                    self.memory[name]=json.dumps({'phaseAPid':int(self.pid), 'ciphertextSha256':hashlib.sha256(self.memory['driver-command.v1']).hexdigest()}).encode()
                if 'verifyOriginalReceiptAfterHostProcessDeath' in selector or 'restoredCompleteAReplayPreservesBAndContactIsolation' in selector:
                    self.pid=str(int(self.pid)+1)
                    name = 'drv02a-recovery-result.json' if self.args.gate == 'drv02c' else 'i22-device-results.json'
                    self.memory[name]=json.dumps({'status':'PASS','inspectorPid':int(self.pid)}).encode()
                out=b'FAILURES!!!\n' if failed else ("OK (" + str(count) + (" tests)\n" if count != 1 else " test)\n")).encode()
            elif 'pidof' in a: out=(self.pid+'\n').encode()
            elif 'am' in a and 'start' in a and self.dead:self.pid=str(int(self.pid)+1);self.dead=False
            elif 'pm' in a and 'revoke' in a:self.dead=True
            elif 'kill' in a: self.dead=True
            elif 'test' in a and '-d' in a: code=1 if self.dead or a[-1] != '/proc/'+self.pid else 0
            elif 'notification' in a and 'list' in a:out=b'' if self.tapped else b'0|eu.taxido.mobile.debug|1|event-test|10000\n'
            elif 'input' in a and 'tap' in a:self.tapped=True;self.pid='1232'
            elif 'uiautomator' in a:pass
            elif 'cat' in a and a[-1]=='/sdcard/taxido-gate-window.xml':
                out='<hierarchy><node package="eu.taxido.mobile.debug" text="Ste online"/><node package="eu.taxido.mobile.debug" resource-id="driver-pending-command"/><node text="MD01 &#183; opakovan&#253; event" bounds="[0,0][10,10]"/></hierarchy>'.encode()
            elif 'cat' in a and a[-1].startswith('no_backup/'):out=self.memory[a[-1].split('/')[-1]]
        return subprocess.CompletedProcess(a,code,out,b'')
    def execute(self, cli=False):
        class NoSocket:
            def __enter__(self): return self
            def __exit__(self, *args): pass
            def connect_ex(self, address): return 1
        class NoThread:
            def __init__(self, **kwargs): pass
            def start(self): pass
            def join(self, timeout): pass
        class ClockEvent:
            def __init__(self, host): self.host=host;self.stopped=False
            def set(self): self.stopped=True
            def is_set(self): return self.stopped
            def wait(self, delay): self.host.clock += delay; return self.stopped
        (self.android/'local.properties').write_text(self.props,encoding='utf-8')
        with patch.object(gate,'ROOT',self.root),patch.object(gate,'ANDROID',self.android), \
             patch.dict(os.environ, {'ANDROID_HOME': str(self.sdk), 'TAXIDO_GATE_AVD': 'TAXIDO_API_37'}), \
             patch.object(gate.subprocess,'run',self.run),patch.object(gate.subprocess,'Popen',self.popen), \
             patch.object(gate.urllib.request,'urlopen',self.urlopen), \
             patch.object(gate.socket,'socket',NoSocket),patch.object(gate.threading,'Thread',NoThread),patch.object(gate.threading,'Event',lambda: ClockEvent(self)), \
             patch.object(gate.time,'monotonic',lambda: self.clock),contextlib.redirect_stdout(io.StringIO()):
            if cli:
                argv = ['gate', '--gate', self.args.gate, '--serial', self.args.serial, '--test-class', 'host.Unit']
                with patch.object(sys, 'argv', argv):
                    return gate.cli()
            gate.main(self.args)
    def result(self):
        paths=list((self.root/'.cache').glob('*/gate-*/results.json'))
        return json.loads(paths[0].read_text(encoding='utf-8')) if paths else None
    def close(self): self.temporary.cleanup()


class SecureGateRegressionTest(unittest.TestCase):
    def host(self,**kwargs):
        h=GateHost(**kwargs);self.addCleanup(h.close);return h
    def rejected(self,h):
        with self.assertRaises(RuntimeError): h.execute()
        self.assertEqual([],h.installs,'Unsafe artifact reached installation')
        self.assertFalse(h.instrumented,'Unsafe artifact reached app execution')
    def test_historical_modes_use_snapshots_and_preserve_process_and_ciphertext_boundaries(self):
        for name, operation, expected in (('drv02c','ACCEPT',2),('drv02c','DECLINE',2),('i22',None,17)):
            with self.subTest(gate=name, operation=operation):
                h=self.host(gate_name=name,default=True);h.args.operation=operation
                h.execute(); result=h.result()
                self.assertEqual('PASS',result['status']); self.assertEqual(0,result['fixtureExitCode'])
                self.assertEqual([],result['cleanupErrors'])
                self.assertEqual(expected,sum(s.get('tests',0) for s in result['scenarios']))
                proof=result['scenarios'][-1]
                self.assertNotEqual(proof['oldPid'],proof['newPid']); self.assertTrue(proof['oldPidConfirmedDead'])
                self.assertTrue(proof['phaseAPidConfirmedDead']); self.assertEqual(37,result['apiLevel'])
                self.assertTrue(proof['ciphertextPreserved']); self.assertFalse(proof['bootstrapMutationReplay'])
                self.assertTrue(all('apk-snapshot' in p for p in h.installs))
                self.assertEqual('PASS',result['installedArtifactVerification'])
                self.assertEqual('OFF',result['screenshots'])
    def test_historical_modes_keep_preflight_fixture_and_required_test_failures_fatal(self):
        for name in ('drv02c','i22'):
            h=self.host(gate_name=name,default=True);h.args.operation='DECLINE' if name=='drv02c' else None
            h.dex['API_BASE_URL']='https://production.invalid'
            self.rejected(h)
            for fault in ('fixture-exit','required-test','cleanup'):
                with self.subTest(gate=name,fault=fault):
                    h=self.host(gate_name=name,default=True);h.args.operation='DECLINE' if name=='drv02c' else None
                    if fault=='fixture-exit': h.fixture_exit=7
                    elif fault=='required-test': h.fail_test='verifyOriginalReceipt' if name=='drv02c' else 'restoredCompleteAReplay'
                    else: h.fail_cleanup=True
                    with self.assertRaises(RuntimeError): h.execute()
                    self.assertEqual('FAIL',h.result()['status'])
    def test_encrypted_pending_stdout_and_native_hash_mismatch_fail_closed(self):
        for value in (b'',b'cat: no_backup/driver-command.v1: No such file or directory',b'\x01short'):
            with self.subTest(value=value),self.assertRaises(RuntimeError): gate.checked_pending(value)
        h=self.host(gate_name='drv02c',default=True);h.args.operation='DECLINE'
        original=h.run
        def mismatch(argv,**kwargs):
            value=original(argv,**kwargs)
            if 'instrument' in argv and 'prepareLostDecision' in ' '.join(argv):
                h.memory['driver-command.v1']=b'\x01'+b'different' * 20
            return value
        h.run=mismatch
        with self.assertRaises(RuntimeError): h.execute()
        self.assertEqual('historical-process-death',h.result()['errors'][0]['phase'])
    def test_default_i21_and_md01_selection_is_preserved(self):
        for name,expected in (('i21',21),('md01',8)):
            h=self.host(gate_name=name,default=True);h.execute()
            self.assertEqual('PASS',h.result()['status'])
            self.assertEqual(expected,sum(s.get('tests',0) for s in h.result()['scenarios']))
    def test_fixture_scenario_is_forwarded_from_explicit_gate_selection(self):
        for name,operation,recover,expected in (('i21',None,False,'I21'),
                ('drv02c','ACCEPT',False,'ACCEPT_RECOVERY'), ('drv02c','DECLINE',False,'DECLINE_RECOVERY'),
                ('i21',None,True,'ACCEPT_RECOVERY')):
            with self.subTest(gate=name,operation=operation,recover=recover):
                h=self.host(gate_name=name);h.args.operation=operation;h.args.recover_lost_accept=recover
                captured=[];original=h.popen
                def popen(argv,**kwargs):
                    if '-avd' not in argv: captured.append(kwargs['env'].get('TAXIDO_I21_FIXTURE_SCENARIO'))
                    return original(argv,**kwargs)
                h.popen=popen;h.execute()
                self.assertEqual([expected],captured)
    def test_historical_cli_requires_an_explicit_offer_operation(self):
        from unittest.mock import patch
        for argv in (['--gate','drv02c'],['--gate','i22','--operation','DECLINE']):
            with patch.object(sys,'argv',['gate',*argv,'--serial','emulator-5554']), patch.object(gate,'main') as main, \
                 contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as result:
                gate.cli()
            self.assertEqual(2,result.exception.code);main.assert_not_called()
    def test_historical_entrypoints_delegate_and_propagate_nonzero_exit(self):
        from unittest.mock import patch
        import run_drv02c_offers_recovery as offers
        import run_drv02c_recovery as i22
        for module,arguments,name in ((offers,('emulator-5554','DECLINE'),'drv02c'),(i22,('emulator-5554',),'i22')):
            with patch.object(module.subprocess,'run',return_value=subprocess.CompletedProcess([],7)) as run:
                self.assertEqual(7,module.main(*arguments))
                argv=run.call_args.args[0]
                self.assertEqual(name,argv[argv.index('--gate')+1])
                self.assertTrue(argv[2].endswith('run_integration_gate.py'))
    def test_effective_properties_security_matrix(self):
        cases=[('valid','taxido.debug.baseUrl=http://127.0.0.1:18130\n',{},True),
          ('allowed-then-forbidden','taxido.debug.baseUrl=http://127.0.0.1:18130\ntaxido.debug.baseUrl=https://production.invalid\n',{'API_BASE_URL':'https://production.invalid'},False),
          ('forbidden-then-allowed','taxido.debug.baseUrl=https://production.invalid\ntaxido.debug.baseUrl=http://127.0.0.1:18130\n',{},True),
          ('duplicate-provider','taxido.debug.baseUrl=http://127.0.0.1:18130\ntaxido.debug.firebase.apiKey=\ntaxido.debug.firebase.apiKey=host-test\n',{'PUSH_APIKEY':'host-test'},False),
          ('whitespace-provider','taxido.debug.baseUrl=http://127.0.0.1:18130\n taxido.debug.firebase.apiKey = host-test\n',{'PUSH_APIKEY':'host-test'},False),
          ('google','taxido.debug.baseUrl=http://127.0.0.1:18130\ntaxido.debug.navigation.apiKey=host-test\n',{'NAVIGATION_API_KEY':'host-test'},False),
          ('firebase','taxido.debug.baseUrl=http://127.0.0.1:18130\ntaxido.debug.firebase.appId=host-test\n',{'PUSH_APPID':'host-test'},False),
          ('empty-providers','taxido.debug.baseUrl=http://127.0.0.1:18130\n taxido.debug.navigation.apiKey = \n',{},True),
          ('comment-only','# taxido.debug.baseUrl=http://127.0.0.1:18130\n',{'API_BASE_URL':''},False),
          ('escaped',' taxido.debug.baseUrl = http\\://127.0.0.1\\:18130\n',{},True),
          ('missing','',{'API_BASE_URL':''},False)]
        for name,props,changes,safe in cases:
            with self.subTest(case=name):
                h=self.host();h.props=props;h.source.update(changes);h.dex.update(changes)
                if safe: h.execute();self.assertEqual('PASS',h.result()['status'])
                else:
                    self.rejected(h)
                    self.assertFalse(h.spawned, 'Unsafe configuration started the backend fixture')
                    self.assertEqual([], h.controls)
    def test_generated_and_packaged_configuration_must_agree(self):
        for change in ({'API_BASE_URL':'https://production.invalid'},{'NAVIGATION_API_KEY':'host-test'},
                       {'PUSH_SENDERID':'host-test'},{'PUSH_ENVIRONMENT':'production'},
                       {'RIDE_TRACKING_ENABLED':True},{'DRIVER_SSE_ENABLED':True},{'ADAPTIVE_GPS_ENABLED':True},
                       {'TRACKING_GRANT_ENABLED':True},{'UNEXPECTED_PROVIDER':'host-test'}):
            with self.subTest(change=next(iter(change))):
                h=self.host();h.dex.update(change);self.rejected(h)
        h=self.host();h.source['API_BASE_URL']='https://production.invalid';self.rejected(h)
    def test_wrong_variant_or_manifest_provider_fails_before_install(self):
        for fault in ({'wrong_variant':True},{'test_target':'other.package'},{'google_key':'host-test'},{'resource_app_id':True}):
            with self.subTest(fault=fault): self.rejected(self.host(**fault))
    def test_missing_or_stale_generated_output_and_apk_fail(self):
        for fault in ({'missing_source':True},{'stale_source':True},{'stale_apk':True}):
            with self.subTest(fault=fault): self.rejected(self.host(**fault))
    def test_artifact_change_during_or_after_preflight_fails(self):
        for fault in ({'swap_apk':True},{'swap_before_install':True}):
            with self.subTest(fault=fault):self.rejected(self.host(**fault))
    def test_installed_artifact_must_match_inspected_apk(self):
        for package in (gate.APP, gate.APP + '.test'):
            with self.subTest(package=package):
                h=self.host(bad_installed_hash=package)
                with self.assertRaises(RuntimeError):h.execute()
                self.assertFalse(h.instrumented)
                self.assertEqual([gate.APP + '.test', gate.APP], h.uninstalls)
                self.assertEqual({}, h.installed_bytes)
                self.assertEqual('FAIL', h.result()['installedArtifactVerification'])
                self.assertEqual({name: 'ABSENT' for name in h.uninstalls}, h.result()['quarantine'])
    def test_cli_exit_code_reflects_gate_failure(self):
        for failure in (False, True):
            with self.subTest(failure=failure), patch.object(sys, 'argv', ['gate', '--gate', 'i21', '--serial', 'emulator-5554']), \
                 patch.object(gate, 'main', side_effect=RuntimeError('host injected failure') if failure else None), \
                 contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(1 if failure else 0, gate.cli())
    def test_fixture_exit_and_android_failure_matrix(self):
        for code,fail in [(0,False),(7,False),(0,True),(7,True)]:
            with self.subTest(code=code,android_failure=fail):
                h=self.host(fixture_exit=code,fail_test='host.Unit' if fail else None)
                if code or fail:
                    with self.assertRaises(RuntimeError):h.execute()
                    self.assertIsNotNone(h.result(), 'Failure result JSON missing')
                    self.assertEqual('FAIL',h.result()['status'])
                else:h.execute();self.assertEqual('PASS',h.result()['status'])
                self.assertEqual(code, h.result()['fixtureExitCode'])
                self.assertGreaterEqual(h.clears, 2)
    def test_early_fixture_exit_and_timeout_fail(self):
        for fault in ({'early_exit':0},{'early_exit':7},{'fixture_timeout':True}):
            with self.subTest(fault=fault):
                h=self.host(**fault)
                with self.assertRaises(RuntimeError):h.execute()
                self.assertIsNotNone(h.result(), 'Failure result JSON missing')
                self.assertEqual('FAIL',h.result()['status'])
    def test_partial_transfers_always_cleanup_the_intended_app(self):
        for name,transfer in [('i21',1),('i21',2),('md01',1),('md01',2)]:
            with self.subTest(gate=name,transfer=transfer):
                h=self.host(gate_name=name,default=name=='md01',fail_transfer=transfer)
                with self.assertRaises(RuntimeError):h.execute()
                self.assertGreaterEqual(h.clears,2)
                clears=[a for a in h.commands if 'pm' in a and 'clear' in a]
                self.assertTrue(all(a[:3]==['adb','-s','emulator-5554'] and a[-1]==gate.APP for a in clears))
    def test_cleanup_after_android_and_both_process_phase_failures(self):
        for selector in ['isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch',
                         'prepareNotificationForActualProcessDeath','afterActualProcessDeathContextRemainsBoundToCurrentOwner']:
            with self.subTest(selector=selector):
                h=self.host(gate_name='md01',default=True,fail_test=selector)
                with self.assertRaises(RuntimeError):h.execute()
                self.assertGreaterEqual(h.clears,2)
                self.assertIsNotNone(h.result(), 'Failure result JSON missing')
                self.assertEqual('FAIL',h.result()['status'])
    def test_primary_failure_and_cleanup_failure_are_both_reported(self):
        h=self.host(fail_test='host.Unit',fail_cleanup=True,fixture_exit=7)
        with self.assertRaises(RuntimeError):h.execute()
        j=h.result();self.assertIsNotNone(j, 'Failure result JSON missing');self.assertEqual('FAIL',j['status'])
        self.assertTrue(j['errors']);self.assertTrue(j['cleanupErrors'])
    def test_successful_md01_contract_cleans_only_after_recovery(self):
        h=self.host(gate_name='md01',default=True);h.execute()
        self.assertEqual('PASS',h.result()['status']);self.assertGreaterEqual(h.clears,2)
        last_instrument=max(i for i,a in enumerate(h.commands) if 'instrument' in a)
        last_clear=max(i for i,a in enumerate(h.commands) if 'pm' in a and 'clear' in a)
        self.assertGreater(last_clear,last_instrument)

    def test_gradle_output_replaced_at_adb_open_installs_only_snapshot(self):
        for artifact in gate.APK_FILES:
            with self.subTest(artifact=artifact):
                h = self.host()
                original_run = h.run
                opened = []

                def replace_at_install(argv, **kwargs):
                    source = h.build_root / 'outputs/apk' / artifact
                    if argv[0] == 'adb' and 'install' in argv and pathlib.Path(argv[-1]).name == source.name:
                        path = pathlib.Path(argv[-1])
                        original = source.read_bytes()
                        source.write_bytes(b'B: uninspected replacement at ADB open')
                        opened.append((path, path.read_bytes(), original))
                    result = original_run(argv, **kwargs)
                    if argv[0] == 'adb' and 'sha256sum' in argv and opened:
                        if ('.test/' in argv[-1]) == artifact.startswith('androidTest/'):
                            result.stdout = hashlib.sha256(opened[0][1]).hexdigest().encode() + b'  base.apk\n'
                    return result

                h.run = replace_at_install
                error = None
                try:
                    h.execute()
                except RuntimeError as failure:
                    error = failure
                self.assertEqual(1, len(opened))
                path, installed, expected = opened[0]
                self.assertEqual(expected, installed, f'ADB opened the replaced Gradle APK; gate error: {error}')
                self.assertNotEqual(h.build_root / 'outputs/apk' / artifact, path)
                self.assertIsNone(error)
                self.assertTrue(path.is_absolute() and 'ž test' in str(path))
                result = h.result()
                self.assertEqual('PASS', result['installedArtifactVerification'])
                record = next(a for a in result['installationAttempts'] if a['path'] == str(path))
                self.assertEqual(result['installedApkSha256'][record['package']], record['sha256'])
                self.assertFalse(path.exists(), 'Owned snapshot remained after cleanup')

    def test_snapshot_replaced_at_adb_open_is_quarantined(self):
        h = self.host()
        original_run = h.run

        def replace_snapshot(argv, **kwargs):
            if argv[0] == 'adb' and 'install' in argv and not h.installs:
                path = pathlib.Path(argv[-1])
                original = path.read_bytes()
                try:
                    path.write_bytes(b'unverified APK')
                    return original_run(argv, **kwargs)
                finally:
                    path.write_bytes(original)
            return original_run(argv, **kwargs)

        h.run = replace_snapshot
        self.assertEqual(1, h.execute(cli=True))
        self.assertFalse(h.instrumented)
        self.assertEqual([gate.APP + '.test', gate.APP], h.uninstalls)
        self.assertEqual('installed-artifact-check', h.result()['errors'][0]['phase'])

    def test_quarantine_failure_preserves_integrity_error(self):
        h = self.host(bad_installed_hash=gate.APP, fail_uninstall=gate.APP)
        self.assertEqual(1, h.execute(cli=True))
        self.assertFalse(h.instrumented)
        result = h.result()
        self.assertEqual('installed-artifact-check', result['errors'][0]['phase'])
        self.assertTrue(any('CRITICAL: quarantine failed' in e for e in result['cleanupErrors']))
        self.assertEqual('UNVERIFIED', result['quarantine'][gate.APP])
        self.assertEqual('ABSENT', result['quarantine'][gate.APP + '.test'])

    def test_console_port_inspection_error_blocks_cleanup_success(self):
        h = self.host()
        original_run = h.run

        def fail_after_emulator_stops(argv, **kwargs):
            if argv[0] == 'powershell.exe' and h.emulator.returncode is not None:
                self.assertIn('Get-NetTCPConnection -ErrorAction Stop', argv[-1])
                return subprocess.CompletedProcess(argv, 1, b'', b'Port inspection failed')
            return original_run(argv, **kwargs)

        h.run = fail_after_emulator_stops
        self.assertEqual(1, h.execute(cli=True))
        self.assertIn('Private workspace cleanup failed: RuntimeError', h.result()['cleanupErrors'])

    def test_unowned_or_preexisting_device_is_never_uninstalled(self):
        for fault in ({'occupied_serial': True}, {'preexisting_package': gate.APP}, {'lose_ownership': True}):
            with self.subTest(fault=fault):
                h = self.host(**fault)
                self.assertEqual(1, h.execute(cli=True))
                self.assertFalse(h.uninstalls)
                self.assertFalse(h.instrumented)

        h = self.host()
        with patch.dict(os.environ, {'ADB_SERVER_SOCKET': 'tcp:untrusted.invalid:5037'}):
            self.assertEqual(1, h.execute(cli=True))
        self.assertFalse(any(command[0] == 'adb' for command in h.commands))

    def test_wrong_avd_identity_prevents_apk_install(self):
        h = self.host(avd_name='OtherProject_API_37')
        self.assertEqual(1, h.execute(cli=True))
        self.assertFalse(h.installs)
        self.assertFalse(h.instrumented)
        self.assertEqual('emulator-preflight', h.result()['errors'][0]['phase'])

    def test_unreadable_installed_identity_quarantines_both_packages(self):
        h = self.host()
        original_run = h.run

        def deny_installed_path(argv, **kwargs):
            result = original_run(argv, **kwargs)
            if argv[0] == 'adb' and 'pm' in argv and 'path' in argv:
                result.returncode = 1
            return result

        h.run = deny_installed_path
        self.assertEqual(1, h.execute(cli=True))
        self.assertEqual('installed-artifact-check', h.result()['errors'][0]['phase'])
        self.assertEqual([gate.APP + '.test', gate.APP], h.uninstalls)
        self.assertFalse(h.instrumented)

    def test_missing_or_unreadable_snapshot_fails_before_install(self):
        for missing in (True, False):
            with self.subTest(missing=missing):
                h = self.host()
                original_hash = gate.file_hash

                def hash_file(path):
                    if 'apk-snapshot' in path.parts and h.spawned and not missing:
                        raise PermissionError('host unreadable snapshot')
                    return original_hash(path)

                if missing:
                    popen = h.popen

                    def remove_snapshot(*args, **kwargs):
                        result = popen(*args, **kwargs)
                        if '-avd' not in args[0]:
                            next(h.root.glob('.cache/*/gate-*/private/apk-snapshot/outputs/apk/debug/app-debug.apk')).unlink()
                        return result

                    h.popen = remove_snapshot
                with patch.object(gate, 'file_hash', hash_file):
                    self.rejected(h)

    def test_snapshot_preparation_and_partial_install_interruptions_fail(self):
        h = self.host()
        with patch.object(gate.shutil, 'copyfile', side_effect=KeyboardInterrupt):
            self.assertEqual(1, h.execute(cli=True))
        self.assertEqual('snapshot-preparation', h.result()['errors'][0]['phase'])
        self.assertFalse(h.installs)

        h = self.host()
        original_run = h.run

        def interrupt_install(argv, **kwargs):
            result = original_run(argv, **kwargs)
            if argv[0] == 'adb' and 'install' in argv and len(h.installs) == 2:
                raise KeyboardInterrupt
            return result

        h.run = interrupt_install
        self.assertEqual(1, h.execute(cli=True))
        self.assertEqual('install', h.result()['errors'][0]['phase'])
        self.assertFalse(h.instrumented)
        self.assertEqual({}, h.installed_bytes)


if __name__ == '__main__':
    unittest.main()
