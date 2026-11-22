"""Original I22/COMPLETE A-B entry point, using the shared verified APK/fixture owner."""
import argparse
import pathlib
import subprocess
import sys


def main(serial):
    return subprocess.run([sys.executable, '-B', str(pathlib.Path(__file__).with_name('run_integration_gate.py')),
                           '--gate', 'i22', '--serial', serial]).returncode


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    raise SystemExit(main(parser.parse_args().serial))
