"""Focused checks for TD override identity validation; no client or fixture launch."""
from __future__ import annotations

import importlib.util
import argparse
import contextlib
import gzip
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("chunk_profile_run", ROOT / "tools/chunk_profile/run.py")
RUN = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUN)
ANALYZE_SPEC = importlib.util.spec_from_file_location("chunk_profile_analyze", ROOT / "tools/chunk_profile/analyze.py")
ANALYZE = importlib.util.module_from_spec(ANALYZE_SPEC)
ANALYZE_SPEC.loader.exec_module(ANALYZE)


class JavaWorkloadTest(unittest.TestCase):
    def test_plain_version_queries_are_ignored(self):
        class Process:
            info = {'name': 'java.exe'}
            def __init__(self, args): self.args = args
            def cmdline(self):
                if self.args is None: raise RUN.psutil.AccessDenied()
                return self.args
        for args, blocking in [(['java', '-version'], False), (['java', '--version'], False),
                               (['java', '-jar', 'server.jar', '--version'], True),
                               ([], True), (None, True)]:
            with self.subTest(args=args), patch.object(RUN.psutil, 'process_iter', return_value=[Process(args)]):
                self.assertEqual(RUN.active_java_workload(), blocking)

    def test_gradle_requires_an_unambiguous_live_idle_match(self):
        for version in ('8.14', '9.2.1'):
            lib = Path.home() / f'.gradle/wrapper/dists/gradle-{version}-bin/hash/gradle-{version}/lib'
            daemon = Mock(info={'name': 'java.exe'}, pid=123)
            args = ['java', '-Xmx512m', '-cp', str(lib / f'gradle-daemon-main-{version}.jar'),
                    f'-javaagent:{lib / "agents" / f"gradle-instrumentation-agent-{version}.jar"}',
                    'org.gradle.launcher.daemon.bootstrap.GradleDaemon', version]
            daemon.cmdline.return_value = args
            idle = f'  PID STATUS   INFO\n  123 IDLE     {version}\n  456 STOPPED  (stopped)\n'
            with self.subTest(version=version), patch.object(Path, 'glob', return_value=[lib]), \
                    patch.object(RUN.psutil, 'process_iter', return_value=[daemon]) as processes, \
                    patch.object(RUN.subprocess, 'run') as status:
                status.return_value.stdout = idle
                self.assertFalse(RUN.active_java_workload())
                self.assertIn('--status', status.call_args.args[0])
                self.assertIn(lib / f'gradle-gradle-cli-main-{version}.jar', status.call_args.args[0])
                self.assertTrue(status.call_args.kwargs['check'])
                for output in ('', idle.replace('IDLE', 'BUSY'), idle.replace('IDLE', 'UNKNOWN'),
                               idle.replace('123', '1234'), idle.replace(version, '1.0'),
                               idle + f'123 BUSY {version}\n'):
                    status.return_value.stdout = output
                    self.assertTrue(RUN.active_java_workload(), output)
                status.return_value.stdout = idle
                daemon.cmdline.return_value = ['java', '-jar', 'server.jar', *args[1:]]
                self.assertTrue(RUN.active_java_workload())
                daemon.cmdline.return_value = args
                server = Mock(info={'name': 'javaw.exe'}, pid=456)
                server.cmdline.return_value = ['javaw', '-jar', 'server.jar']
                processes.side_effect = [[daemon], [daemon, server]]
                self.assertTrue(RUN.active_java_workload())
                processes.side_effect = None
                for failure in (PermissionError(), RUN.subprocess.TimeoutExpired('gradle', 15),
                                RUN.subprocess.CalledProcessError(1, 'gradle')):
                    status.side_effect = failure
                    self.assertTrue(RUN.active_java_workload())


class InstanceSettingsTest(unittest.TestCase):
    def test_template_option_is_prepare_only_and_off_by_default(self):
        with patch.object(RUN, 'exclusive_lock', return_value=contextlib.nullcontext()), \
                patch.object(RUN, 'prepare') as prepare:
            for extra in ([], ['--keep-structure-templates']):
                with patch.object(RUN.sys, 'argv', ['run.py', 'prepare', 'fixture', *extra]):
                    RUN.main()
                self.assertEqual(prepare.call_args.args[0].keep_structure_templates, bool(extra))
        for action in ('run', 'restart'):
            with patch.object(RUN.sys, 'argv', ['run.py', action, 'fixture', '--keep-structure-templates']), \
                    patch.object(RUN.sys, 'stderr'), self.assertRaises(SystemExit):
                RUN.main()

    def test_template_override_records_clone_only_and_rejects_duplicates(self):
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp) / 'source.properties'
            key = 'mixin.perf.dynamic_structure_manager'
            original = f'#  {key}=true # (default)\nother=true\n'
            source.write_text(original, encoding='utf-8')
            target = Path(temp) / 'clone'
            relative = 'config/modernfix-mixins.properties'
            clone = target / relative
            clone.parent.mkdir(parents=True)
            overrides = {}
            with self.assertRaisesRegex(RuntimeError, 'absent'):
                RUN._keep_structure_templates(target, overrides)
            RUN.shutil.copy2(source, clone)
            result = RUN._keep_structure_templates(target, overrides)
            self.assertEqual(source.read_text(encoding='utf-8'), original)
            self.assertEqual(clone.read_text(encoding='utf-8'), original + key + '=false\n')
            self.assertEqual(overrides, {relative: RUN.launch.sha256(clone)})
            self.assertEqual(result, {'path': relative, 'property': key, 'previous_override': None, 'value': 'false'})
            duplicate = f'{key}=true\n{key}=false\n'
            clone.write_text(duplicate, encoding='utf-8')
            with self.assertRaisesRegex(RuntimeError, 'at most one'):
                RUN._keep_structure_templates(target, {})
            self.assertEqual(clone.read_text(encoding='utf-8'), duplicate)

    def test_only_known_photo_settings_are_forwarded(self):
        value = ('"-XX:+UseZGC -Dmarkernames.enabled=true -Dsabledistance.enabled=true '
                 '-Dsablechunkallocation.enabled=true -Dresourcepathallocation.enabled=true '
                 '-Dc2meallocation.enabled=true -Demfchildren.enabled=true -Dshadernames.enabled=true '
                 '-Dsoundallocation.rayboxes=true -Dgamealloc.backpack=true"')
        collector, props = RUN._instance_java_settings(value)
        self.assertEqual('zgc-default', collector)
        self.assertEqual(value[1:-1].split()[1:], ['-D' + prop for prop in props])
        self.assertEqual(('zgc', []), RUN._instance_java_settings('-XX:+UseZGC -XX:+ZGenerational'))
        self.assertEqual(('zgc-default', []), RUN._instance_java_settings('-XX:+UseZGC'))
        for unknown in (None, value + ' -Xmx8G', value.replace('markernames', 'unknown')):
            with self.assertRaises(RuntimeError):
                RUN._instance_java_settings(unknown)

    def test_exact_rpg_shenandoah_profile_only(self):
        flags = ('markernames.enabled sabledistance.enabled sablechunkallocation.enabled '
                 'resourcepathallocation.enabled c2meallocation.enabled emfchildren.enabled '
                 'shadernames.enabled soundallocation.rayboxes gamealloc.backpack gamealloc.packed '
                 'renderallocation.slabChecks renderallocation.villagerKeys renderallocation.releaseIdle '
                 'voxycold.enabled').split()
        value = '"' + ' '.join((*RUN.launch.RPG_SHENANDOAH, *(f'-D{k}=true' for k in flags))) + '"'
        collector, props = RUN._instance_java_settings(value)
        opts = RUN.launch.jvm_args(argparse.Namespace(collector=collector, heap_min_mib=3072, heap_max_mib=12000))
        self.assertEqual(value[1:-1].split(), [*opts[2:], *('-D' + p for p in props)])
        sound = value[:-1] + ' -Dsoundchunkindex.enabled=true"'
        self.assertEqual((collector, [*props, 'soundchunkindex.enabled=true']), RUN._instance_java_settings(sound))
        cursor = sound[:-1] + ' -Dsoundcursor.enabled=true"'
        self.assertEqual([*props, 'soundchunkindex.enabled=true', 'soundcursor.enabled=true'],
                         RUN._instance_java_settings(cursor)[1])
        empty = cursor[:-1] + ' -Demfempty.enabled=true"'
        self.assertEqual([*props, 'soundchunkindex.enabled=true', 'soundcursor.enabled=true', 'emfempty.enabled=true'],
                         RUN._instance_java_settings(empty)[1])
        for altered in (value.replace('=10000', '=100'), value.replace('packed=true', 'packed=false'),
                        sound.replace('soundchunkindex.enabled', 'soundchunkindex.benchmark'),
                        cursor.replace('soundcursor.enabled', 'soundcursor.debug'),
                        empty.replace('emfempty.enabled', 'emfempty.verify'),
                        value[:-1] + ' -Dother=true"'):
            with self.assertRaises(RuntimeError):
                RUN._instance_java_settings(altered)


