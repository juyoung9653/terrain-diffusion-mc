"""Fresh-seed CLI, scene alignment, and local UI checks with no game, models or save files."""
import contextlib
from http.client import HTTPConnection
import io
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import Mock, patch

import numpy as np

from tools.realism.atlas.voxels import encode
from tools.realism.sim.fresh import Request, generate, parse_seed, snapshot
from tools.realism.sim.run import build, options
from tools.realism.sim.studio import LocalServer, Studio, parse_request
from tools.realism.sim.viewer import decode, export, page


def fixture(seed=0, *, change=False):
    req = Request(seed, -49, 65, 32)
    area = req.size**2
    y = -1
    ground = [y]*area
    if change:
        ground[0] += 1
    field = dict(seed=seed, x0=-80, z0=48, size=req.size, original=[y]*area, ground=ground,
                 biomeNames=['temperate_forest'], biomeIds=[1]*area, terrainBiomeIds=[0]*area,
                 meters=[100]*area, water=[None]*area, waterKind=['dry']*area, bed=[None]*area,
                 metrics=dict(rivers=False, seconds=1, waterKinds=dict(dry=area)))
    shape = (66, 32, 32)
    volume = np.zeros(shape, np.uint16)
    volume[:64] = 1
    volume[64, 0, 0] = int(change)
    snow = [0]*area
    snow[1] = snow[2] = 3
    geology = dict(low=-64, ground=ground, snow=snow, cut=-40, blocks=volume,
                   surface=['minecraft:stone']*area, palette=['minecraft:air', 'minecraft:stone'], metrics={})
    forest = dict(plants=[[1, 0, 'minecraft:oak_log']], variants={'0.5배': []}, metrics={})
    return req, field, geology, forest


def sample(seed=0, previous=None, **kwargs):
    data = snapshot(*fixture(seed, **kwargs), previous=previous)
    data.update(source='test', seconds=2)
    return data


