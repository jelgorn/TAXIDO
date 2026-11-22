"""Developer-only emulator GPS. No APK, permission, booking or database writes."""
import argparse
import bisect
from datetime import datetime
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import time
import urllib.request
import xml.etree.ElementTree as ET

from run_integration_gate import APP, ROOT, config_fields, isolated_config


def distance(a, b):
    lat1, lat2 = map(math.radians, (a[0], b[0]))
    h = math.sin((lat2-lat1)/2)**2 + math.cos(lat1)*math.cos(lat2)*math.sin(math.radians(b[1]-a[1])/2)**2
    return 12742000 * math.asin(min(1, math.sqrt(h)))


def coordinate(lat, lon):
    point = (float(lat), float(lon))
    if not all(map(math.isfinite, point)) or not (-90 <= point[0] <= 90 and -180 <= point[1] <= 180):
        raise ValueError('Neplatné GPS súradnice.')
    return point


def parse_route(path):
    data = Path(path).read_bytes()
    if len(data) > 10_000_000 or b'<!DOCTYPE' in data.upper() or b'<!ENTITY' in data.upper() or b'\0' in data:
        raise ValueError('Trasa musí byť obyčajné UTF-8 XML do 10 MB, bez DTD.')
    root = ET.fromstring(data)
    tag = lambda node: node.tag.split('}')[-1]
    points, times = [], []
    if tag(root) == 'gpx':
        segments = [n for n in root.iter() if tag(n) in ('trkseg', 'rte')]
        if len(segments) != 1:
            raise ValueError('Vyberte jednu súvislú GPX track segment alebo route, nie waypointy.')
        for n in segments[0]:
            if tag(n) not in ('trkpt', 'rtept'):
                continue
            points.append(coordinate(n.attrib['lat'], n.attrib['lon']))
            stamps = [c.text for c in n if tag(c) == 'time']
            times.append(stamps[0] if stamps else None)
    elif tag(root) == 'kml':
        lines = [n for n in root.iter() if tag(n) in ('LineString', 'Track')]
        if len(lines) != 1:
            raise ValueError('KML musí obsahovať jednu LineString alebo gx:Track.')
        line = lines[0]
        if tag(line) == 'Track':
            for n in line:
                if tag(n) == 'coord':
                    lon, lat, *_ = n.text.split()
                    points.append(coordinate(lat, lon))
                elif tag(n) == 'when':
                    times.append(n.text)
        else:
            coords = [n for n in line if tag(n) == 'coordinates']
            if len(coords) != 1:
                raise ValueError('Chýbajú KML coordinates.')
            for value in coords[0].text.split():
                lon, lat, *_ = value.split(',')
                points.append(coordinate(lat, lon))
    else:
        raise ValueError('Podporované sú iba GPX a KML.')
    if not 2 <= len(points) <= 100_000:
        raise ValueError('Trasa potrebuje 2 až 100000 bodov.')
    lengths = [distance(a, b) for a, b in zip(points, points[1:])]
    if max(lengths) > 500 or sum(lengths) == 0:
        raise ValueError('Trasa je prázdna alebo príliš riedka (úsek nad 500 m). Dodajte cestnú geometriu.')
    if any(t is not None for t in times):
        if len(times) != len(points) or not all(times):
            raise ValueError('Časy musia byť prítomné vo všetkých bodoch alebo v žiadnom.')
        dates = [datetime.fromisoformat(t.replace('Z', '+00:00')) for t in times]
        if any(t.tzinfo is None for t in dates):
            raise ValueError('GPX/KML časy potrebujú časové pásmo.')
        seconds = [(t-dates[0]).total_seconds() for t in dates]
        if any(b <= a for a, b in zip(seconds, seconds[1:])):
            raise ValueError('Časy musia striktne narastať.')
    else:
        seconds = [0]
        for length in lengths:
            seconds.append(seconds[-1] + max(.1, length/10))  # 36 km/h without recorded timing
    return points, seconds