class StreamsCacheAndGenerationTraceTest(unittest.TestCase):
    def setUp(self):
        root = ROOT / 'build/chunk-profile'
        root.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(prefix='test-streams-cache-', dir=root)
        self.path = Path(self.temp.name)

    def tearDown(self):
        RUN.manifest_root = None
        self.temp.cleanup()

    def test_addon_is_hash_bound_and_cannot_replace_a_mod(self):
        RUN.manifest_root = self.path
        files = {}
        jar = self.path / 'addon.jar'
        for name in ('unexpected', 'rpgterrain'):
            with zipfile.ZipFile(jar, 'w') as archive:
                archive.writestr('META-INF/neoforge.mods.toml', f'[[mods]]\nmodId="{name}"\n')
            if name != 'rpgterrain':
                with self.assertRaisesRegex(RuntimeError, 'rpgterrain'):
                    RUN.stage_terrain_addon(jar, self.path, files)
        row = RUN.stage_terrain_addon(jar, self.path, files)
        self.assertEqual(files['mods/addon.jar']['sha256'], RUN.launch.sha256(jar))
        self.assertEqual(row['sha256'], RUN.launch.sha256(self.path / 'mods/addon.jar'))
        with self.assertRaisesRegex(RuntimeError, 'overwrite'):
            RUN.stage_terrain_addon(jar, self.path, files)

    def test_prep_needs_base_addon_and_cannot_replace_it(self):
        RUN.manifest_root = self.path
        jar = self.path / 'rpg-prep-0.1.0.jar'
        with zipfile.ZipFile(jar, 'w') as archive:
            archive.writestr('META-INF/neoforge.mods.toml', '[[mods]]\nmodId="rpgprep"\n')
        files = {}
        with self.assertRaisesRegex(RuntimeError, 'requires'):
            RUN.stage_terrain_addon(jar, self.path, files)
        files["mods/rpg-terrain-0.1.0.jar"] = {"sha256":"f"*64}
        row = RUN.stage_terrain_addon(jar, self.path, files)
        self.assertEqual(row["sha256"], RUN.launch.sha256(jar))
        self.assertEqual(files["mods/rpg-terrain-0.1.0.jar"]["sha256"], "f"*64)
        with self.assertRaisesRegex(RuntimeError, 'overwrite'):
            RUN.stage_terrain_addon(jar, self.path, files)

    def test_new_streams_world_rejects_existing_chunks_and_graphs(self):
        data = {'streams_setup': {'kind': 'new-world-pre218',
                                 'artifact': {'source_filename': 'streams.jar', 'sha256': RUN.STREAMS3_SHA}},
                'files': {'mods/streams.jar': {'sha256': RUN.STREAMS3_SHA}}}
        RUN._verify_staged_streams_cache(self.path, data)
        for name in (*RUN.RIVER_MARKERS, 'region', 'poi', 'entities', 'streamsreflowing'):
            path = self.path / 'saves/chunk-profile' / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch()
            with self.assertRaisesRegex(RuntimeError, 'Streams 3'):
                RUN._verify_staged_streams_cache(self.path, data)
            path.unlink()
        data['files']['mods/streams.jar']['sha256'] = 'other'
        with self.assertRaisesRegex(RuntimeError, 'Streams 3'):
            RUN._verify_staged_streams_cache(self.path, data)

    def test_generation_trace_sites_are_bounded_coordinate_pairs(self):
        self.assertEqual(RUN._generation_trace_sites('582,254;-3,-4'), [(582, 254), (-3, -4)])
        for value in ('', '1,2;', 'one,2', ';'.join(f'{n},0' for n in range(9))):
            with self.assertRaisesRegex(RuntimeError, 'generation-trace-sites'):
                RUN._generation_trace_sites(value)

    def test_copy_streams_cache_hashes_each_staged_file_and_detects_mutation(self):
        source = self.path / 'source'; output = self.path / 'target'
        output_world = output / 'saves/chunk-profile'
        cache = source / 'streamsreflowing/minecraft_overworld'
        cache.mkdir(parents=True); output_world.mkdir(parents=True)
        (cache / 'r.1.0.srn').write_bytes(b'route')
        (cache / 't.1.0.srt').write_bytes(b'terrain')
        RUN.manifest_root = output
        files = {}
        receipt = RUN._copy_streams_cache(source, output_world, files)
        manifest = {'streams_cache': receipt}
        RUN._verify_staged_streams_cache(output, manifest)
        self.assertIn('saves/chunk-profile/streamsreflowing/minecraft_overworld/r.1.0.srn', files)
        (output / 'saves/chunk-profile/streamsreflowing/minecraft_overworld/r.1.0.srn').write_bytes(b'changed')
        with self.assertRaisesRegex(RuntimeError, 'copied Streams cache changed'):
            RUN._verify_staged_streams_cache(output, manifest)


class TdJarIdentityTest(unittest.TestCase):
    def setUp(self):
        root = ROOT / "build/chunk-profile"
        root.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(prefix="test-td-identity-", dir=root)
        self.path = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def jar(self, name: str, toml: str | None) -> Path:
        path = self.path / name
        with zipfile.ZipFile(path, "w") as archive:
            if toml is not None:
                archive.writestr("META-INF/neoforge.mods.toml", toml)
        return path

    def test_lane_requires_installed_base_and_matching_identity(self):
        path = self.jar("rpg-lane-0.1.0.jar", '[[mods]]\nmodId="rpglane"\n')
        target = self.path / "fixture"
        files = {}
        RUN.manifest_root = target
        with self.assertRaises(RuntimeError):
            RUN.stage_terrain_addon(path, target, files)
        files["mods/rpg-terrain-0.1.0.jar"] = {}
        wrong = self.jar("other.jar", '[[mods]]\nmodId="rpglane"\n')
        with self.assertRaises(RuntimeError):
            RUN.stage_terrain_addon(wrong, target, files)
        result = RUN.stage_terrain_addon(path, target, files)
        self.assertEqual(result["sha256"], RUN.launch.sha256(path))
        with self.assertRaises(RuntimeError):
            RUN.stage_terrain_addon(path, target, files)

    def test_accepts_declared_td_mod_and_returns_hash(self):
        path = self.jar("candidate.jar", '[[mods]]\nmodId="terrain_diffusion_mc"\n')
        value = RUN.td_identity(path)
        self.assertEqual(value["path"], str(path.resolve()))
        self.assertEqual(value["bytes"], path.stat().st_size)
        self.assertEqual(value["sha256"], RUN.launch.sha256(path))

    def test_only_pinned_pre218_lane_can_collide(self):
        saved=RUN.reuse.saved
        source=self.path/"installed"
        source.mkdir()
        for name in (saved.STREAMS,saved.LANE,"rpg-terrain-0.1.0.jar"):
            (source/name).write_bytes(name.encode())
        mods=list(source.glob("*.jar"))
        original=source/saved.LANE
        pin=dict(sha256=RUN.launch.sha256(original),bytes=original.stat().st_size)
        addon=self.jar(saved.LANE,'[[mods]]\nmodId="rpglane"\n')
        args=argparse.Namespace(terrain_addon=addon, fresh_streams_3=True, without_streams=False,
                                copy_streams_cache=False,td_jar=None)
        with patch.object(saved,"STREAMS_SHA",RUN.launch.sha256(source/saved.STREAMS)):
            with self.assertRaises(RuntimeError):
                RUN.lane_candidate(args,mods)
            with patch.object(saved,"LANE_SOURCE",pin):
                replacement=RUN.lane_candidate(args,mods)
                files={"mods/rpg-terrain-0.1.0.jar":{}}
                self.assertEqual(RUN.stage_terrain_addon(addon,self.path/"copy",files,replacement),replacement)
                self.assertEqual(original.read_bytes(),saved.LANE.encode())
                for field,value in (("fresh_streams_3",False),("copy_streams_cache",True),
                                    ("terrain_addon",original),("terrain_addon",source/saved.STREAMS)):
                    with patch.object(args,field,value),self.assertRaises(RuntimeError):
                        RUN.lane_candidate(args,mods)
                self.jar(saved.LANE,'[[mods]]\nmodId="rpgterrain"\n')
                with self.assertRaisesRegex(RuntimeError,"rpglane"):
                    RUN.lane_candidate(args,mods)

    def test_rejects_missing_path_and_non_zip(self):
        with self.assertRaises(RuntimeError): RUN.td_identity(self.path / "missing.jar")
        plain = self.path / "plain.jar"; plain.write_text("not a zip", encoding="utf-8")
        with self.assertRaises(RuntimeError): RUN.td_identity(plain)

    def test_rejects_missing_metadata_and_wrong_mod(self):
        with self.assertRaises(RuntimeError): RUN.td_identity(self.jar("metadata-missing.jar", None))
        with self.assertRaises(RuntimeError): RUN.td_identity(self.jar("wrong-mod.jar", '[[mods]]\nmodId="not_td"\n'))

    def test_streams_ablation_identity_requires_filename_and_declared_mod(self):
        good = self.jar("StreamsReflowing-1.21.1-neoforge-2.15.2.jar", '[[mods]]\nmodId = "streamsreflowing" # mandatory\n')
        identity = RUN.streams_identity(good)
        self.assertEqual(identity['source_filename'], good.name)
        self.assertEqual(identity['mod_id'], 'streamsreflowing')
        wrong_name = self.jar("other.jar", '[[mods]]\nmodId="streamsreflowing"\n')
        with self.assertRaisesRegex(RuntimeError, "filename"):
            RUN.streams_identity(wrong_name)
        wrong_id = self.jar("StreamsReflowing-other.jar", '[[mods]]\nmodId="other"\n')
        with self.assertRaisesRegex(RuntimeError, "modId"):
            RUN.streams_identity(wrong_id)

    def test_explicit_thread_dump_request_retains_jcmd_output(self):
        target = self.path / "fixture"
        target.mkdir()
        with patch.object(RUN.subprocess, "run",
                          return_value=RUN.subprocess.CompletedProcess([], 7, b"thread output", b"attach error")) as invoke:
            record = RUN.requested_thread_dump(target, 1234, 456789)
        self.assertEqual(record['exit_code'], 7)
        self.assertEqual(record['file'], 'threads-request-456789.txt')
        self.assertEqual((target / record['file']).read_bytes(), b"thread outputattach error")
        self.assertEqual(invoke.call_args.args[0][-2:], ['1234', 'Thread.print'])
        self.assertEqual(invoke.call_args.kwargs['timeout'], 30)


