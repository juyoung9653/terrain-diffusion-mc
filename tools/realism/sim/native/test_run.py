"""Offline checks for the lifetime of the model worker. No native model launch."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from . import run
from .compare_saved import compare


class StubWorker:
    returncode = None

    def __init__(self, command, cwd, **kwargs):
        self.root = Path(cwd)
        self.stdin = self

    def write(self, line):
        if line.startswith(('BLOCKS ', 'FOREST ')):
            name, folder, *densities = line.split()
            self.folder = self.root / folder
            payload = (self.folder / 'input.bin').read_bytes()
            if payload == b'bad':
                self.stdout = iter(['AccessDeniedException: result.bin'])
                return
            out = ' '.join([name, *densities]).encode() + b'\0' + payload
            (self.folder / 'result.bin').write_bytes(out)
            self.stdout = iter(['TD_WINDOW_READY ' + folder])
            return
        seed, x, z, n, rivers, folder = line.split()
        self.folder = self.root / folder
        payload = dict(seed=int(seed), x0=int(x), z0=int(z), size=int(n),
                       metrics=dict(rivers=rivers == 'true'), waterKind=['dry'])
        (self.folder / 'window.json').write_text(json.dumps(payload), encoding='utf-8')
        self.stdout = iter(['TERRAIN 1', 'TD_WINDOW_READY ' + folder])

    def flush(self):
        pass

    def communicate(self):
        self.returncode = 0
        return '', None


class SessionTest(unittest.TestCase):
    def setUp(self):
        self.assets = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for model in run.ASSETS:
            (self.assets / model).write_bytes(b'first')
        self.java = self.assets / 'Probe.java'
        self.java.write_bytes(b'one')
        self.enterContext(patch.object(run.lab, 'ROOT', self.assets))
        self.enterContext(patch.object(run, '_sources', return_value=[self.java]))
        self.enterContext(patch.object(run, '_compile', side_effect=lambda work: ([], run._source_hash(run._sources()))))
        self.enterContext(patch.object(run, '_prepared_models', return_value={}))
        self.enterContext(patch.object(run.subprocess, 'Popen', StubWorker))
        self.session = self.enterContext(run.WarmSession(self.assets))

    def test_reuse_and_reopen(self):
        self.assertIsNone(self.session._proc)
        for i, seed in enumerate((20261228, -9007199254740993, 20261228)):
            result = self.session.generate(seed, -1, 190, 64, models=self.assets)
            self.assertEqual((result['seed'], result['x0'], result['z0']), (seed, -48, 144))
            self.assertEqual(result['metrics']['reusedModels'], i > 0)
            self.assertFalse(self.session._proc.folder.exists())
        proc = self.session._proc
        self.session.close()
        self.session.close()
        self.assertFalse(proc.root.exists())
        self.assertFalse(self.session.generate(1, 0, 0, 32)['metrics']['reusedModels'])

    def test_source_and_model_changes_restart_before_same_seed(self):
        def start():
            return self.session.generate(10, 0, 0, 48)['metrics']['reusedModels']
        self.assertFalse(start())
        self.assertTrue(start())
        self.java.write_bytes(b'two')
        self.assertFalse(start())
        model = self.assets / 'base_model.onnx'
        stat = model.stat()
        os.utime(model, ns=(stat.st_atime_ns, stat.st_mtime_ns + 2_000_000_000))
        self.assertFalse(start())
        model.write_bytes(b'longer')
        self.assertFalse(start())

    def test_chunk_origin_and_extra_plant_chunk(self):
        for n in (32, 48, 64, 128, 256, 512):
            left, top = (-1 - n//2)//16*16, (513 - n//2)//16*16
            for margin in (0, 16):
                field = self.session.generate(42, -1, 513, n, margin=margin)
                self.assertEqual((field['x0'], field['z0'], field['size']),
                                 (left-margin, top-margin, n + 2*margin))

    def test_reject_outside_visible_world_or_invalid_size_before_loading(self):
        for n in (0, 80, 96, 160, 544, 512.0):
            with self.assertRaises(ValueError):
                self.session.generate(0, 0, 0, n)
        for margin in (True, -16, 1, 32):
            with self.assertRaises(ValueError):
                self.session.generate(0, 0, 0, 128, margin=margin)
        for x, z in ((-29_999_900, 0), (0, 29_999_900)):
            with self.assertRaisesRegex(ValueError, '월드 경계'):
                self.session.generate(0, x, z, 512)
        self.assertIsNone(self.session._proc)
        self.assertEqual(run._origin(0, 29_999_728, -29_999_728, 512),
                         (29_999_472, -29_999_984))

    def test_stages_reuse_the_process_but_never_a_request_directory(self):
        with self.assertRaises(RuntimeError):
            self.session.stage('BLOCKS', b'not open')
        self.session.generate(2, 0, 0, 32)
        worker = self.session._proc
        dirs = [worker.folder]
        self.assertEqual(self.session.stage('BLOCKS', b'\x00\xff'), b'BLOCKS\0\x00\xff')
        dirs.append(worker.folder)
        self.assertEqual(self.session.stage('FOREST', b'trees', [0., .5, 1., 1.5]),
                         b'FOREST 0.0 0.5 1.0 1.5\0trees')
        dirs.append(worker.folder)
        self.assertIs(worker, self.session._proc)
        self.assertEqual(len(set(dirs)), 3)
        self.assertFalse(any(p.exists() for p in dirs))
        for name, densities in [('FOREST', []), ('BLOCKS', [1]), ('BAD', []),
                                ('FOREST', [float('nan')]), ('FOREST', ['1\nBLOCKS'])]:
            with self.assertRaises(ValueError):
                self.session.stage(name, b'', densities)
        self.assertIs(worker, self.session._proc)

    def test_failed_stage_closes_worker_and_allows_a_new_seed(self):
        self.session.generate(2, 0, 0, 32)
        old = self.session._work
        with self.assertRaisesRegex(RuntimeError, 'AccessDeniedException'):
            self.session.stage('BLOCKS', b'bad')
        self.assertIsNone(self.session._proc)
        self.assertFalse(old.exists())
        self.assertFalse(self.session.generate(3, 0, 0, 32)['metrics']['reusedModels'])

    def test_progress_error_cleans_worker_and_unlocks(self):
        def fail(line):
            if '기후' in line:
                raise RuntimeError('callback failed')
        with self.assertRaisesRegex(RuntimeError, 'callback failed'):
            self.session.generate(2, 0, 0, 32, progress=fail)
        self.assertFalse(self.session._work.exists())
        self.assertIsNone(self.session._proc)
        with run.lab.exclusive_lock(self.assets):
            pass

    def test_refuse_invalid_inputs_before_loading(self):
        for seed in [2**63, -2**63 - 1, True]:
            with self.assertRaises(ValueError):
                self.session.generate(seed, 0, 0, 32)
        with self.assertRaises(ValueError):
            self.session.generate(1, 0, 0, 64, models=self.assets / 'other')
        self.assertIsNone(self.session._proc)
        with self.assertRaisesRegex(ValueError, '강과 호수'):
            compare({'metrics': {'rivers': False}}, self.assets)