class Emulator:
    def __init__(self, serial, sdk, private, ride_tracking=False):
        if not re.fullmatch(r'emulator-[0-9]+', serial):
            raise ValueError('Povolený je iba explicitný emulator serial, nie fyzické zariadenie.')
        if any(os.environ.get(k) for k in ('ADB_SERVER_SOCKET', 'ANDROID_ADB_SERVER_ADDRESS', 'ANDROID_ADB_SERVER_PORT', 'ADB_SERVER_PORT')):
            raise ValueError('Vzdialený/custom ADB server je zakázaný.')
        self.serial, self.sdk, self.private = serial, Path(sdk), Path(private)
        self.adb = self.sdk/'platform-tools/adb.exe'
        self.run_name = None
        self.ride_tracking = ride_tracking

    def command(self, args):
        result = subprocess.run([str(x) for x in args], capture_output=True, timeout=15,
                                creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0)
        if result.returncode:
            raise RuntimeError('Lokálna kontrola ADB/APK zlyhala; surový výstup je potlačený.')
        return result.stdout.decode('utf-8', errors='replace').strip()

    def adb_call(self, *args):
        return self.command([self.adb, '-s', self.serial, *args])

    def guard(self):
        if self.adb_call('get-state') != 'device' or self.adb_call('emu', 'avd', 'name').split() != ['TAXIDO_API_37', 'OK']:
            raise RuntimeError('Vyžaduje sa spustený TAXIDO_API_37.')
        if self.adb_call('shell', 'getprop', 'ro.kernel.qemu') != '1' or self.adb_call('shell', 'getprop', 'ro.build.version.sdk') != '37':
            raise RuntimeError('Cieľ nie je API 37 Android Emulator.')
        reverses = [r.split()[-2:] for r in self.adb_call('reverse', '--list').splitlines()]
        if ['tcp:18130', 'tcp:18160'] not in reverses:
            raise RuntimeError('Chýba lokálne demo adb reverse tcp:18130 tcp:18160.')
        if self.run_name != (self.private/'active-run.txt').read_text().strip():
            raise RuntimeError('Lokálne demo sa zmenilo alebo skončilo. Znova overte cieľ.')

    def connect(self):
        self.run_name = (self.private/'active-run.txt').read_text().strip()
        if not re.fullmatch(r'run-[a-f0-9]{32}', self.run_name):
            raise RuntimeError('Neplatný lokálny demo run.')
        self.guard()
        ready = json.loads((self.private/self.run_name/'ready.json').read_text())
        request = urllib.request.Request('http://127.0.0.1:18161/demo01/identity', data=b'',
                                         headers={'X-Fixture-Key': ready['controlKey']})
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=5) as response:
            identity = json.load(response)
        if identity.get('migration') not in (31, 32, 33, 35):
            raise RuntimeError('Nepotvrdený lokálny demo backend.')
        apk = ROOT/'mobile/driver-android/app/build/outputs/apk/debug/app-debug.apk'
        analyzer = self.sdk/'cmdline-tools/latest/bin/apkanalyzer.bat'
        values = config_fields(self.command([analyzer, 'dex', 'code', '--class', 'eu.taxido.mobile.BuildConfig', apk]), packaged=True)
        isolated_config(values, ride_tracking=self.ride_tracking)
        installed = self.adb_call('shell', 'pm', 'path', APP).splitlines()
        if len(installed) != 1 or not installed[0].startswith('package:/data/app/'):
            raise RuntimeError('Očakávaný jeden nainštalovaný debug APK.')
        digest = self.adb_call('shell', 'sha256sum', installed[0][8:]).split()[0]
        if digest != hashlib.sha256(apk.read_bytes()).hexdigest():
            raise RuntimeError('Nainštalovaný APK sa nezhoduje s overeným lokálnym debug buildom.')

    def fix(self, point):
        self.guard()
        lat, lon = coordinate(*point)
        result = self.adb_call('emu', 'geo', 'fix', f'{lon:.7f}', f'{lat:.7f}', '0', '10')
        if result.split() != ['OK']:
            raise RuntimeError('Emulátor odmietol GPS fix.')


class Playback:
    def __init__(self, points, seconds, send, clock=time.monotonic):
        self.points, self.seconds, self.send, self.clock = points, seconds, send, clock
        self.state, self.elapsed, self.speed = 'STOPPED', 0., 1.
        self.last = clock()

    def position(self):
        i = min(bisect.bisect_right(self.seconds, self.elapsed)-1, len(self.points)-2)
        fraction = (self.elapsed-self.seconds[i])/(self.seconds[i+1]-self.seconds[i])
        return tuple(a+(b-a)*fraction for a, b in zip(self.points[i], self.points[i+1]))

    def action(self, action, speed=1):
        if action == 'stop':
            self.state = 'STOPPED'
            return
        if action == 'hold':
            self.elapsed, self.state = 0., 'HOLD'
        elif action == 'start':
            if self.state != 'HOLD':
                raise ValueError('Najprv nastavte vodiča na začiatok trasy.')
            if not math.isfinite(speed) or not .1 <= speed <= 10:
                raise ValueError('Rýchlosť musí byť 0.1 až 10×.')
            self.speed, self.state = speed, 'DRIVING'
        elif action == 'pause' and self.state == 'DRIVING':
            self.state = 'PAUSED'
        elif action == 'resume' and self.state == 'PAUSED':
            self.state = 'DRIVING'
        else:
            raise ValueError('Táto akcia nie je dostupná v aktuálnom stave.')
        self.last = self.clock()

    def tick(self):
        if self.state not in ('HOLD', 'DRIVING', 'PAUSED'):
            return
        now = self.clock()
        # Cap delayed host ticks: a blocked ADB call must not teleport the driver ahead.
        if self.state == 'DRIVING':
            self.elapsed = min(self.seconds[-1], self.elapsed + min(3, max(0, now-self.last))*self.speed)
        self.last = now
        try:
            self.send(self.position())
        except Exception:
            self.state = 'STOPPED'
            raise
        if self.elapsed >= self.seconds[-1]:
            self.state = 'FINISHED'