class StreamsAblationMetadataTest(unittest.TestCase):
    def setUp(self):
        root = ROOT / "build/chunk-profile"
        root.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(prefix="test-streams-ablation-", dir=root)
        self.path = Path(self.temp.name) / "terrain_diffusion_natural_rivers.dat"

    def tearDown(self):
        self.temp.cleanup()

    def test_disables_only_enabled_byte_and_preserves_profile_identity(self):
        data = bytearray()
        data += b'\x0a\x00\x00'  # root compound with empty name
        data += b'\x0a\x00\x04data'
        data += b'\x01\x00\x07enabled\x01'
        data += b'\x03\x00\x07version' + struct.pack('>i', 8)
        data += b'\x04\x00\x04seed' + struct.pack('>q', 123456789)
        data += b'\x03\x00\x05scale' + struct.pack('>i', 2)
        data += b'\x00\x00'
        self.path.write_bytes(gzip.compress(bytes(data), mtime=0))
        result = RUN.disable_natural_rivers(self.path)
        fields = RUN.helper().nbt_fields(gzip.decompress(self.path.read_bytes()))
        self.assertEqual(fields[('data', 'enabled')][3], 0)
        self.assertEqual(fields[('data', 'version')][3], 8)
        self.assertEqual(fields[('data', 'seed')][3], 123456789)
        self.assertEqual(fields[('data', 'scale')][3], 2)
        self.assertEqual(result['previous_enabled'], 1)
        self.assertEqual(result['enabled'], 0)


