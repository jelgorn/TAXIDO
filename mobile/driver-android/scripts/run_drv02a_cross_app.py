"""Run the existing real Android/AD03 cross-app flow into a DRV-02A evidence folder."""
import argparse
import importlib.util
import pathlib
import shutil

ROOT = pathlib.Path(__file__).resolve().parents[3]

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--customer', required=True)
    parser.add_argument('--driver', required=True)
    args = parser.parse_args()
    spec = importlib.util.spec_from_file_location('i25_runner', ROOT / 'mobile/customer-android/scripts/run_cust03_cross_app.py')
    runner = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runner)
    runner.FOLDER = ROOT / '.cache/drv02a/c'
    runner.FOLDER.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ROOT / '.cache/cust03/c/device-fixture.json', runner.FOLDER / 'device-fixture.json')
    runner.OUT = ROOT / 'docs/design/drv02a-evidence'
    runner.main(args.customer, args.driver)
