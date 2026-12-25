"""Synthetic release checkouts only. No project build inputs or game required."""
import json
from pathlib import Path
import stat
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import probe_storage as storage
import probe_store as store
import runtime_inputs as runtime
from build_evidence import PROBE_RECEIPT, sha256


def put(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    return path


def project(path):
    put(path / 'settings.gradle', b"rootProject.name = 'terrain-diffusion-mc'\n")
    put(path / 'tools/probe_storage.py', b'# fixture')
    return path


class ProbeStoreTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.owner = project(Path(temp.name).resolve())
        self.release = project(self.owner / 'build/p112-only-release')
        self.shared = self.owner / 'build/probe-inputs'
        self.local = self.release / 'build/probe-inputs'

    def client(self, root):
        run = root / 'build/chunk-profile/trial'
        put(run / 'input-manifest.json', b'{"files":{}}')
        put(run / 'launch-result.json', b'{"exit_code":0}')
        put(run / 'world/level.dat', b'world')
        put(run / 'screenshots/photo.png', b'photo')
        put(run / 'terrain-diffusion-models/base_model.onnx', b'model')
        put(run / 'resourcepacks/test.zip', b'pack')
        return run

    def test_releases_share_all_pools_keep_local_markers_and_restore_private_copies(self):
        roots = [self.release, project(self.owner / 'build/naturalist-dry-grass-release'),
                 project(self.owner / 'build/installed-ecology-release'), project(self.owner / 'build/new-release')]
        runs = []
        for i, root in enumerate(roots):
            run = self.client(root)
            runs.append(run)
            cache = put(run / 'terrain-diffusion-models/onnx-cache/base-unknown-0123456789abcdef.onnx', b'cache')
            if not i:
                put(self.shared / 'chunk-profile-onnx-cache' / (sha256(cache) + '.onnx'), b'cache')
            self.assertEqual(runtime.retire(root, run)['status'], 'archived')
            marker = storage._read(run / storage.GUARD)
            self.assertEqual(marker['fixture'], 'build/chunk-profile/trial')
            self.assertEqual(marker['new_object_bytes'], 0 if i else len(b'modelpack'))
            self.assertEqual({row['pool'] for row in marker['files']},
                             {'models', 'chunk-profile-onnx-cache', 'runtime-objects'})
            self.assertFalse((root / 'build/probe-inputs').exists())
            self.assertEqual((run / 'world/level.dat').read_bytes(), b'world')
            self.assertEqual((run / 'screenshots/photo.png').read_bytes(), b'photo')
        self.assertEqual(len(list(self.shared.glob('*/*'))), 3)
        for root, run in zip(roots, runs):
            self.assertEqual(runtime.restore_client(root, run)['restored'], 3)
            self.assertFalse((run / storage.GUARD).exists())
            for row in marker['files']:
                target = run / row['path']
                self.assertEqual(sha256(target), row['sha256'])
                self.assertEqual(target.stat().st_nlink, 1)
                self.assertFalse(target.samefile(runtime.object_path(root, row, chunk=True)))

    def test_server_archive_extension_and_mixed_restore(self):
        run = self.release / 'build/structure-density/trial'
        model = put(run / 'terrain-diffusion-models/base_model.onnx', b'model')
        mod = put(run / 'mods/test.jar', b'mod')
        hashes = {p.relative_to(run).as_posix(): sha256(p) for p in (model, mod)}
        manifest = put(run / 'input-manifest.json', json.dumps({'sha256': hashes}).encode())
        receipt = put(run / 'world/audit.json', b'{}')
        evidence = dict(schema=1, kind='probe-validation', success=True, processExit=0, finished=True,
                        probeStatus='success', receipt='world/audit.json', receiptSha256=sha256(receipt),
                        inputManifestSha256=sha256(manifest))
        put(run / PROBE_RECEIPT, json.dumps(evidence).encode())
        result = storage.maintain(self.release, 'structure-density', [run], keep_latest=0)
        self.assertEqual(result['archived'], ['trial'])
        self.assertFalse(self.local.exists())
        self.assertEqual(runtime.retire(self.release, run)['status'], 'already-archived')
        self.local.mkdir(parents=True)
        (self.shared / 'models').rename(self.local / 'models')
        self.assertEqual(storage.restore(self.release, run)['restored_runtime_files'], 1)
        self.assertEqual(model.read_bytes(), b'model')
        self.assertEqual(mod.read_bytes(), b'mod')
        self.assertEqual(model.stat().st_nlink, 1)
        self.assertFalse((run / storage.GUARD).exists())

    def test_local_fallback_requires_missing_shared_object_and_verified_bytes(self):
        run = self.client(self.release)
        runtime.retire(self.release, run)
        row = storage._read(run / storage.GUARD)['files'][0]
        shared = runtime.object_path(self.release, row, chunk=True)
        data = shared.read_bytes()
        local = put(self.local / shared.relative_to(self.shared), data)
        shared.write_bytes(b'bad')
        with self.assertRaises(ValueError):
            runtime.restore_client(self.release, run)
        shared.unlink()
        local.write_bytes(b'bad')
        with self.assertRaises(ValueError):
            runtime.restore_client(self.release, run)
        self.assertTrue((run / storage.GUARD).exists())
        self.assertFalse((run / row['path']).exists())
        local.write_bytes(data)
        self.assertEqual(runtime.restore_client(self.release, run)['restored'], 2)
        runtime.retire(self.release, run)
        self.assertEqual(shared.read_bytes(), data)

    def test_only_direct_release_of_matching_project_is_selected(self):
        self.assertEqual(store.store_root(self.owner), self.owner)
        self.assertEqual(store.store_root(self.release), self.owner)
        for name in ('build/trial', 'build/-release', 'build/test-release.old',
                     'other/test-release', 'build/tmp/test-release'):
            path = project(self.owner / name)
            self.assertEqual(store.store_root(path), path)
        for root in (self.release, self.owner):
            put(root / 'settings.gradle', b"rootProject.name = 'other'")
            self.assertEqual(store.store_root(self.release), self.release)
            project(root)
        with self.assertRaises(ValueError):
            store.store_root(self.release / '..' / self.release.name)
        for pool, key in (('../world', 'a' * 64), ('models', '../escape')):
            with self.assertRaises(ValueError):
                store.object_path(self.release, pool, key, write=True)
        self.assertFalse(self.shared.exists())

    def test_linked_parent_marker_pool_or_fallback_is_refused(self):
        original = storage._link
        for linked in (self.owner / 'build', self.owner / 'settings.gradle', self.release / 'tools',
                       self.shared, self.shared / 'models', self.local / 'models'):
            with self.subTest(linked=linked), mock.patch.object(storage, '_link',
                    side_effect=lambda path: path == linked or original(path)):
                with self.assertRaises(ValueError):
                    store.object_path(self.release, 'models', 'a' * 64)
        with mock.patch.object(Path, 'lstat', return_value=mock.Mock(
                st_mode=stat.S_IFDIR, st_file_attributes=stat.FILE_ATTRIBUTE_REPARSE_POINT)):
            self.assertTrue(storage._link(self.shared))

    def test_hardlinked_object_blocks_archival_before_guard_or_removal(self):
        run = self.client(self.release)
        model = run / 'terrain-diffusion-models/base_model.onnx'
        blob = put(self.shared / 'models' / (sha256(model) + '.onnx'), model.read_bytes())
        try:
            (self.owner / 'alias').hardlink_to(blob)
        except OSError:
            self.skipTest('filesystem does not support hardlinks')
        with self.assertRaises(ValueError):
            runtime.retire(self.release, run)
        self.assertTrue(model.exists())
        self.assertFalse((run / storage.GUARD).exists())


if __name__ == '__main__':
    unittest.main()