class TdSurfaceRiverFixtureTest(unittest.TestCase):
    @staticmethod
    def tag(kind, name, payload):
        return bytes([kind]) + struct.pack('>H', len(name)) + name.encode('ascii') + payload

    @classmethod
    def compound(cls, name, *values):
        return cls.tag(10, name, b''.join(values) + b'\0')

    def write_nbt(self, path, *values):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(gzip.compress(self.compound('', *values), mtime=47))

    def level(self, world, initialized):
        self.write_nbt(world / 'level.dat', self.compound('Data', self.tag(1, 'initialized', bytes([initialized])),
                       self.compound('WorldGenSettings', self.tag(1, 'generate_features', b'\x01'),
                                     self.tag(4, 'seed', struct.pack('>q', 17)))))

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='test-td-surface-river-', dir=ROOT / 'build')
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / 'instance'
        self.source_world = self.source / 'saves/example'
        self.target = self.root / 'fixture'
        self.world = self.target / 'saves/chunk-profile'
        self.level(self.source_world, 1)
        self.level(self.world, 0)
        self.natural = self.world / RUN.RIVER_MARKERS[0]
        self.write_nbt(self.natural, self.compound('data', self.tag(1, 'enabled', b'\x00'),
                       self.tag(3, 'version', struct.pack('>i', 10)), self.tag(4, 'seed', struct.pack('>q', 17)),
                       self.tag(3, 'scale', struct.pack('>i', 1))))
        self.candidate = self.root / 'candidate.jar'
        with zipfile.ZipFile(self.candidate, 'w') as archive:
            archive.writestr('META-INF/neoforge.mods.toml', '[[mods]]\nmodId="terrain_diffusion_mc"\n')
            archive.writestr('com/github/xandergos/terraindiffusionmc/world/river/SurfaceRiverTiles.class', b'v3')
        self.args = argparse.Namespace(without_streams=True, td_jar=self.candidate)
        self.manifest = {
            'td_surface_rivers': RUN._td_surface_setup(self.args, self.source, self.source_world),
            'seed': 17, 'scale': 1,
            'files': {'mods/td.jar': {'sha256': 'replacement'}, 'mods/other.jar': {}},
            'source_files': {'mods/td.jar': {}, 'mods/other.jar': {}, 'mods/streams.jar': {}},
            'streams_ablation': {'enabled': True, 'natural_river_profile': {'enabled': 0},
                                 'removed_artifact': {'mod_id': 'streamsreflowing', 'source_filename': 'streams.jar'}},
            'streams_cache': {'enabled': False},
            'terrain_diffusion_artifact': {'kind': 'replacement', 'source_filename': 'td.jar', 'sha256': 'replacement'},
        }

    def test_already_disabled_natural_profile_keeps_file_bytes(self):
        initial = self.natural.read_bytes()
        result = RUN.disable_natural_rivers(self.natural)
        self.assertEqual(result['previous_enabled'], 0)
        self.assertEqual(result['enabled'], 0)
        self.assertEqual(self.natural.read_bytes(), initial)

    def test_prepare_keeps_structure_generation_and_excludes_river_inputs(self):
        initial_level = (self.source_world / 'level.dat').read_bytes()
        self.assertEqual(self.manifest['td_surface_rivers']['generate_features'], 1)
        RUN._verify_staged_streams_cache(self.target, self.manifest)
        for excluded in RUN.TD_SURFACE_EXCLUDED:
            with self.subTest(excluded=excluded):
                path = self.world / excluded
                path.parent.mkdir(parents=True, exist_ok=True)
                path.touch()
                with self.assertRaisesRegex(RuntimeError, 'prior river caches'):
                    RUN._verify_staged_streams_cache(self.target, self.manifest)
                path.unlink()
        self.level(self.world, 1)
        with self.assertRaisesRegex(RuntimeError, 'initialized=0'):
            RUN._verify_staged_streams_cache(self.target, self.manifest)
        self.assertEqual((self.source_world / 'level.dat').read_bytes(), initial_level)

    def test_prepare_stages_only_the_replacement_and_retained_mods(self):
        self._prepare_copy(False)

    def test_realism_preview_stages_only_active_mods_and_adds_missing_profile(self):
        # The installed save persists a marker but omits the disabled flag.
        self.write_nbt(self.source_world / 'data/terrain_diffusion_river_preview.dat',
                       self.compound('data', self.tag(3, 'version', struct.pack('>i', 2))))
        with patch.object(RUN.launch, 'NEO', RUN.PREVIEW_NEO):
            self._prepare_copy(True)

    def test_preview_can_stage_an_explicit_original_profile(self):
        with patch.object(RUN.launch, 'NEO', RUN.PREVIEW_NEO):
            self._prepare_copy(True, 1)

    def test_independent_clone_keeps_profile_five(self):
        with patch.object(RUN.launch, 'NEO', RUN.PREVIEW_NEO):
            self._prepare_copy(True, 5)

    def test_independent_clone_keeps_profile_six_default(self):
        with patch.object(RUN.launch, 'NEO', RUN.PREVIEW_NEO):
            self._prepare_copy(True, 6)

    def test_independent_clone_verifies_saved_revision(self):
        with patch.object(RUN.launch, 'NEO', RUN.PREVIEW_NEO):
            self._prepare_copy(True, 6, 1)

    def test_installed_profile_six_preserves_packs_and_habitat(self):
        with patch.object(RUN.launch, 'NEO', RUN.PREVIEW_NEO):
            self._prepare_copy(True, 6, preserve=True)

    def test_existing_profile_and_explicit_zero_tags_are_updated_in_place(self):
        for profile in range(1, 7):
            fields = {RUN.BIOME_SOURCE: (10, 0, 32, None),
                      RUN.BIOME_SOURCE + ('type',): (8, 1, 2, RUN.independent.EXPECTED['type']),
                      RUN.BIOME_SOURCE + ('natural_biomes',): (1, 3, 4, 1),
                      RUN.BIOME_PROFILE: (3, 8, 12, profile), RUN.HABITAT_REVISION: (3, 24, 28, 0)}
            self.assertEqual(RUN._profile_edit(fields, 6), (8, 12, struct.pack('>i', 6)))
            self.assertEqual(RUN._biome_int_edit(fields, RUN.HABITAT_REVISION, 1), (24, 28, struct.pack('>i', 1)))

    def test_habitat_revision_requires_explicit_opt_in_with_independent_default_profile(self):
        base = ['run.py', 'prepare', 'fixture', '--plan', '--world', 'example', '--td-surface-rivers',
                '--without-streams', '--td-jar', str(self.candidate), '--realism-preview',
                '--independent-biomes', '--independent-companion', 'family.jar']
        for flags, expected in (([], 0), (['--habitat-revision', '1'], 1), (['--habitat-revision', '2'], 2)):
            with patch.object(RUN.sys, 'argv', [*base, *flags]), patch.object(RUN, 'prepare') as prepare:
                RUN.main()
                self.assertEqual(prepare.call_args.args[0].habitat_revision, expected)

    def test_habitat_revision_rejects_unsupported_inputs(self):
        for profile, independent, revision in ((5, True, 1), (6, False, 1), (6, True, True), (6, True, 3), (5, True, 2), (6, False, 2)):
            with self.subTest(profile=profile, independent=independent, revision=revision), self.assertRaises(RuntimeError):
                RUN._habitat_revision(dict(biome_profile=profile, independent_biomes=independent,
                                           habitat_revision=revision))
        self.args.habitat_revision = 1
        with self.assertRaisesRegex(RuntimeError, 'does not support habitat_revision'):
            RUN._td_surface_setup(self.args, self.source, self.source_world)
        with zipfile.ZipFile(self.candidate, 'a') as jar:
            jar.writestr('com/github/xandergos/terraindiffusionmc/world/TerrainDiffusionBiomeSource.class',
                         b'habitat_revision')
        for tag, revision, error in ((self.tag(8, 'ecology_showcase', b'\x00\x01x'), 1, 'ecology_showcase'),
                                     (self.tag(3, 'habitat_revision', struct.pack('>i', 1)), 0, 'original world')):
            for name in reversed(RUN.BIOME_SOURCE):
                tag = self.compound(name, tag)
            self.write_nbt(self.source_world / 'level.dat', tag)
            self.args.habitat_revision = revision
            with self.assertRaisesRegex(RuntimeError, error):
                RUN._td_surface_setup(self.args, self.source, self.source_world)

    def test_river_preview_marker_does_not_enable_realism(self):
        marker = self.source_world / 'data/terrain_diffusion_river_preview.dat'
        self.write_nbt(marker, self.compound('data', self.tag(1, 'enabled', b'\x00')))
        self.assertNotIn('biome_profile', RUN._td_surface_setup(self.args, self.source, self.source_world))
        self.write_nbt(marker, self.compound('data', self.tag(1, 'enabled', b'\x01')))
        with self.assertRaisesRegex(RuntimeError, 'without enabled river preview'):
            RUN._td_surface_setup(self.args, self.source, self.source_world)

    def _prepare_copy(self, preview, profile=None, revision=0, *, preserve=False):
        mods = self.source / 'mods'
        mods.mkdir()
        td = mods / 'terrain-diffusion-mc-installed.jar'
        removed = mods / 'StreamsReflowing-installed.jar'
        for artifact, mod in ((td, 'terrain_diffusion_mc'), (removed, 'streamsreflowing')):
            with zipfile.ZipFile(artifact, 'w') as archive:
                archive.writestr('META-INF/neoforge.mods.toml', f'[[mods]]\nmodId="{mod}"\n')
        other = mods / 'other.jar'
        other.write_bytes(b'untouched')
        (self.source / 'options.txt').write_text('resourcePacks:[]\n', encoding='utf-8')
        config = self.source / 'config'
        config.mkdir()
        (config / 'iris.properties').write_text('enableShaders=true\n', encoding='utf-8')
        (config / 'terrain-diffusion-mc.properties').write_text('', encoding='utf-8')
        (self.source.parent / 'instance.cfg').write_text('JvmArgs=-XX:+UseZGC\n', encoding='utf-8')
        (self.source.parent / 'mmc-pack.json').write_text(json.dumps({'components': [
            {'uid': 'net.minecraft', 'version': RUN.launch.MC},
            {'uid': 'net.neoforged', 'version': RUN.launch.NEO},
        ]}), encoding='utf-8')
        self.write_nbt(self.source_world / 'data/terrain_diffusion_world_settings.dat',
                       self.compound('data', self.tag(3, 'scale', struct.pack('>i', 1))))
        (self.source_world / RUN.RIVER_MARKERS[0]).write_bytes(self.natural.read_bytes())
        for name in ('region', 'streamsreflowing', RUN.TD_SURFACE_CACHE):
            (self.source_world / name).mkdir()
        (self.source_world / 'region/r.0.0.mca').write_bytes(b'original chunks')
        (self.source_world / RUN.RIVER_MARKERS[1]).write_text('old marker', encoding='utf-8')
        standalone = profile in (5, 6) and not preserve
        family = None
        if standalone:
            family = dict(file='mods/other.jar', path=str(other),
                          original=dict(sha256=RUN.launch.sha256(other), bytes=other.stat().st_size))
            family['staged'] = family['original']
        if standalone or preserve:
            with zipfile.ZipFile(mods / 'Terralith_fixture.jar', 'w') as jar:
                jar.writestr('META-INF/neoforge.mods.toml', '[[mods]]\nmodId="terralith"')
            pack = self.source / RUN.independent.ZIP
            pack.parent.mkdir(parents=True)
            presets = ROOT / 'neoforge/src/main/resources/compat'
            key = RUN.independent.PRESET
            with zipfile.ZipFile(pack, 'w') as jar:
                jar.write(presets / 'td_realism' / key, key)
            with zipfile.ZipFile(self.candidate, 'a') as jar:
                jar.write(presets / 'td_independent' / key, 'compat/td_independent/' + key)
                for name in ('world/TerrainDiffusionBiomeSource', 'pipeline/RealisticTerrain$TerrainTrace',
                             'pipeline/RegionalStrata', 'world/ecology/CanopyPolicy$Crown', 'world/river/SurfaceLakes$Fill$Cut'):
                    jar.writestr('com/github/xandergos/terraindiffusionmc/' + name + '.class',
                                 b'habitat_revision DRYLAND_HABITAT_REVISION')
        if preview:
            removed = removed.rename(removed.with_suffix('.jar.disabled'))
            with zipfile.ZipFile(self.candidate, 'a') as archive:
                archive.writestr('com/github/xandergos/terraindiffusionmc/world/Realism.class', b'profile3')
                archive.writestr('com/github/xandergos/terraindiffusionmc/world/river/SurfaceRiverMouth$Shelf.class', b'v9')
                archive.writestr('com/github/xandergos/terraindiffusionmc/world/river/SurfaceLakes.class', b'v10')
            source_id = b'terrain-diffusion-mc:terrain_diffusion'
            source_settings = (self.tag(3, 'biome_profile', struct.pack('>i', 6)),
                               self.tag(3, 'habitat_revision', struct.pack('>i', 2))) if preserve else (
                                   self.tag(1, 'terralith', b'\x01'),)
            nbt = self.compound('biome_source', self.tag(8, 'type', struct.pack('>H', len(source_id)) + source_id),
                                self.tag(1, 'natural_biomes', b'\x01'), *source_settings)
            pack_id = RUN.independent.OLD_ZIP.encode()
            packs = self.compound('DataPacks', self.tag(9, 'Enabled', struct.pack('>BIH', 8, 1, len(pack_id)) + pack_id),
                                  self.tag(9, 'Disabled', struct.pack('>BI', 8, 0)))
            dims = self.compound('dimensions', self.compound('minecraft:overworld', self.compound('generator', nbt)))
            self.write_nbt(self.source_world / 'level.dat',
                           self.compound('Data', packs, self.tag(1, 'initialized', b'\x01'),
                                         self.compound('WorldGenSettings', dims,
                                                       self.tag(1, 'generate_features', b'\x01'),
                                                       self.tag(4, 'seed', struct.pack('>q', 17)))))
            with self.assertRaisesRegex(RuntimeError, 'verified disabled'):
                RUN._disabled_streams(self.source)
        original = {path: path.read_bytes() for path in self.source.rglob('*') if path.is_file()}
        args = argparse.Namespace(**vars(self.args), name='prepared', world=self.source_world.name,
                                  realism_preview=preview, preview_profile=profile,
                                  independent_biomes=standalone, habitat_revision=revision,
                                  td_surface_rivers=True, decoder_fp16=None, decoder_precision=None, no_shaders=False)
        with (patch.object(RUN, 'WORK', self.root), patch.object(RUN, 'manifest_root', None),
              patch.object(RUN.launch, 'DEFAULT_INSTANCE', self.source),
              patch.object(RUN, '_independent_companion', return_value=family),
              patch.object(RUN.launch, 'production_libraries'),
              patch.object(RUN, 'STREAMS3_SHA', RUN.launch.sha256(removed)),
              patch.object(RUN, 'require_live_inputs'), patch.object(RUN, 'active_java_workload', return_value=False)):
            target = RUN._prepare(args)
            if preview:
                manifest = RUN.reuse.read(target / 'input-manifest.json')
                RUN.reuse.identity(manifest)
                RUN.reuse.validate_fixture(RUN, target, manifest)
                self.assertEqual(manifest['td_surface_rivers']['source_biome_profile'], 6 if preserve else 1)
                self.assertIsNone(manifest['streams_ablation']['removed_artifact'])
                self.assertEqual(manifest['streams_ablation']['disabled_artifact']['source_filename'], removed.name)
                staged = target / 'saves/chunk-profile/level.dat'
                parser = RUN.helper()
                expected = 3 if profile is None else profile
                self.assertEqual(manifest['td_surface_rivers']['biome_profile'], expected)
                self.assertEqual(manifest['td_surface_rivers']['version'], {1: 9, 3: 10, 5: 11, 6: 12}[expected])
                if preserve:
                    self.assertNotIn(f'overworld biome_profile={expected}', manifest['world_edits'])
                else:
                    self.assertIn(f'overworld biome_profile={expected}', manifest['world_edits'])
                self.assertEqual(parser.nbt_fields(gzip.decompress(staged.read_bytes()))[RUN.BIOME_PROFILE][3], expected)
                self.assertFalse((staged.parent / 'region').exists())
                self.assertEqual({path: path.read_bytes() for path in self.source.rglob('*') if path.is_file()}, original)
                fields = parser.nbt_fields(gzip.decompress(staged.read_bytes()))
                if preserve:
                    self._verify_preserved_copy(target, manifest, staged, args)
                    return
                elif not revision:
                    self.assertNotIn(RUN.HABITAT_REVISION, fields)
                    self.assertNotIn('habitat_revision', manifest['td_surface_rivers'])
                else:
                    self.assertEqual(fields[RUN.HABITAT_REVISION][3], 1)
                    self.assertEqual(manifest['td_surface_rivers']['habitat_revision'], 1)
                    with patch.object(RUN, '_prepare', return_value=target) as prepare:
                        RUN.reuse.materialize(RUN, argparse.Namespace(), manifest)
                        self.assertEqual(prepare.call_args.args[0].habitat_revision, 1)
                    directory = staged.parent / RUN.TD_SURFACE_CACHE
                    tile = directory / '0_0/0_0/input.bin.gz'
                    tile.parent.mkdir(parents=True)
                    tile.touch()
                    header = RUN.TD_SURFACE_HEADER.pack(0x54445349, 12, 17, 1, 1, 30, 6, 256, 32, 512, 1024, 0, 0)
                    (directory / 'infinite.bin.gz').write_bytes(gzip.compress(header))
                    receipt = RUN._td_surface_receipt(target, manifest)
                    self.assertEqual(receipt['independent_biomes']['habitat_revision'], 1)
                    parser.patch_nbt(staged, {RUN.HABITAT_REVISION: 0})
                    with self.assertRaisesRegex(ValueError, 'saved biome source'):
                        RUN._td_surface_receipt(target, manifest)
                if standalone:
                    return
                parser.patch_nbt(staged, {RUN.BIOME_PROFILE: 2})
                with self.assertRaisesRegex(RuntimeError, f'biome_profile {expected}'):
                    RUN._verify_td_surface_inputs(target, manifest)
                return
        manifest = json.loads((target / 'input-manifest.json').read_text(encoding='utf-8'))
        RUN._verify_staged_streams_cache(target, manifest)
        self.assertTrue(manifest['td_surface_rivers']['source_td_surface_cache'])
        self.assertEqual(manifest['streams_ablation']['natural_river_profile']['previous_enabled'], 0)
        self.assertEqual(manifest['active_mod_jars'], 2)
        self.assertEqual({p.name: p.read_bytes() for p in (target / 'mods').iterdir()},
                         {td.name: self.candidate.read_bytes(), other.name: other.read_bytes()})
        self.assertEqual({path: path.read_bytes() for path in self.source.rglob('*') if path.is_file()}, original)

    def _verify_preserved_copy(self, target, manifest, level, args):
        setup = manifest['td_surface_rivers']
        self.assertNotIn('independent_biomes', setup)
        self.assertEqual(setup['habitat_revision'], 2)
        self.assertEqual(setup['preserved_biome_settings']['data_packs']['Enabled'], [RUN.independent.OLD_ZIP])
        for path in (RUN.independent.ZIP, 'mods/Terralith_fixture.jar'):
            self.assertEqual((target / path).read_bytes(), (self.source / path).read_bytes())

        with patch.object(RUN, '_prepare', return_value=target) as prepare:
            RUN.reuse.materialize(RUN, argparse.Namespace(), manifest)
            restored = prepare.call_args.args[0]
            self.assertEqual((restored.preview_profile, restored.habitat_revision), (6, 0))
            self.assertFalse(restored.independent_biomes)

        parser = RUN.helper()
        initial = level.read_bytes()
        parser.patch_nbt(level, {RUN.HABITAT_REVISION: 0})
        with self.assertRaisesRegex(RuntimeError, 'habitat_revision=2'):
            RUN._verify_td_surface_inputs(target, manifest)
        level.write_bytes(initial)

        directory = level.parent / RUN.TD_SURFACE_CACHE
        tile = directory / '0_0/0_0/input.bin.gz'
        tile.parent.mkdir(parents=True)
        tile.touch()
        header = RUN.TD_SURFACE_HEADER.pack(0x54445349, 12, 17, 1, 1, 30, 6, 256, 32, 512, 1024, 0, 0)
        (directory / 'infinite.bin.gz').write_bytes(gzip.compress(header))
        receipt = RUN._td_surface_receipt(target, manifest)
        self.assertEqual(receipt['preserved_biome_settings'], dict(biome_profile=6, habitat_revision=2))
        level.write_bytes(gzip.compress(gzip.decompress(initial).replace(RUN.independent.OLD_ZIP.encode(),
                                                                        b'x' * len(RUN.independent.OLD_ZIP))))
        with self.assertRaisesRegex(RuntimeError, 'data pack selection changed'):
            RUN._td_surface_receipt(target, manifest)

        original = self.source_world / 'level.dat'
        parser.patch_nbt(original, {RUN.BIOME_PROFILE: 5})
        with self.assertRaisesRegex(RuntimeError, 'saved natural TD biome source'):
            RUN._td_surface_setup(args, self.source, self.source_world)

    def test_fresh_jvm_only_uses_infinite_switches_from_manifest(self):
        cfg = self.target / 'source-instance.cfg'
        cfg.write_text('JvmArgs=-XX:+UseZGC\n', encoding='utf-8')
        self.assertEqual(RUN._launch_settings(cfg, self.args, self.manifest, False)[2],
                         ['td.rivers.surface=true', 'td.rivers.mode=infinite'])
        self.assertEqual(RUN._launch_settings(cfg, self.args, self.manifest, True)[2], [])
        self.assertEqual(RUN._launch_settings(cfg, self.args, {}, False)[2], [])

    def test_launch_requires_v3_marker_for_prepared_seed_and_new_tiles(self):
        directory = self.world / RUN.TD_SURFACE_CACHE
        tile = directory / '0_0/0_0/input.bin.gz'
        tile.parent.mkdir(parents=True)
        marker = directory / 'infinite.bin.gz'
        with self.assertRaisesRegex(RuntimeError, 'v3 world marker'):
            RUN._td_surface_receipt(self.target, self.manifest)
        header = RUN.TD_SURFACE_HEADER.pack(0x54445349, 3, 17, 1, 1, 30, 2, 256, 32, 512, 32, 0, 0)
        marker.write_bytes(gzip.compress(header, mtime=0))
        with self.assertRaisesRegex(RuntimeError, 'no persisted terrain tiles'):
            RUN._td_surface_receipt(self.target, self.manifest)
        tile.touch()
        self.assertEqual(RUN._td_surface_receipt(self.target, self.manifest)['tiles'], 1)
        with self.assertRaisesRegex(RuntimeError, 'does not match'):
            RUN._td_surface_receipt(self.target, dict(self.manifest, seed=18))

    def test_standalone_defaults_to_six_and_keeps_explicit_older_profiles(self):
        root = 'com/github/xandergos/terraindiffusionmc/'
        with zipfile.ZipFile(self.candidate, 'a') as jar:
            for name in ('world/Realism', 'pipeline/RealisticTerrain$TerrainTrace', 'pipeline/RegionalStrata',
                         'world/river/SurfaceLakes'):
                jar.writestr(root + name + '.class', b'fixture')
        self.args.realism_preview = self.args.independent_biomes = True
        with (patch.object(RUN, '_profile_edit'), patch.object(RUN.independent, 'exclusions', return_value={}),
              patch.object(RUN, '_independent_companion'), patch.object(RUN.independent, 'level_edits')):
            with self.assertRaisesRegex(RuntimeError, 'Profile 6'):
                RUN._td_surface_setup(self.args, self.source, self.source_world)
            with zipfile.ZipFile(self.candidate, 'a') as jar:
                jar.writestr(root + 'world/ecology/CanopyPolicy$Crown.class', b'fixture')
            with self.assertRaisesRegex(RuntimeError, 'Profile 6'):
                RUN._td_surface_setup(self.args, self.source, self.source_world)
            with zipfile.ZipFile(self.candidate, 'a') as jar:
                jar.writestr(root + 'world/river/SurfaceLakes$Fill$Cut.class', b'fixture')
            for saved, expected, river in ((None, 6, 12), (3, 3, 10), (4, 4, 11), (5, 5, 11), (6, 6, 12)):
                self.args.preview_profile = saved
                result = RUN._td_surface_setup(self.args, self.source, self.source_world)
                self.assertEqual((result['biome_profile'], result['version']), (expected, river))

    def test_marker_must_match_the_selected_natural_profile(self):
        directory = self.world / RUN.TD_SURFACE_CACHE
        tile = directory / '0_0/0_0/input.bin.gz'
        tile.parent.mkdir(parents=True)
        tile.touch()
        for version, profile in ((10, 3), (11, 4), (11, 5), (12, 6), (10, 4), (11, 3), (9, 4), (9, 5), (10, 5), (11, 6), (12, 5)):
            header = RUN.TD_SURFACE_HEADER.pack(0x54445349, version, 17, 1, 1, 30, profile, 256, 32, 512, 1024, 0, 0)
            (directory / 'infinite.bin.gz').write_bytes(gzip.compress(header, mtime=0))
            manifest = dict(self.manifest, td_surface_rivers=dict(version=version, biome_profile=profile))
            if (version, profile) in ((10, 3), (11, 4), (11, 5), (12, 6)):
                self.assertEqual(RUN._td_surface_receipt(self.target, manifest)['natural_profile'], profile)
            else:
                with self.assertRaisesRegex(RuntimeError, 'does not match'):
                    RUN._td_surface_receipt(self.target, manifest)

    def test_candidate_requires_its_own_river_marker_even_when_seed_matches(self):
        manifests = {3: self.manifest}
        for version, name in ((4, 'SurfaceRiverPlan$ReachHydraulics'), (5, 'SurfaceRiverMorphology'),
                              (6, 'SurfaceRiverShore'), (7, 'SurfaceRiverChannel'), (8, 'SurfaceRiverMouth'),
                              (9, 'SurfaceRiverMouth$Shelf')):
            with zipfile.ZipFile(self.candidate, 'a') as archive:
                archive.writestr(f'com/github/xandergos/terraindiffusionmc/world/river/{name}.class', b'')
            setup = RUN._td_surface_setup(self.args, self.source, self.source_world)
            self.assertEqual(setup['version'], version)
            manifests[version] = dict(self.manifest, td_surface_rivers=setup)
            RUN._verify_staged_streams_cache(self.target, manifests[version])
        directory = self.world / RUN.TD_SURFACE_CACHE
        tile = directory / '0_0/0_0/input.bin.gz'
        tile.parent.mkdir(parents=True)
        tile.touch()
        for version in manifests:
            header = RUN.TD_SURFACE_HEADER.pack(0x54445349, version, 17, 1, 1, 30, 2, 256, 32, 512, 1024, 0, 0)
            (directory / 'infinite.bin.gz').write_bytes(gzip.compress(header, mtime=0))
            self.assertEqual(RUN._td_surface_receipt(self.target, manifests[version])['version'], version)
            preview = dict(manifests[version], td_surface_rivers={'version': version, 'biome_profile': 3})
            with self.assertRaisesRegex(RuntimeError, 'does not match'):
                RUN._td_surface_receipt(self.target, preview)
            for other, manifest in manifests.items():
                if version != other:
                    with self.subTest(marker=version, expected=other), self.assertRaisesRegex(RuntimeError, 'does not match'):
                        RUN._td_surface_receipt(self.target, manifest)

    def test_cli_requires_prepare_with_streams_removed_and_explicit_td_build(self):
        for case in (['prepare', 'fixture', '--td-surface-rivers'],
                     ['prepare', 'fixture', '--habitat-revision', '1'],
                     ['prepare', 'fixture', '--habitat-revision', '1', '--independent-biomes', '--preview-profile', '5'],
                     ['run', 'fixture', '--habitat-revision', '1'],
                     ['run', 'fixture', '--td-surface-rivers'],
                     ['prepare', 'fixture', '--td-surface-rivers', '--td-jar', str(self.candidate)],
                     ['prepare', 'fixture', '--td-surface-rivers', '--without-streams', '--td-jar',
                      str(self.candidate), '--copy-streams-cache']):
            with (self.subTest(case=case), patch.object(RUN.sys, 'argv', ['run.py', *case]),
                  contextlib.redirect_stderr(Mock())):
                with self.assertRaises(SystemExit) as stopped:
                    RUN.main()
                self.assertEqual(stopped.exception.code, 2)