def main():
    import tkinter as tk
    from tkinter import filedialog, messagebox, ttk
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', default='emulator-5554')
    parser.add_argument('--sdk', default=os.environ.get('ANDROID_HOME', 'C:/Android/Sdk'))
    parser.add_argument('--ride-tracking', action='store_true', help='Require the existing explicit debug/UAT ride tracking build.')
    args = parser.parse_args()
    emulator = Emulator(args.serial, args.sdk, 'C:/Temp/taxido-persistent-demo', args.ride_tracking)
    window = tk.Tk(); window.title('TAXIDO • Simulované GPS • iba lokálne demo')
    player = None
    status = tk.StringVar(value='STOPPED • vyberte vlastnú cestnú GPX/KML trasu')
    speed = tk.StringVar(value='1')

    def perform(action):
        nonlocal player
        try:
            if action == 'select':
                if player:
                    player.action('stop')
                path = filedialog.askopenfilename(filetypes=[('GPS trasy', '*.gpx *.kml')])
                if not path:
                    return
                if Path(path).resolve().is_relative_to(ROOT.resolve()):
                    raise ValueError('Súkromné trasy ukladajte mimo Git repozitára.')
                points, seconds = parse_route(path)
                player = Playback(points, seconds, emulator.fix)
                status.set(f'STOPPED • {len(points)} bodov • {seconds[-1]:.0f} s pri 1×')
            elif action == 'status':
                emulator.connect()
                status.set(f'TAXIDO_API_37 / {args.serial} / lokálny debug APK overený • '+(player.state if player else 'bez trasy'))
            elif player:
                if action == 'hold':
                    emulator.connect()
                player.action(action, float(speed.get()) if action == 'start' else 1)
                player.tick()
                status.set(player.state)
            else:
                raise ValueError('Najprv vyberte GPX/KML trasu.')
        except Exception as error:
            if player:
                player.action('stop')
            status.set('STOPPED • chyba; žiadne ďalšie injekcie')
            messagebox.showerror('Simulátor zastavený', str(error) if isinstance(error, (ValueError, RuntimeError)) else 'Lokálna kontrola zlyhala. Skontrolujte demo, SDK a trasu; citlivé diagnostiky sa nevypisujú.')

    def update():
        if player and player.state in ('HOLD', 'DRIVING', 'PAUSED'):
            try:
                player.tick()
                status.set(f'{player.state} • {player.elapsed:.1f} / {player.seconds[-1]:.1f} s • {player.speed:g}×')
            except Exception:
                player.action('stop')
                status.set('STOPPED • cieľ alebo ADB zlyhal; znova overte lokálne demo')
        window.after(1000, update)

    def close():
        if player:
            player.action('stop')
        window.destroy()

    ttk.Label(window, text='Simuluje pohyb emulátora. Consent a kroky jazdy potvrdzujte v APK.', padding=12).pack()
    for label, action in [('1. Vybrať GPX/KML', 'select'), ('2. Nastaviť začiatok / držať čerstvé GPS', 'hold'),
                          ('3. Začať jazdu', 'start'), ('4. Pozastaviť pohyb', 'pause'), ('5. Pokračovať', 'resume'),
                          ('6. Zastaviť GPS injekcie', 'stop'), ('7. Overiť cieľ / stav', 'status')]:
        ttk.Button(window, text=label, command=lambda a=action: perform(a)).pack(fill='x', padx=12, pady=3)
    ttk.Label(window, text='Násobok rýchlosti (1× = časy súboru, inak 36 km/h):').pack()
    ttk.Entry(window, textvariable=speed).pack()
    ttk.Label(window, textvariable=status, padding=12).pack()
    window.protocol('WM_DELETE_WINDOW', close)
    window.after(1000, update)
    try:
        window.mainloop()
    finally:
        if player:
            player.action('stop')


if __name__ == '__main__':
    main()
