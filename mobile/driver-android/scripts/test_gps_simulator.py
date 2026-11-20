import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from gps_simulator import Emulator, Playback, parse_route, coordinate


class RouteTest(unittest.TestCase):
    def parse(self, xml):
        with tempfile.TemporaryDirectory() as directory:
            p = Path(directory)/'route.xml'; p.write_text(xml, encoding='utf-8')
            return parse_route(p)

    def test_gpx_and_kml_order_and_default_speed(self):
        for xml in ['<gpx><trk><trkseg><trkpt lat="48.1" lon="17.1"/><trkpt lat="48.1001" lon="17.1002"/></trkseg></trk></gpx>',
                    '<kml><Placemark><LineString><coordinates>17.1,48.1,0 17.1002,48.1001,0</coordinates></LineString></Placemark></kml>']:
            points, seconds = self.parse(xml)
            self.assertEqual(points, [(48.1,17.1),(48.1001,17.1002)])
            self.assertAlmostEqual(seconds[-1], 1.859, delta=.01)

    def test_timestamp_gpx_and_gx_track(self):
        gpx = '<gpx><rte><rtept lat="48.1" lon="17.1"><time>2026-01-01T00:00:00Z</time></rtept><rtept lat="48.1001" lon="17.1"><time>2026-01-01T00:00:10Z</time></rtept></rte></gpx>'
        self.assertEqual(self.parse(gpx)[1], [0,10])
        kml = '<kml xmlns:gx="http://www.google.com/kml/ext/2.2"><gx:Track><when>2026-01-01T00:00:00Z</when><when>2026-01-01T00:00:10Z</when><gx:coord>17.1 48.1 0</gx:coord><gx:coord>17.1 48.1001 0</gx:coord></gx:Track></kml>'
        self.assertEqual(self.parse(kml)[1], [0,10])
        for bad in [gpx.replace('00:00:10Z','00:00:00Z'), gpx.replace('<time>2026-01-01T00:00:10Z</time>',''), gpx.replace('Z','')]:
            with self.assertRaises(ValueError): self.parse(bad)

    def test_invalid_geography_segments_sparse_and_entities(self):
        for point in [('nan',0),(0,'inf'),(91,0),(0,181)]:
            with self.assertRaises(ValueError): coordinate(*point)
        for xml in ['<gpx><trkseg/><trkseg/></gpx>', '<gpx><wpt lat="48" lon="17"/></gpx>', '<kml><LineString/><LineString/></kml>',
                    '<gpx><rte><rtept lat="48" lon="17"/><rtept lat="49" lon="18"/></rte></gpx>',
                    '<!DOCTYPE gpx [<!ENTITY x "bad">]><gpx/>']:
            with self.assertRaises(ValueError): self.parse(xml)


class PlaybackTest(unittest.TestCase):
    def setUp(self):
        self.now=0; self.sent=[]
        self.player=Playback([(48,17),(48.001,17.001)], [0,10], self.sent.append, lambda:self.now)

    def test_hold_speed_pause_resume_stop_and_destination(self):
        p=self.player
        with self.assertRaises(ValueError): p.action('start')
        p.action('hold');p.tick(); self.assertEqual(self.sent[-1], (48,17))
        p.action('start',2);self.now=2;p.tick();self.assertEqual(p.elapsed,4)
        self.assertAlmostEqual(self.sent[-1][0],48.0004)
        p.action('pause');self.now=20;p.tick(); self.assertEqual(p.elapsed,4)
        p.action('resume');self.now=22;p.tick();self.assertEqual(p.elapsed,8)
        self.now=24;p.tick();self.assertEqual(p.state,'FINISHED');self.assertEqual(self.sent[-1],(48.001,17.001))
        count=len(self.sent);self.now=100;p.tick();self.assertEqual(len(self.sent),count)
        p.action('hold');p.tick();p.action('stop');count=len(self.sent);p.tick();self.assertEqual(len(self.sent),count)

    def test_interruption_stops_and_host_delay_does_not_teleport(self):
        p=self.player;p.action('hold');p.action('start');self.now=100;p.tick();self.assertEqual(p.elapsed,3)
        def fail(point):raise RuntimeError('disconnected')
        p.send=fail
        with self.assertRaises(RuntimeError):p.tick()
        self.assertEqual(p.state,'STOPPED');p.tick()

    def test_speed_bounds(self):
        for speed in [0,-1,11,float('nan'),float('inf')]:
            self.player.action('hold')
            with self.assertRaises(ValueError): self.player.action('start',speed)