class DecoderPrecisionFixtureTest(unittest.TestCase):
    def setUp(self):
        root = ROOT / "build/chunk-profile"
        root.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(prefix="test-decoder-fp16-", dir=root)
        self.path = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def test_rejects_wrong_size_and_hash(self):
        wrong_size = self.path / "wrong-size.onnx"
        wrong_size.write_bytes(b"not a decoder")
        with self.assertRaisesRegex(RuntimeError, "byte length"):
            RUN.fp16_decoder_identity(wrong_size)
        wrong_hash = self.path / "wrong-hash.onnx"
        with wrong_hash.open("wb") as stream:
            stream.truncate(RUN.FP16_DECODER_BYTES)
        with self.assertRaisesRegex(RuntimeError, "SHA-256"):
            RUN.fp16_decoder_identity(wrong_hash)

    def test_records_pinned_candidate_provenance(self):
        candidate = self.path / "candidate.onnx"
        with candidate.open("wb") as stream:
            stream.truncate(RUN.FP16_DECODER_BYTES)
        with patch.object(RUN.launch, "sha256", return_value=RUN.FP16_DECODER_SHA256):
            identity = RUN.fp16_decoder_identity(candidate)
        self.assertEqual(identity, {
            "path": str(candidate.resolve()),
            "sha256": RUN.FP16_DECODER_SHA256,
            "bytes": RUN.FP16_DECODER_BYTES,
            "validated_sha256": RUN.FP16_DECODER_SHA256,
        })

    def test_sets_clone_property_and_rejects_duplicate_setting(self):
        config = self.path / "terrain-diffusion-mc.properties"
        config.write_text("inference.device=gpu\ninference.decoder_precision=fp32\n", encoding="utf-8")
        RUN.set_property(config, "inference.decoder_precision", "fp16")
        self.assertEqual(config.read_text(encoding="utf-8"),
                         "inference.device=gpu\ninference.decoder_precision=fp16\n")
        RUN.set_property(config, "inference.new_setting", "enabled")
        self.assertTrue(config.read_text(encoding="utf-8").endswith("inference.new_setting=enabled\n"))
        config.write_text("inference.decoder_precision=fp32\ninference.decoder_precision=fp32\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "at most one"):
            RUN.set_property(config, "inference.decoder_precision", "fp16")

    def test_reads_effective_precision_and_rejects_invalid_duplicate_config(self):
        config = self.path / "terrain-diffusion-mc.properties"
        config.write_text("# inference.decoder_precision=fp16\ninference.decoder_precision = fp16\n", encoding="utf-8")
        self.assertEqual(RUN.property_value(config, "inference.decoder_precision"), "fp16")
        config.write_text("inference.decoder_precision=fp32\ninference.decoder_precision=fp16\n", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "at most one"):
            RUN.property_value(config, "inference.decoder_precision")


class RequestTelemetryAnalysisTest(unittest.TestCase):
    def test_telemetry_delta_and_origin_work_are_compact(self):
        before = {'requestTelemetry': {'schemaVersion': 2, 'enabled': True, 'fullCompleted': {'count': 1, 'computedWindows': 2, 'executionNanos': 3},
                  'groundCompleted': {'count': 0, 'computedWindows': 0, 'executionNanos': 0}, 'groundToFullUpgrade': {'count': 0, 'computedWindows': 0, 'executionNanos': 0},
                  'bothCompletedOverlap': {'count': 0, 'computedWindows': 0, 'executionNanos': 0}, 'sameKindRepeat': {'count': 0, 'computedWindows': 0, 'executionNanos': 0},
                  'postEvictionRecompute': {'count': 0, 'computedWindows': 0, 'executionNanos': 0}, 'queuedGroundReusedFull': 0, 'historyTrackedKeys': 1, 'historyDrops': 0, 'historyComplete': True,
                  'origins': [{'origin': 'STREAMS_DEMAND', 'full': {'count': 1}, 'ground': {'count': 0}}]}}
        after = {'requestTelemetry': {**before['requestTelemetry'], 'fullCompleted': {'count': 3, 'computedWindows': 5, 'executionNanos': 9},
                 'queuedGroundReusedFull': 2, 'origins': [{'origin': 'STREAMS_DEMAND', 'full': {'count': 3}, 'ground': {'count': 1}}], 'repeatExamples': ['x']}}
        value = ANALYZE.request_telemetry(before, after)
        self.assertEqual(value['work_totals_delta']['fullCompleted']['count'], 2)
        self.assertEqual(value['scalar_delta']['queuedGroundReusedFull'], 2)
        self.assertEqual(value['origin_totals_delta']['STREAMS_DEMAND']['ground']['count'], 1)
        self.assertEqual(value['examples_after']['repeatExamples'], ['x'])
        self.assertEqual(value['schema_version'], 2)
        self.assertIn('postEvictionRecompute', {row['field'] for row in value['unsupported_fields']})

    def test_v1_suppresses_invalid_overlap_and_queued_reuse(self):
        base = {'enabled': True, 'fullCompleted': {'count': 0}, 'groundCompleted': {'count': 0},
                'groundToFullUpgrade': {'count': 0}, 'bothCompletedOverlap': {'count': 1},
                'sameKindRepeat': {'count': 0}, 'postEvictionRecompute': {'count': 0},
                'queuedGroundReusedFull': 2, 'historyTrackedKeys': 1, 'historyDrops': 0,
                'historyComplete': True, 'origins': [], 'overlapExamples': ['old']}
        after = {**base, 'bothCompletedOverlap': {'count': 9}, 'queuedGroundReusedFull': 20,
                 'sameKindRepeat': {'count': 2}, 'repeatExamples': ['repeat']}
        value = ANALYZE.request_telemetry({'requestTelemetry': base}, {'requestTelemetry': after})
        self.assertEqual(value['schema_version'], 1)
        self.assertNotIn('bothCompletedOverlap', value['work_totals_delta'])
        self.assertNotIn('queuedGroundReusedFull', value['scalar_delta'])
        self.assertNotIn('overlapExamples', value['examples_after'])
        self.assertEqual({row['field'] for row in value['unsupported_fields']},
                         {'bothCompletedOverlap', 'queuedGroundReusedFull', 'overlapExamples',
                          'postEvictionRecompute', 'postEvictionExamples'})

    def test_telemetry_absent_stays_compatible(self):
        self.assertIsNone(ANALYZE.request_telemetry({}, {}))

    def test_stage_window_delta_and_history_drops(self):
        before = {'windowTelemetry': {'decoder': {'computedWindows': 2, 'recomputedWindows': 0,
                   'trackedKeys': 2, 'historyDrops': 0}}}
        after = {'windowTelemetry': {'decoder': {'computedWindows': 5, 'recomputedWindows': 1,
                  'trackedKeys': 4, 'historyDrops': 2}, 'coarse': {'computedWindows': 1,
                  'recomputedWindows': 0, 'trackedKeys': 1, 'historyDrops': 0}}}
        value = ANALYZE.stage_window_telemetry(before, after)
        self.assertEqual(value['decoder']['delta']['computedWindows'], 3)
        self.assertEqual(value['decoder']['delta']['recomputedWindows'], 1)
        self.assertEqual(value['decoder']['history_drops_before_after'], [0, 2])
        self.assertEqual(value['decoder']['history_complete_before_after'], [True, False])

    def test_stage_generation_change_invalidates_delta(self):
        before = {'windowTelemetry': {'decoder': {'computedWindows': 2, 'recomputedWindows': 0,
                   'trackedKeys': 2, 'historyDrops': 0, 'historyGeneration': 7}}}
        after = {'windowTelemetry': {'decoder': {'computedWindows': 5, 'recomputedWindows': 1,
                  'trackedKeys': 4, 'historyDrops': 0, 'historyGeneration': 8}}}
        value = ANALYZE.stage_window_telemetry(before, after)['decoder']
        self.assertFalse(value['delta_valid'])
        self.assertIsNone(value['delta'])
        self.assertEqual(value['history_complete_before_after'], [False, False])

    def test_stage_window_missing_stays_compatible(self):
        self.assertIsNone(ANALYZE.stage_window_telemetry({}, {}))


class FastNoiseAuditReceiptTest(unittest.TestCase):
    def receipt(self, *, restart=False, delivery=True, chunk=True):
        value = {
            'fastnoiseBiomeAudit': {'status': 'passed',
                                     'cardinalities': [1, 2, 3, 4, 7, 8, 9, 10, 16, 17, 32, 33, 64,
                                                       33, 32, 17, 16, 10, 9, 8, 7, 4, 3, 2, 1],
                                     **({'mode': 'saved-chunk-reload'} if restart else {})},
            'fastnoiseClientDelivery': ({'status': 'passed', 'actualClientPacket': True}
                                         if delivery else {'status': 'failed'}),
            'saveFlushed': True,
            'phases': [{'chunks': [{'fastnoiseBiomeAudit': {'status': 'passed', 'biomeFingerprint': 'abc',
                                                             'maxBiomeCardinality': 10}}] if chunk else []}],
        }
        if restart:
            value['verifyRestart'] = True
        return value

    def test_fastnoise_receipt_requires_root_delivery_and_every_chunk(self):
        self.assertTrue(RUN._audit_passed(self.receipt()))
        self.assertFalse(RUN._audit_passed(self.receipt(delivery=False)))
        self.assertFalse(RUN._audit_passed(self.receipt(chunk=False)))

    def test_restart_receipt_requires_saved_reload_mode(self):
        receipt = self.receipt(restart=True)
        receipt['fastnoiseBiomeAudit'].pop('cardinalities')
        self.assertTrue(RUN._audit_passed(receipt))
        receipt = self.receipt(restart=True)
        receipt['fastnoiseBiomeAudit'].pop('mode')
        self.assertFalse(RUN._audit_passed(receipt))

    def test_fastnoise_receipt_requires_saved_delivery_and_cardinality_boundaries(self):
        receipt = self.receipt()
        receipt['saveFlushed'] = False
        self.assertFalse(RUN._audit_passed(receipt))
        receipt = self.receipt()
        receipt['fastnoiseBiomeAudit']['cardinalities'] = [1, 2, 3]
        self.assertFalse(RUN._audit_passed(receipt))
        receipt = self.receipt()
        receipt['phases'][0]['chunks'][0]['fastnoiseBiomeAudit']['maxBiomeCardinality'] = 8
        self.assertFalse(RUN._audit_passed(receipt))

    def test_saved_region_header_is_required(self):
        fixture_root = ROOT / 'build/chunk-profile'
        fixture_root.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='test-restart-region-', dir=fixture_root) as raw:
            world = Path(raw)
            region = world / 'region'
            region.mkdir()
            path = region / 'r.0.0.mca'
            path.write_bytes(b'\0' * 4096)
            self.assertFalse(RUN._saved_chunk_headers_present(world, [(0, 0)]))
            payload = bytearray(path.read_bytes())
            payload[:3] = b'\0\0\x02'
            path.write_bytes(payload)
            self.assertTrue(RUN._saved_chunk_headers_present(world, [(0, 0)]))

    def test_restart_mods_must_match_initial_manifest_and_diagnostic(self):
        fixture_root = ROOT / 'build/chunk-profile'
        fixture_root.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='test-restart-mods-', dir=fixture_root) as raw:
            target = Path(raw)
            mods = target / 'mods'
            mods.mkdir()
            original = mods / 'zfastnoise.jar'
            original.write_bytes(b'original-fastnoise')
            diagnostic = mods / 'chunk-profile.jar'
            diagnostic.write_bytes(b'diagnostic')
            digest = RUN.launch.sha256(diagnostic)
            manifest = {'files': {'mods/zfastnoise.jar': {'sha256': RUN.launch.sha256(original)}},
                        'input_overrides': {}}
            RUN._verify_initial_mods(target, manifest, digest)
            original.write_bytes(b'swapped-fastnoise')
            with self.assertRaisesRegex(RuntimeError, 'initial manifest'):
                RUN._verify_initial_mods(target, manifest, digest)

    def test_restart_snapshot_must_preexist_and_match(self):
        fixture_root = ROOT / 'build/chunk-profile'
        fixture_root.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='test-restart-snapshot-', dir=fixture_root) as raw:
            target = Path(raw)
            (target / 'config').mkdir()
            (target / 'config/settings').write_bytes(b'first')
            (target / 'mods').mkdir()
            (target / 'mods/diagnostic.jar').write_bytes(b'diagnostic')
            snapshot = RUN._freeze_restart_inputs(target)
            RUN._verify_restart_inputs(target, snapshot)
            (target / 'config/settings').write_bytes(b'changed-after-first-run')
            with self.assertRaisesRegex(RuntimeError, 'config'):
                RUN._verify_restart_inputs(target, snapshot)

    def test_global_packs_and_renderer_libraries_are_frozen(self):
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory)
            for folder, filename in (('moonlight-global-datapacks', 'plants.zip'),
                                     ('purescale_natives', 'upscaler.dll')):
                with self.subTest(folder=folder):
                    source = target / folder / filename
                    source.parent.mkdir()
                    source.write_bytes(b'installed')
                    snapshot = RUN._freeze_restart_inputs(target)
                    RUN._verify_restart_inputs(target, snapshot)
                    source.write_bytes(b'updated')
                    with self.assertRaisesRegex(RuntimeError, folder):
                        RUN._verify_restart_inputs(target, snapshot)

    def test_restart_snapshot_accepts_generated_streams_cache_then_freezes_it(self):
        fixture_root = ROOT / 'build/chunk-profile'
        fixture_root.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='test-restart-streams-cache-', dir=fixture_root) as raw:
            target = Path(raw)
            cache = target / 'saves/chunk-profile/streamsreflowing/minecraft_overworld'
            cache.mkdir(parents=True)
            # This is the cache state after the first lifecycle, including a
            # plate Streams legitimately generated after the boot hash check.
            (cache / 'r.1.0.srn').write_bytes(b'generated-route')
            (target / 'config').mkdir()
            (target / 'mods').mkdir()
            snapshot = RUN._freeze_restart_inputs(target)
            RUN._verify_restart_inputs(target, snapshot)
            (cache / 'r.1.0.srn').write_bytes(b'changed-after-freeze')
            with self.assertRaisesRegex(RuntimeError, 'saves/chunk-profile'):
                RUN._verify_restart_inputs(target, snapshot)


