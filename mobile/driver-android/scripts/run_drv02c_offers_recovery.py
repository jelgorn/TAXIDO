"""Original offer recovery entry point, using the shared verified APK/fixture owner."""
import argparse
import pathlib
import subprocess
import sys


def main(serial, operation):
    return subprocess.run([sys.executable, '-B', str(pathlib.Path(__file__).with_name('run_integration_gate.py')),
                           '--gate', 'drv02c', '--serial', serial, '--operation', operation]).returncode


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    parser.add_argument('--operation', required=True, choices=('ACCEPT', 'DECLINE'))
    args = parser.parse_args()
    raise SystemExit(main(args.serial, args.operation))
