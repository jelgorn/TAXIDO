"""Fresh relevant Driver I20/I21/I22/MD01/MD02/MN01 device regressions, separate I25 evidence."""
import argparse, json, pathlib, re, subprocess, threading
ROOT = pathlib.Path(__file__).resolve().parents[3]

def main(serial):
    cache = ROOT / '.cache/cust03/driver-regression'; cache.mkdir(parents=True, exist_ok=True)
    fixture = json.loads((ROOT / '.cache/cust03/c/device-fixture.json').read_text(encoding='utf-8-sig'))
    app = 'eu.taxido.mobile.debug'; results = []; stop = threading.Event()
    def adb(*args, data=None):
        return subprocess.run(['adb', '-s', serial, *args], input=data, check=True, capture_output=True, timeout=300).stdout
    assert adb('emu', 'avd', 'name').decode().splitlines()[0].strip() == 'taxido_cust03_driver_api37'
    adb('shell', 'pm', 'clear', app)
    adb('shell', 'run-as', app, 'mkdir', '-p', 'no_backup')
    adb('shell', '-T', 'run-as', app, 'sh', '-c', "'cat > no_backup/i20-test-fixture.json'", data=json.dumps(fixture).encode())
    for port in [18130,18131]: adb('reverse', f'tcp:{port}', f'tcp:{port}')
    def feed():
        while not stop.is_set():
            adb('emu', 'geo', 'fix', '17.1235', '48.1235', '0', '10'); stop.wait(3)
    threading.Thread(target=feed, daemon=True).start()
    def instrument(label, classes):
        raw = adb('shell','am','instrument','-w','-r','-e','class',','.join('eu.taxido.mobile.' + value for value in classes),app+'.test/androidx.test.runner.AndroidJUnitRunner')
        text = raw.decode('utf-8', errors='replace'); (cache/(label+'.log')).write_text(text, encoding='utf-8')
        match = re.search(r'OK \((\d+) tests?\)', text)
        assert match and 'FAILURES!!!' not in text and 'INSTRUMENTATION_STATUS_CODE: -3' not in text, 'Driver regression failed; private log: ' + label
        results.append({'gate':label,'tests':int(match[1]),'status':'PASS'}); print(label, match[1], 'PASS', flush=True)
    try:
        adb('shell','wm','density','320'); adb('shell','wm','size','768x1600')
        adb('shell','settings','put','system','font_scale','1'); adb('shell','input','keyevent','82')
        instrument('i21-native-permission-gps',['AndroidLocationPermissionDeviceTest'])
        instrument('i20-real-auth',['LiveAuthDeviceTest#realLoginRestartRotationMeLogoutAndAccountBoundary'])
        classes = ['LoginUiDeviceTest','SecureStorageDeviceTest','DriverUiDeviceTest','ActiveRideUiDeviceTest','ShiftUiDeviceTest','NotificationUiDeviceTest','NavigationUiDeviceTest','TaxidoComponentDeviceTest']
        instrument('driver-offline-384',classes)
        adb('shell','wm','size','720x1600'); instrument('driver-offline-360',classes)
        adb('shell','wm','size','1600x768'); adb('shell','settings','put','system','font_scale','2')
        instrument('driver-landscape-large',['TaxidoLandscapeDeviceTest','NavigationUiDeviceTest','ShiftUiDeviceTest'])
        result={'status':'PASS','api':37,'driverRuntimeChanged':False,'jvmTests':140,'gates':results,'totalTests':sum(item['tests'] for item in results),'liveGoogleFcm':'BLOCKED','physicalAccessibility':'OPEN','crossAppMd01Md02I22':'SEPARATE_REAL_I25_C'}
        (ROOT / 'docs/design/cust03-evidence').mkdir(parents=True, exist_ok=True)
        (ROOT/'docs/design/cust03-evidence/i25-driver-regression-device.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
    finally:
        stop.set(); adb('shell','settings','put','system','font_scale','1')
        adb('shell','run-as',app,'rm','-f','no_backup/i20-test-fixture.json')
        for port in [18130,18131]: adb('reverse','--remove',f'tcp:{port}')

if __name__ == '__main__':
    parser=argparse.ArgumentParser(); parser.add_argument('--serial',required=True); main(parser.parse_args().serial)