class WetlandSpatialAuditReceiptTest(unittest.TestCase):
    def receipt(self, target):
        csv = target / 'wetland-spatial.csv'
        csv.write_text('x,z,wetland\n0,0,false\n', encoding='utf-8')
        return {'wetlandSpatialAudit': {'status': 'passed', 'samples': 262144,
                                        'file': 'wetland-spatial.csv',
                                        'csvSha256': RUN.launch.sha256(csv)}}

    def test_requires_minimum_samples_relative_csv_and_hash(self):
        fixture_root = ROOT / 'build/chunk-profile'
        fixture_root.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='test-wetland-spatial-', dir=fixture_root) as raw:
            target = Path(raw)
            receipt = self.receipt(target)
            self.assertTrue(RUN._wetland_spatial_audit_passed(receipt, target))
            receipt['wetlandSpatialAudit']['samples'] = 262143
            self.assertFalse(RUN._wetland_spatial_audit_passed(receipt, target))
            receipt = self.receipt(target)
            (target / 'wetland-spatial.csv').write_text('altered', encoding='utf-8')
            self.assertFalse(RUN._wetland_spatial_audit_passed(receipt, target))

    def test_cli_passes_opt_in_flag_to_runner(self):
        with patch.object(RUN, 'exclusive_lock', return_value=contextlib.nullcontext()), \
             patch.object(RUN, 'run') as run, \
             patch.object(RUN.sys, 'argv', ['run.py', 'run', 'fixture', '--wetland-spatial-audit',
                                            '--wetland-sites=-2400,-2560;-1152,-2304;-1664,-1952;320,-1696']):
            RUN.main()
        self.assertTrue(run.call_args.args[0].wetland_spatial_audit)
        self.assertEqual(run.call_args.args[0].wetland_sites,
                         '-2400,-2560;-1152,-2304;-1664,-1952;320,-1696')
        self.assertFalse(run.call_args.kwargs['restart'])

    def test_wetland_sites_require_exactly_four_coordinate_pairs(self):
        sites = '-2400,-2560;-1152,-2304;-1664,-1952;320,-1696'
        self.assertEqual(RUN._wetland_sites(sites), sites)
        for invalid in ('-2400,-2560', '-2400,-2560;-1152,-2304;-1664,-1952',
                        '-2400,-2560;-1152,-2304;-1664,-1952;320,-1696;1,1',
                        '-2400,-2560;bad;-1664,-1952;320,-1696'):
            with self.assertRaisesRegex(RuntimeError, 'exactly four'):
                RUN._wetland_sites(invalid)