class FreshTest(unittest.TestCase):
    def test_long_input_kept_as_string(self):
        for value in (0, -(1 << 63), -9007199254740993, (1 << 63)-1):
            self.assertEqual(parse_seed(str(value)), value)
            self.assertEqual(sample(value)['seed'], str(value))
        self.assertEqual(parse_seed('18446744073709551615'), -1)
        self.assertEqual(parse_seed(str(1 << 63)), -(1 << 63))
        for bad in ('', '1.3', '1e7', '1_000', '1 2', '안녕', str(1 << 64), str(-(1 << 63)-1), 0, None):
            with self.assertRaises(ValueError):
                parse_seed(bad)

    def test_new_seed_does_not_open_reference(self):
        with patch('tools.realism.sim.fresh.secrets.randbits', return_value=1 << 63):
            args = options(['--seed', '--at', '-49', '65', '--size', '32'])
        self.assertEqual(args.request, Request(0, -49, 65, 32))
        self.assertIn('seeds', args.out.parts)
        with patch('tools.realism.sim.run.read_run', side_effect=AssertionError), \
                patch('tools.realism.sim.run.generate', return_value={'seed': '0'}) as new, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(build(args), {'seed': '0'})
            self.assertEqual(new.call_args.args, (args.request,))
        a = options(['--seed', '-7', '--rivers', '--density', '0'])
        self.assertEqual(a.request, Request(-7, rivers=True, density=0))
        self.assertIsNone(options([]).request)
        for bad in (['--rivers'], ['--seed', '1', '--only', 'forest'], ['--seed', '1', '--temperature', '12'],
                    ['--seed', '0', '--at', '29999999', '0'], ['--seed', '0', '--strict']):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                options(bad)

    def test_actual_soil_and_snow_layer(self):
        request, field, geology, forest = fixture(change=True)
        # Give the worker one more chunk around the target. A plant with
        # output index 1 should land on the second visible column, not the margin.
        for source in (field, geology):
            for name, values in list(source.items()):
                if isinstance(values, list) and len(values) == 32**2:
                    source[name] = [values[(z % 32)*32+x % 32] for z in range(-16, 48) for x in range(-16, 48)]
        field.update(size=64, x0=-96, z0=32)
        field['waterKind'][0] = 'ocean'
        geology['blocks'] = np.pad(geology['blocks'], ((0, 0), (16, 16), (16, 16)))
        session = Mock()
        session.generate.return_value = field
        with patch('tools.realism.sim.geology.fresh.generate', return_value=geology) as rocks, \
                patch('tools.realism.sim.forest.fresh.generate', return_value=forest) as trees, \
                patch('tools.realism.sim.fresh.source_fingerprint', return_value='test'):
            data = generate(request, progress=lambda _: None, session=session)
            for call in (session.generate, rocks, trees):
                self.assertEqual(call.call_args.kwargs['margin'], 16)
            self.assertEqual(data['metrics']['terrain']['waterKinds'], {'dry': 32**2})
            self.assertEqual(trees.call_args.args[0]['ground'], geology['ground'])
            self.assertIs(trees.call_args.kwargs['stage'], session.stage)
        scene = data['scenes']['seed']
        self.assertEqual((scene['x'], scene['z'], scene['x0'], scene['z0']), (-49, 65, -80, 48))
        ids = np.arange(len(data['blocks']))
        first, other = (decode(scene, i, ids) for i in (1, 2))
        self.assertEqual(data['blocks'][first[64, 1]], ('minecraft:oak_log', ''))
        self.assertEqual(data['blocks'][first[64, 2]], ('minecraft:snow', '3'))
        self.assertEqual(data['blocks'][other[64, 1]], ('minecraft:snow', '3'))

    def test_wide_windows_have_the_same_cli_and_browser_sizes(self):
        for n in (32, 48, 64, 128, 256, 512):
            request = options(['--seed', '42', '--size', str(n), '--rivers']).request
            self.assertEqual(request, parse_request(dict(seed='42', size=n, x=0, z=0, density=1, rivers=True)))
        for n in (80, 96, 160, 288, 544, 1024):
            with self.assertRaises(ValueError):
                Request(0, size=n)
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            options(['--size', '512'])

    def test_big_frame_spans_long_runs_and_the_last_column(self):
        frame = np.zeros((9, 512**2), dtype=np.uint16)
        frame[0] = 1
        frame[5, 65535:65537] = 2
        frame[-1, -1] = 2
        scene = dict(y0=-64, y1=-56, size=512, data=[encode(frame)])
        ids = np.arange(3, dtype=np.uint16)
        np.testing.assert_array_equal(decode(scene, 0, ids), frame)
        for damaged in (dict(scene, y1=-57), dict(scene, size=513), dict(scene, y1=400)):
            with self.assertRaises(ValueError):
                decode(damaged, 0, ids)

    def test_repeat_hashes_and_aligned_previous_seed(self):
        a = sample()
        b = sample(seed=-42, change=True)
        compared = sample(seed=-42, previous=a, change=True)
        for key in ('terrainSha256', 'blocksSha256'):
            self.assertNotEqual(a[key], b[key])
            self.assertEqual(b[key], compared[key])
        self.assertEqual(compared['scenes']['seed']['changed'], 1)
        self.assertEqual(compared['previous']['seed'], '0')
        with self.assertRaises(ValueError):
            sample(previous=dict(a, settings={**a['settings'], 'x': 1}))
        with self.assertRaises(ValueError):
            sample(previous={'mode': 'replay'})
        with self.assertRaisesRegex(ValueError, '변경'):
            sample(previous=dict(a, blocksSha256='changed'))

    def test_standalone_export_has_no_live_requests(self):
        data = sample(-(1 << 63))
        with tempfile.TemporaryDirectory() as root:
            export(data, Path(root))
            html = (Path(root) / 'index.html').read_text(encoding='utf-8')
            self.assertIn('"seed":"-9223372036854775808"', html)
            self.assertIn('function seedInit()', html)
            self.assertNotIn('fetch(', html)
        self.assertIn("fetch('generate'", page(None, live=True))


