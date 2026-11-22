import importlib.util
import pathlib
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import run_device_tests as runner


class ScreenshotPolicyTest(unittest.TestCase):
    def test_default_and_opt_in_execute_same_assertions(self):
        for capture, failed in ((False, False), (True, False), (False, True)):
            with self.subTest(capture=capture, failed=failed), tempfile.TemporaryDirectory() as directory:
                root = pathlib.Path(directory)
                for name in ('debug/app-debug.apk', 'androidTest/debug/app-debug-androidTest.apk'):
                    path = root / 'mobile/driver-android/app/build/outputs/apk' / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(b'test APK')
                calls = []

                def command(argv, **kwargs):
                    calls.append(argv)
                    output = b''
                    if 'instrument' in argv:
                        output = b'FAILURES!!!' if failed else b'OK (1 test)'
                        index = argv.index('captureScreenshots')
                        self.assertEqual(str(capture).lower(), argv[index + 1])
                    elif argv[-1] == 'font_scale': output = b'1'
                    elif argv[-2:] == ['wm', 'size']: output = b'Physical size: 1080x1920'
                    elif 'ls' in argv: output = b'driver-ui-synthetic.png\ndrv02c-synthetic.png\n../../unrelated.png'
                    elif 'exec-out' in argv: output = b'\x89PNG\r\n\x1a\nsynthetic-test-bytes'
                    return subprocess.CompletedProcess(argv, 0, output)

                with patch.object(runner, 'ROOT', root), patch.object(runner, 'CACHE', root / 'evidence'), \
                     patch.object(runner.subprocess, 'run', command):
                    if failed:
                        with self.assertRaises(AssertionError): runner.main('emulator-9998', capture)
                    else: runner.main('emulator-9998', capture)
                self.assertEqual(1 if failed else 3, sum('instrument' in argv for argv in calls))
                self.assertEqual(capture, any('exec-out' in argv for argv in calls))
                self.assertEqual(2 if capture else 0, len(list(root.rglob('*.png'))))

    def test_driver_ds01_forwards_explicit_opt_in(self):
        source = pathlib.Path(__file__).resolve().parents[3] / 'docs/design/run_ds01_device.py'
        spec = importlib.util.spec_from_file_location('ds01_policy_test', source)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        for capture in (False, True):
            with self.subTest(capture=capture), patch.object(runner, 'main', return_value='done') as main, \
                 patch.object(importlib.util, 'module_from_spec', return_value=runner), \
                 patch.object(importlib.machinery.SourceFileLoader, 'exec_module'):
                result = module.run_gate('emulator-9998', 'driver', capture_screenshots=True) if capture else module.run_gate('emulator-9998', 'driver')
                self.assertEqual('done', result)
                main.assert_called_once_with('emulator-9998', capture)


if __name__ == '__main__':
    unittest.main()