class WetlandWorkflowTest(unittest.TestCase):
    def setUp(self):
        fixture_root = ROOT / 'build/chunk-profile'
        fixture_root.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(prefix='test-wetland-workflow-', dir=fixture_root)
        self.root = Path(self.temp.name)
        self.args = argparse.Namespace(name='candidate', wetland_spatial_audit=True,
            wetland_sites=None, wetland_seed=None, wetland_baseline=None,
            fastnoise_biome_audit=False, side=1, chunk_x=0, chunk_z=0, regions='0,0',
            request_telemetry=False, streams_settle_seconds=0, streams_ground_marine=None,
            streams_batch_sampling=None, streams_ground_marine_audit=False, settle=45,
            phase_timeout=900)
        self.manifest = {'complete': True, 'seed': -42, 'scale': 1, 'versions': {'neoforge': 'test'},
                         'files': {}, 'expected_active_mod_jars': 0,
                         'terrain_diffusion_artifact': {'source_filename': 'td.jar'},
                         'fresh_level_dat_sha256': 'initial-world'}

    def tearDown(self):
        self.temp.cleanup()

    def prepare(self):
        target = self.root / self.args.name
        target.mkdir()
        (target / 'mods').mkdir()
        RUN.save(target / 'input-manifest.json', self.manifest)
        return target

    def baseline(self):
        baseline = self.root / 'baseline'
        baseline.mkdir()
        self.manifest['files'] = {'mods/td.jar': {'sha256': 'old-td'},
                                  'config/settings': {'sha256': 'same-settings'}}
        RUN.save(baseline / 'input-manifest.json', self.manifest)
        process = vars(self.args).copy()
        process.update(settle_seconds=45, phase_timeout_seconds=900)
        RUN.save(baseline / 'process.json', process)
        RUN.save(baseline / 'launch-result.json', {'exit_code': 0, 'timed_out': False, 'passed': True})
        csv = baseline / 'wetland-spatial.csv'
        csv.write_text('retained evidence', encoding='utf-8')
        self.receipt = {'status': 'success', 'wetlandSpatialAudit': {
            'status': 'passed', 'seed': -42, 'samples': 262144, 'windows': 4,
            'sideBlocks': 1024, 'stepBlocks': 4, 'file': csv.name, 'csvSha256': RUN.launch.sha256(csv),
            'sites': [{'name': name, 'center': [index * 1024, -512]} for index, name in
                      enumerate(('reed', 'mangrove', 'freshwater', 'riparian'))]}}
        RUN.save(baseline / 'receipt.json', self.receipt)
        self.args.wetland_baseline = baseline
        return baseline

    def test_manual_sites_require_matching_seed(self):
        self.args.wetland_sites = '0,0;4,4;8,8;12,12'
        with self.assertRaisesRegex(RuntimeError, 'requires --wetland-seed'):
            RUN._wetland_inputs(self.args, self.manifest, False)
        self.args.wetland_seed = 42
        with self.assertRaisesRegex(RuntimeError, 'seed differs'):
            RUN._wetland_inputs(self.args, self.manifest, False)
        self.args.wetland_seed = -42
        self.assertEqual(RUN._wetland_inputs(self.args, self.manifest, False)[0], self.args.wetland_sites)
        self.args.wetland_spatial_audit = False
        with self.assertRaisesRegex(RuntimeError, 'require --wetland-spatial-audit'):
            RUN._wetland_inputs(self.args, self.manifest, False)

    def test_baseline_inherits_sites_and_allows_td_implementation_change(self):
        baseline = self.baseline()
        self.manifest['files']['mods/td.jar']['sha256'] = 'new-td'
        sites, reference = RUN._wetland_inputs(self.args, self.manifest, False)
        self.assertEqual(sites, '0,-512;1024,-512;2048,-512;3072,-512')
        self.assertEqual(reference, str(baseline.resolve()))

    def test_mismatched_baseline_stops_entrypoint_before_build_or_game(self):
        self.baseline()
        self.manifest['seed'] = 99
        self.prepare()
        with patch.object(RUN, 'WORK', self.root), patch.object(RUN, 'build') as build, \
             patch.object(RUN.subprocess, 'Popen') as game, patch.object(RUN, '_audit_preflight') as preflight:
            with self.assertRaisesRegex(RuntimeError, 'baseline seed differs'):
                RUN.run(self.args)
        preflight.assert_not_called()
        build.assert_not_called()
        game.assert_not_called()

    def test_baseline_rejects_settings_order_failed_evidence_and_unknown_launch_settings(self):
        baseline = self.baseline()
        self.manifest['files']['config/settings']['sha256'] = 'changed'
        with self.assertRaisesRegex(RuntimeError, 'mods/settings/models/initial caches differ'):
            RUN._wetland_inputs(self.args, self.manifest, False)
        self.manifest['files']['config/settings']['sha256'] = 'same-settings'
        self.args.regions = '1,1;0,0'
        with self.assertRaisesRegex(RuntimeError, 'launch setting differs: regions'):
            RUN._wetland_inputs(self.args, self.manifest, False)
        self.args.regions = '0,0'
        result = {'exit_code': 0, 'timed_out': False, 'passed': False}
        RUN.save(baseline / 'launch-result.json', result)
        with self.assertRaisesRegex(RuntimeError, 'successful retained spatial evidence'):
            RUN._wetland_inputs(self.args, self.manifest, False)
        result['passed'] = True
        RUN.save(baseline / 'launch-result.json', result)
        process = json.loads((baseline / 'process.json').read_text(encoding='utf-8'))
        process.pop('settle_seconds')
        RUN.save(baseline / 'process.json', process)
        with self.assertRaisesRegex(RuntimeError, 'lacks matching launch setting: settle_seconds'):
            RUN._wetland_inputs(self.args, self.manifest, False)

    def test_failed_source_check_stops_entrypoint_before_build_or_game(self):
        target = self.prepare()
        with patch.object(RUN, 'WORK', self.root), patch.object(RUN.psutil, 'process_iter', return_value=[]), \
             patch.object(RUN.subprocess, 'run', return_value=argparse.Namespace(returncode=1)) as check, \
             patch.object(RUN, 'build') as build, patch.object(RUN.subprocess, 'Popen') as game:
            with self.assertRaisesRegex(RuntimeError, 'Audit preflight failed before game launch'):
                RUN.run(self.args)
        self.assertEqual(Path(check.call_args.args[0][-1]).name, 'test_macro_context.py')
        check.assert_called_once()
        build.assert_not_called()
        game.assert_not_called()
        self.assertEqual(json.loads((target / 'audit-preflight.json').read_text())['status'], 'failed')

    def test_unselected_audits_do_not_run_preflight_checks(self):
        with patch.object(RUN.subprocess, 'run') as check:
            RUN._audit_preflight(self.root, False, False)
        check.assert_not_called()

    def test_selected_preflights_are_recorded_in_order(self):
        with patch.object(RUN.subprocess, 'run', return_value=argparse.Namespace(returncode=0)) as check:
            RUN._audit_preflight(self.root, True, True)
        self.assertEqual([Path(call.args[0][-1]).name for call in check.call_args_list],
                         ['test_fastnoise_gate.py', 'test_macro_context.py', 'test_analyze_wetland_spatial.py'])
        self.assertEqual(json.loads((self.root / 'audit-preflight.json').read_text())['status'], 'passed')

    def test_csv_hash_and_claimed_count_do_not_certify_measured_geometry(self):
        self.baseline()
        target = self.prepare()
        columns = 'window,x,z,biomeId,elevation,wetness,marineInfluence,reedWeight,swampWeight,mangroveWeight,riparianWeight\n'
        rows = ''.join(f'{name},{x},{z},21,10,0.5,0,0,1,0,0\n'
                       for name in ('reed', 'mangrove', 'freshwater', 'riparian')
                       for z in (0, 4) for x in (0, 4, 8))
        csv = target / 'wetland-spatial.csv'
        csv.write_text(columns + rows, encoding='utf-8')
        self.receipt['wetlandSpatialAudit']['csvSha256'] = RUN.launch.sha256(csv)
        with self.assertRaisesRegex(RuntimeError, 'CSV geometry differs'):
            RUN._wetland_report(self.receipt, target, self.manifest, None, None)