class TargetTest(unittest.TestCase):
    def test_tracking_requires_explicit_expected_build(self):
        from test_integration_gate import CONFIG
        from gps_simulator import isolated_config
        values = dict(CONFIG, RIDE_TRACKING_ENABLED=True)
        with self.assertRaises(RuntimeError): isolated_config(values)
        isolated_config(values, ride_tracking=True)
        with self.assertRaises(RuntimeError): isolated_config(CONFIG, ride_tracking=True)

    def emulator(self):
        return Emulator('emulator-5554','C:/Android/Sdk','C:/private')

    def replies(self,*args):
        return {('get-state',):'device',('emu','avd','name'):'TAXIDO_API_37\nOK',
                ('shell','getprop','ro.kernel.qemu'):'1',('shell','getprop','ro.build.version.sdk'):'37',
                ('reverse','--list'):'emulator-5554 tcp:18130 tcp:18160'}.get(args,'OK')

    def test_physical_rejected_before_adb(self):
        with patch('gps_simulator.subprocess.run') as run:
            for serial in ['R58M123','', '127.0.0.1:5555']:
                with self.assertRaises(ValueError): Emulator(serial,'sdk','private')
            run.assert_not_called()

    def test_identity_reverse_run_and_longitude_first(self):
        e=self.emulator();e.run_name='run-test';commands=[]
        def adb(*args):commands.append(args);return self.replies(*args)
        with patch.object(e,'adb_call',side_effect=adb),patch('pathlib.Path.read_text',return_value='run-test'):
            e.fix((48.1,17.1))
            self.assertEqual(commands[-1],('emu','geo','fix','17.1000000','48.1000000','0','10'))
        for key,bad in [(('get-state',),'offline'),(('emu','avd','name'),'OTHER\nOK'),(('shell','getprop','ro.kernel.qemu'),'0'),(('shell','getprop','ro.build.version.sdk'),'36'),(('reverse','--list'),'tcp:18130 tcp:443')]:
            with patch.object(e,'adb_call',side_effect=lambda *a:bad if a==key else self.replies(*a)),patch('pathlib.Path.read_text',return_value='run-test'):
                with self.assertRaises(RuntimeError):e.fix((48.1,17.1))
        with patch.object(e,'adb_call',side_effect=self.replies),patch('pathlib.Path.read_text',return_value='changed'):
            with self.assertRaises(RuntimeError):e.guard()

    def test_production_apk_and_installed_mismatch_rejected(self):
        import io,json
        from test_integration_gate import CONFIG
        for production,version in ((True,31),(False,31),(True,33),(False,33),(True,35),(False,35)):
            e=self.emulator()
            values=dict(CONFIG, API_BASE_URL='https://production.invalid' if production else 'http://127.0.0.1:18130')
            def adb(*args):
                if args[:3]==('shell','pm','path'):return 'package:/data/app/test/base.apk'
                return 'wronghash  /data/app/test/base.apk'
            with patch.object(e,'guard'),patch.object(e,'adb_call',side_effect=adb),patch.object(e,'command',return_value='dex'),patch('gps_simulator.config_fields',return_value=values) as fields,patch('pathlib.Path.read_text',side_effect=['run-'+'a'*32,json.dumps({'controlKey':'synthetic-control-no-access'})]),patch('pathlib.Path.read_bytes',return_value=b'apk'),patch('urllib.request.OpenerDirector.open',return_value=io.BytesIO(json.dumps({'migration':version}).encode())):
                with self.assertRaises(RuntimeError):e.connect()
                fields.assert_called_once()

    def test_unknown_database_schema_is_rejected_before_apk_checks(self):
        import io,json
        e=self.emulator()
        with patch.object(e,'guard'),patch('gps_simulator.config_fields') as fields,patch('pathlib.Path.read_text',side_effect=['run-'+'a'*32,json.dumps({'controlKey':'synthetic-control-no-access'})]),patch('urllib.request.OpenerDirector.open',return_value=io.BytesIO(b'{"migration":34}')):
            with self.assertRaisesRegex(RuntimeError,'Nepotvrdený lokálny demo backend'):e.connect()
            fields.assert_not_called()

    def test_custom_adb_rejected(self):
        with patch.dict('os.environ',{'ADB_SERVER_SOCKET':'tcp:remote:5037'}):
            with self.assertRaises(ValueError):self.emulator()


if __name__=='__main__':unittest.main()
