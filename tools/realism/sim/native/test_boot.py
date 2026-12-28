"""CPU-only checks for cold-start staging. No DLL or model is loaded."""
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

from . import run


class BootTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.work = self.root / 'work'
        self.work.mkdir()
        self.jar = self.root / 'ort.jar'
        with zipfile.ZipFile(self.jar, 'w') as archive:
            archive.writestr('META-INF/MANIFEST.MF', b'Implementation-Version: 1.20.0\r\n')
            archive.writestr('ai/onnxruntime/OrtEnvironment.class', b'class')
            for name in run.DLLS:
                archive.writestr(run.DLL_PATH + name, name.encode())

    def test_staged_runtime_keeps_version_and_provider_bytes(self):
        with patch.object(run.platform, 'machine', return_value='AMD64'), patch.object(run.os, 'name', 'nt'):
            classes, folder = run._runtime(self.jar, self.work)
        run._libraries(self.jar, folder)
        with zipfile.ZipFile(classes) as slim, zipfile.ZipFile(self.jar) as original:
            self.assertEqual(set(slim.namelist()), {'META-INF/MANIFEST.MF', 'ai/onnxruntime/OrtEnvironment.class'})
            for name in slim.namelist():
                self.assertEqual(slim.read(name), original.read(name))
            for name in run.DLLS:
                self.assertEqual((folder / name).read_bytes(), original.read(run.DLL_PATH + name))

    def test_unsupported_platform_uses_original_runtime(self):
        with patch.object(run.platform, 'machine', return_value='arm64'):
            self.assertEqual(run._runtime(self.jar, self.work), (self.jar, None))

    def test_reject_bad_library_copy_even_when_its_size_matches(self):
        def corrupt(src, dst, length):
            payload = src.read()
            dst.write(bytes([payload[0] ^ 1]) + payload[1:])

        with patch.object(run.shutil, 'copyfileobj', side_effect=corrupt):
            with self.assertRaisesRegex(RuntimeError, 'onnxruntime.dll'):
                run._libraries(self.jar, self.work)

    def test_model_and_prepared_graph_copies_are_private_and_reproducible(self):
        for name in run.ASSETS:
            (self.root / name).write_bytes(name.encode())
        (self.root / 'base_model.onnx').write_bytes(b'a' * (4 << 20) + b'b')
        files = run._copy_models(self.root, self.work)
        for name in run.ASSETS:
            target = 'decoder_model.onnx' if name == 'decoder_model_fp16.onnx' else name
            dest = self.work / 'models' / target
            self.assertFalse(dest.samefile(self.root / name))
            self.assertEqual(files[name], run.lab.sha(dest))
            self.assertEqual(files[name], run.lab.sha(self.root / name))
        cache = self.root / 'onnx-cache'
        cache.mkdir()
        name = f"base-1.20.0-{files['base_model.onnx'][:16]}.onnx"
        (cache / name).write_bytes(b'prepared')
        (cache / 'base-unknown-other.onnx').write_bytes(b'other')
        with patch.object(run.lab, 'cached', return_value=self.jar):
            copied = run._prepared_models(self.root, self.work, files)
        self.assertEqual(copied, {name: run.lab.sha(cache / name)})
        self.assertFalse((self.work / 'models/onnx-cache' / name).samefile(cache / name))
        before = run._model_state(self.root)
        (cache / name).write_bytes(b'changed')
        self.assertNotEqual(before, run._model_state(self.root))

    def test_reject_changed_source_and_compiler_close_failure(self):
        with patch.object(run, '_stamp', side_effect=[(1, 2, 3), (2, 2, 3)]):
            with self.assertRaisesRegex(RuntimeError, '복사 중'):
                run._copy_asset(self.jar, self.work / 'copy')
        result = SimpleNamespace(returncode=0, stdout=b'java.nio.file.AccessDeniedException: jar')
        with patch.object(run.lab, 'cached', return_value=self.jar), patch.object(run, '_sources', return_value=[]), \
                patch.object(run.platform, 'machine', return_value='AMD64'), \
                patch.object(run.subprocess, 'run', return_value=result):
            with self.assertRaisesRegex(RuntimeError, 'AccessDeniedException'):
                run._compile(self.work)