class StudioTest(unittest.TestCase):
    body = dict(seed='-9007199254740993', x=0, z=0, size=32, density=1, rivers=False)

    def test_browser_rejects_lossy_numbers_and_extra_fields(self):
        self.assertEqual(parse_request(self.body).seed, -9007199254740993)
        for bad in [dict(seed=9007199254740993), dict(x=True), dict(x=.25), dict(x=99_000_000), dict(size=31),
                    dict(rivers='false'), dict(density=float('nan')), dict(models='x'), dict(out='x')]:
            with self.assertRaises(ValueError):
                parse_request({**self.body, **bad})

    def test_failure_preserves_last_snapshot_and_lock(self):
        studio = Studio(sample())
        session = Mock()
        studio.session = session
        running, resume = threading.Event(), threading.Event()

        def fail(*args, **kwargs):
            running.set()
            resume.wait(3)
            raise ValueError('실패한 검사')

        with patch('tools.realism.sim.studio.generate', side_effect=fail), \
                patch('tools.realism.sim.studio.traceback.print_exc'):
            self.assertTrue(studio.start(Request(7)))
            self.assertTrue(running.wait(2))
            self.assertFalse(studio.start(Request(8)))
            self.assertFalse(studio.release())
            resume.set()
            studio.job.join(3)
        self.assertFalse(studio.status()['busy'])
        self.assertIn('실패한 검사', studio.status()['error'])
        self.assertEqual(studio.current['seed'], '0')
        studio.release(idle=True)
        session.close.assert_called_once()

    def test_warm_session_released_when_idle(self):
        studio = Studio()
        session = studio.session = Mock()
        with patch('tools.realism.sim.studio.generate', return_value=sample()):
            studio.start(Request(0))
            studio.job.join(3)
        self.assertEqual(studio.status()['generation'], 1)
        self.assertTrue(studio.status()['warm'])
        self.assertFalse(studio.release(idle=True))
        studio.expires = 0.
        self.assertTrue(studio.release(idle=True))
        self.assertIsNone(studio.session)
        session.close.assert_called_once()

    def test_browser_wait_finishes_when_the_scene_is_ready(self):
        studio = Studio()
        studio.session = Mock()
        waiting = threading.Event()
        finish = threading.Event()
        original_wait = studio.changed.wait

        def signal_wait(timeout):
            waiting.set()
            return original_wait(timeout)

        def generate_later(*args, **kwargs):
            finish.wait(3)
            return sample()

        result = []
        with patch('tools.realism.sim.studio.generate', side_effect=generate_later), \
                patch.object(studio.changed, 'wait', side_effect=signal_wait):
            self.assertTrue(studio.start(Request(0)))
            listener = threading.Thread(target=lambda: result.append(studio.status(wait=True)))
            listener.start()
            try:
                self.assertTrue(waiting.wait(2))
                self.assertTrue(studio.status()['busy'])
            finally:
                finish.set()
                listener.join(3)
                studio.job.join(3)
                studio.release()
            self.assertTrue(result[0]['watch'])
            self.assertFalse(result[0]['busy'])
            self.assertEqual(result[0]['generation'], 1)

    def test_only_local_requests_to_expected_path_are_accepted(self):
        studio = Studio()
        with LocalServer(studio) as server, patch.object(studio, 'start', return_value=True) as start:
            thread = threading.Thread(target=server.serve_forever, args=(.05,), daemon=True)
            thread.start()
            try:
                def send(path, origin, body, host=server.host):
                    conn = HTTPConnection(*server.server_address, timeout=3)
                    try:
                        conn.request('POST', path, body=body, headers={'Content-Type': 'application/json',
                                     'Host': host, 'Origin': origin})
                        response = conn.getresponse()
                        response.read()
                        return response.status
                    finally:
                        conn.close()
                path, origin, raw = server.prefix+'generate', 'http://'+server.host, json.dumps(self.body)
                self.assertEqual(send(path, 'null', raw), 403)
                self.assertEqual(send(path, origin, raw, host='example.invalid'), 403)
                self.assertEqual(send('/generate', origin, raw), 403)
                self.assertEqual(send(path, origin, 'x'*1025), 413)
                self.assertEqual(send(path, origin, '{}'), 400)
                self.assertEqual(send(path, origin, raw), 202)
                start.assert_called_once_with(parse_request(self.body))
            finally:
                server.shutdown()
                thread.join(3)