class NativeBiomePlanPreflightTest(unittest.TestCase):
    def plan(self):
        return {
            'schema': 1,
            'windows': [{'id': 'one', 'minX': -32, 'maxX': -17, 'minZ': 16, 'maxZ': 31}],
            'regressionSites': [{'id': 'reported', 'x': -20, 'z': 20}],
            'explicitSites': [{'id': 'detail', 'x': -19, 'z': 21}],
            'inspectionRequests': [{'id': 'bank', 'x': -20, 'z': 20, 'kind': 'bank'}],
            'generationTraceSites': [{'x': -20, 'z': 20}],
            'maxSites': 16,
        }

    def test_accepts_native_whole_chunk_plan(self):
        RUN._validate_native_biome_plan(self.plan())

    def test_rejects_java_invalid_window_before_launch(self):
        plan = self.plan(); plan['windows'][0]['maxZ'] = 30
        with self.assertRaisesRegex(RuntimeError, 'inclusive whole chunks'):
            RUN._validate_native_biome_plan(plan)

    def test_rejects_duplicate_or_out_of_window_evidence(self):
        plan = self.plan(); plan['explicitSites'][0]['id'] = 'reported'
        with self.assertRaisesRegex(RuntimeError, 'unique and inside'):
            RUN._validate_native_biome_plan(plan)
        plan = self.plan(); plan['inspectionRequests'][0]['x'] = 0
        with self.assertRaisesRegex(RuntimeError, 'unique and inside'):
            RUN._validate_native_biome_plan(plan)


if __name__ == "__main__":
    unittest.main()
