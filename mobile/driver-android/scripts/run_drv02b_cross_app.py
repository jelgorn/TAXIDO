"""Run the unchanged I25-C Android/Spring flow with either real race winner on this checkout's APKs."""
import argparse
import importlib.util
import json
import os
import pathlib
import shutil
import subprocess
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[3]


def main(customer, driver, race):
    cache = ROOT / '.cache/drv02b' / ('cross-app-' + race.lower())
    out = ROOT / 'docs/design/drv02b-evidence' / ('cross-app-' + race.lower())
    cache.mkdir(parents=True, exist_ok=True)
    out.mkdir(parents=True, exist_ok=True)
    manifest = ROOT / '.cache/cust03/c/device-fixture.json'
    assert not manifest.exists(), 'An existing cross-app fixture must not be overwritten'
    env = dict(os.environ, TAXIDO_D1_TECH='yes', TAXIDO_I25_C_FIXTURE='yes',
               JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\\Android')
    env.pop('TAXIDO_I25_C_ACCEPT_FIRST', None)
    env.pop('TAXIDO_I25_C_CANCEL_FIRST', None)
    env['TAXIDO_I25_C_' + race + '_FIRST'] = 'yes'
    dependencies = (ROOT / 'backend/target/drv02b-classpath.txt').read_text(encoding='utf-8').strip()
    assert all(pathlib.Path(p).is_file() for p in dependencies.split(';')), 'Regenerate the local fixture classpath'
    classpath = 'target/test-classes;target/classes;' + dependencies
    fixture = None
    passed = False
    with (cache / 'fixture.log').open('wb') as log:
        process = subprocess.Popen([str(pathlib.Path(env['JAVA_HOME']) / 'bin/java.exe'), '-cp', classpath,
                                    'eu.taxido.backend.AndroidCrossAppFixture'], cwd=ROOT / 'backend', env=env,
                                   stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            deadline = time.monotonic() + 90
            while not manifest.exists():
                assert process.poll() is None and time.monotonic() < deadline, 'Cross-app fixture startup failed; private log available'
                time.sleep(.25)
            fixture = json.loads(manifest.read_text())
            shutil.copyfile(manifest, cache / 'device-fixture.json')
            spec = importlib.util.spec_from_file_location('i25_runner', ROOT / 'mobile/customer-android/scripts/run_cust03_cross_app.py')
            runner = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(runner)
            runner.FOLDER = cache
            runner.OUT = out
            runner.main(customer, driver)
            passed = True
        finally:
            if fixture:
                request = urllib.request.Request('http://127.0.0.1:18131/shutdown', method='POST',
                    headers={'Authorization': 'Bearer ' + fixture['controlKey']})
                with urllib.request.urlopen(request, timeout=30):
                    pass
            else:
                process.terminate()
            process.wait(timeout=45)
            if passed:
                result = json.loads((ROOT / '.cache/cust03/c/server-results.json').read_text())
                assert result['raceWinner'] == race
                (out / 'server-results.json').write_text(json.dumps(result, indent=2) + '\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--customer', required=True)
    parser.add_argument('--driver', required=True)
    parser.add_argument('--race', required=True, choices=['ACCEPT', 'CANCEL'])
    args = parser.parse_args()
    main(args.customer, args.driver, args.race)
