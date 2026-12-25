"""Small Python-only safety tests. No client, build, real fixture or live save is opened."""
from __future__ import annotations

import argparse
from contextlib import redirect_stdout
from copy import deepcopy
import io
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
from types import SimpleNamespace
import unittest
from zipfile import ZipFile
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from chunk_profile import run as cli, reuse
from chunk_profile import test_compare_rpg as synthetic
runtime_evidence = reuse.runtime_evidence


class PrepLogTest(unittest.TestCase):
    def test_archive_only_after_this_invocations_game(self):
        args = SimpleNamespace(name="new", plan=False, offline_only=False, archive_trial=True)
        for status in ("reused", "planned", "offline"):
            reuse._finish_trial(args, None, {"status":status})
        for flag in ("plan", "offline_only"):
            with patch.object(args, flag, True):
                reuse._finish_trial(args, None, {"status":"ran"})
        with self.assertRaisesRegex(ValueError, "unrelated"):
            reuse._finish_trial(args, Path("new"), {"status":"ran", "source":{"name":"old"}})

    def test_successful_archive_keeps_original_measurement(self):
        from chunk_profile import analyze, archive_trial
        args = SimpleNamespace(name="new", plan=False, offline_only=False, archive_trial=True)
        with tempfile.TemporaryDirectory(dir=cli.ROOT / "build") as tmp:
            root = Path(tmp).resolve()
            run = root / args.name
            run.mkdir()
            source = dict(name=args.name, path=str(run), records={"sha": "ok"})
            record = dict(status="ran", source=deepcopy(source))
            with (patch.object(reuse.saved, "WORK", root),
                  patch.object(reuse.saved, "provenance", return_value=source["records"]),
                  patch.object(analyze, "summarize") as summary,
                  patch.object(archive_trial, "finish", return_value={"world_removed": True}) as archive):
                reuse._finish_trial(args, run, record)
                self.assertEqual(record["source"], source)
                self.assertTrue(record["archive"]["world_removed"])
                (run / "analysis.json").write_text("previous")
                with self.assertRaisesRegex(ValueError, "unrelated"):
                    reuse._finish_trial(args, run, record)
                summary.assert_called_once_with(run)
                archive.assert_called_once_with(run)

    def test_compare_legacy_against_pinned_runtime_only(self):
        with tempfile.TemporaryDirectory(dir=cli.ROOT / 'build') as tmp:
            a, b = Path(tmp) / "old", Path(tmp) / "new"
            synthetic.fixture(a)
            synthetic.fixture(b)
            stream = reuse.read(a / "input-manifest.json")["streams_setup"]["artifact"]
            self.enterContext(patch.object(reuse.saved, "STREAMS_SHA", stream["sha256"]))
            # Use identical mod bytes independent of ZIP entry timestamps.
            shutil.copyfile(a / "mods/td.jar", b / "mods/td.jar")
            shutil.copyfile(a / "input-manifest.json", b / "input-manifest.json")
            (a / "resources.csv").write_text("time,seconds\n1,5.0\n")
            for folder in (a, b):
                (folder / "logs/launcher.log").write_text(
                    "JVM identified as Eclipse Adoptium OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS\n"
                    "OpenGL Renderer: NVIDIA GeForce RTX 5070 Ti\nOpenGL Version: 4.6.0 NVIDIA 617.42\n"
                    "All dimensions are saved\n", encoding="utf8")
            recorded = reuse.read(b / "process.json")
            recorded.update(runtime=dict(latest_ns=1, drivers="test"), timeout_seconds=1800)
            synthetic.put(b / "process.json", recorded)
            self.assertEqual(reuse.saved.compare(a, b)["status"], "invalid")
            with patch.object(reuse, 'LEGACY_RUNTIMES', {reuse.compatibility_key(recorded["runtime"])}):
                for left, right in ((a,b), (b,a)):
                    report = reuse.saved.compare(left, right)
                    self.assertEqual(report["status"], "identical", report["errors"])
                    self.assertEqual(report["runtime_comparison"]["legacy"], a.name)
                recorded["runtime"]["latest_ns"] = 101_000_000_000
                synthetic.put(b / "process.json", recorded)
                self.assertEqual(reuse.saved.compare(a, b)["status"], "invalid")

    def test_prep_must_run_and_stay_active(self):
        with tempfile.TemporaryDirectory(dir=cli.ROOT / 'build') as tmp:
            path = Path(tmp)
            (path / 'logs').mkdir()
            log = path / 'logs/launcher.log'
            process = dict(runtime={}, instance_properties=[])
            success = 'All dimensions are saved\n[RPG Prep] Matched generators: true\n'
            active = '[RPG Prep] Rust marine distances active\n'
            for bad in (success, success + active + '[RPG Prep] Using original coast calculation'):
                log.write_text(bad, encoding='utf8')
                with self.assertRaisesRegex(reuse.INVALID, 'RPG Prep'):
                    reuse.validate_log(path, process, prep=True)
            log.write_text(success + active, encoding='utf8')
            reuse.validate_log(path, process, prep=True)


class LegacyLaunchGuardTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=HERE)
        self.addCleanup(temp.cleanup)
        self.target = Path(temp.name) / 'fixture'
        self.target.mkdir()
        (self.target / 'input-manifest.json').write_text(json.dumps(
            dict(complete=True, files={}, active_mod_jars=0, expected_active_mod_jars=0)))
        self.args = argparse.Namespace(name='fixture', streams_settle_seconds=0, request_telemetry=False)
        for mock in (patch.object(cli, 'WORK', self.target.parent),
                     patch.dict(os.environ, {'MC_TEST_PLAN': '0', 'MC_TEST_OFFLINE_ONLY': '0'}),
                     patch.object(cli, 'active_java_workload', return_value=False),
                     patch.object(cli, 'finished_client', side_effect=AssertionError('restore forbidden')),
                     patch.object(cli, 'build', side_effect=AssertionError('build forbidden')),
                     patch.object(cli.subprocess, 'Popen', side_effect=AssertionError('game forbidden'))):
            mock.start()
            self.addCleanup(mock.stop)

    def test_legacy_environment_and_namespace_cannot_launch(self):
        for flag in ('plan', 'offline_only'):
            for restart in (False, True):
                for env in (False, True):
                    with self.subTest(flag=flag, restart=restart, env=env), patch.object(cli, '_audit_preflight') as checks:
                        args = deepcopy(self.args)
                        if not env:
                            setattr(args, flag, True)
                        call = cli.run if env or flag == 'offline_only' else cli._launch
                        with patch.dict(os.environ, {'MC_TEST_' + flag.upper(): '1'} if env else {}):
                            with self.assertRaisesRegex(RuntimeError, 'Game launch blocked by --' + flag.replace('_', '-')):
                                call(args, restart=restart)
                        self.assertEqual(checks.call_count, int(not restart and flag == 'offline_only'))
        cli.subprocess.Popen.assert_not_called()
        cli.build.assert_not_called()

    def test_mode_changed_just_before_process_creation(self):
        jar = self.target / 'probe.jar'
        jar.write_bytes(b'mocked')

        def change_mode(*unused):
            os.environ['MC_TEST_OFFLINE_ONLY'] = '1'
            return {}

        with patch.object(cli, '_audit_preflight'), patch.object(cli, '_launch_settings', return_value=({}, 'zgc', [])), \
                patch.object(cli, 'build', return_value=jar), patch.object(cli.shutil, 'copy2'), \
                patch.object(cli, '_runtime', return_value=SimpleNamespace(libraries=None)), \
                patch.object(cli.launch, 'production_libraries', return_value=([], [], {})), \
                patch.object(cli.launch, 'extract_natives'), patch.object(cli.launch, 'make_command', return_value=[]), \
                patch.object(cli, '_process_settings', return_value={}), \
                patch.object(reuse, 'runtime_evidence', side_effect=change_mode), \
                self.assertRaisesRegex(RuntimeError, 'Game launch blocked by --offline-only'):
            cli._run_client(self.args, self.target, False)
        cli.subprocess.Popen.assert_not_called()


class ReuseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=HERE)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.work = self.root / 'profiles'
        self.old = self.work / 'previous'
        self.old.mkdir(parents=True)
        self.runtime = {'java': 'jdk', 'drivers': 'gpu', 'libraries': 'libraries', 'environment': 'options',
                        'command': 'command', 'latest_ns': 100}
        for mock in (patch.object(cli, 'WORK', self.work), patch.object(reuse, 'STORE', self.root / 'store'),
                     patch.object(cli.launch, 'make_command', return_value=[]),
                     patch.object(reuse, 'runtime_evidence', return_value=self.runtime),
                     patch.dict(os.environ, {'MC_TEST_PLAN': '0', 'MC_TEST_FORCE': '0', 'MC_TEST_OFFLINE_ONLY': '0'}),
                     patch.object(cli, '_prepare', side_effect=AssertionError('copy forbidden')),
                     patch.object(cli, '_launch', side_effect=AssertionError('launch forbidden')),
                     patch.object(cli, 'build', side_effect=AssertionError('build forbidden'))):
            mock.start()
            self.addCleanup(mock.stop)
        self.cfg = self.old / 'source-instance.cfg'
        self.cfg.write_text('JvmArgs=-XX:+UseZGC\nMinMemAlloc=1024\nMaxMemAlloc=2048\n')
        self.jar = self.root / 'probe.jar'
        self.jar.write_bytes(b'diagnostic')
        probe = patch.object(cli, 'cached_probe', return_value=self.jar)
        probe.start()
        self.addCleanup(probe.stop)
        self.manifest = {
            'complete': True, 'seed': -42, 'scale': 1,
            'versions': {'net.minecraft': cli.launch.MC, 'net.neoforged': cli.launch.NEO},
            'streams_cache': {'enabled': False}, 'streams_ablation': {'enabled': False},
            'source_world_metadata_sha256': {'level.dat': '1' * 64},
            'fresh_level_dat_sha256': '2' * 64, 'active_mod_jars': 1, 'expected_active_mod_jars': 1,
            'source_files': {}, 'terrain_addon': {'filename': 'terrain.jar', 'sha256': '3'*64, 'bytes': 12},
            'files': {'mods/terrain.jar': {'sha256': '3'*64, 'bytes': 12},
                      'saves/chunk-profile/level.dat': {'sha256': '1'*64, 'bytes': 33},
                      'source-instance.cfg': {'sha256': reuse.runner.sha256(self.cfg), 'bytes': self.cfg.stat().st_size}}}
        with patch.object(cli, 'run') as run, patch.object(sys, 'argv', ['run.py', 'run', self.old.name, '--plan']):
            cli.main()
        self.args = run.call_args.args[0]
        self.process = cli._process_settings(self.args, self.manifest, False, reuse.runner.sha256(self.jar),
                                             *cli._launch_settings(self.cfg, self.args, self.manifest, False),
                                             None, None, None)
        self.process.update(pid=1, start_epoch=5, runtime=self.runtime.copy())
        self.write('input-manifest', self.manifest)
        self.write('process', self.process)
        self.write('receipt', {'phases': []})
        self.write('launch-result', {'receipt': {'phases': [{'elapsedSeconds': 12.5}]}})
        (self.old / 'logs').mkdir()
        self.log = self.old / 'logs/launcher.log'
        self.log.write_text('All dimensions are saved\n')

    def write(self, name, obj):
        (self.old / (name+'.json')).write_text(json.dumps(obj))

    def invoke(self):
        with redirect_stdout(io.StringIO()):
            return cli.run(self.args)

    def test_lane_evidence_requires_real_overlap_storage_and_rust(self):
        required = ["All dimensions are saved", "[RPG Lane] Matched generators: true",
                    "[RPG Lane] reads=128 paired=4 modelMs=3500 overlapMs=700",
                    "[Decoder Storage] First shared gameplay window 256x256, owned bytes=262144",
                    "[RPG Climate] Rust active 870x870",
                    "[RPG Prep] Matched generators: true", "[RPG Prep] Rust marine distances active"]
        self.log.write_text("\n".join(required))
        reuse.validate_log(self.old, self.process, lane=True)
        for index in range(len(required)):
            self.log.write_text("\n".join(required[:index] + required[index+1:]))
            with self.assertRaises(ValueError):
                reuse.validate_log(self.old, self.process, lane=True)
        self.log.write_text("\n".join(required).replace("overlapMs=700", "overlapMs=0"))
        with self.assertRaises(ValueError):
            reuse.validate_log(self.old, self.process, lane=True)

    def test_column_evidence_needs_both_match_and_actual_reuse(self):
        required = ["All dimensions are saved", "[ColumnHeight] verified terrain inputs",
                    "[ColumnHeight] first raw terrain height reused"]
        self.log.write_text("\n".join(required))
        reuse.validate_log(self.old, self.process, column=True)
        for lines in (required[:2], required[::2], required + ["[ColumnHeight] original density retained"]):
            self.log.write_text("\n".join(lines))
            with self.assertRaisesRegex(ValueError, "ColumnHeight"):
                reuse.validate_log(self.old, self.process, column=True)

    def test_staged_file_same_size_mutation_is_rejected(self):
        (self.old / "mods").mkdir()
        self.manifest["expected_active_mod_jars"] = 0
        self.manifest["files"] = {self.cfg.name: self.manifest["files"][self.cfg.name]}
        reuse.validate_files(self.old, self.manifest)
        self.cfg.write_bytes(self.cfg.read_bytes().replace(b'1024', b'1280'))
        with self.assertRaisesRegex(RuntimeError, "Prepared input changed"):
            reuse.validate_files(self.old, self.manifest)

    def test_only_unrun_clones_accept_one_changed_extension(self):
        target = self.work / 'unused'
        (target / 'mods').mkdir(parents=True)
        dest = target / 'mods/terrain.jar'
        dest.write_bytes(b'original')
        m = deepcopy(self.manifest)
        m['files']['mods/terrain.jar'] = synthetic.record(dest)
        m['terrain_addon'] = dict(filename=dest.name, **synthetic.record(dest))
        cli.save(target / 'input-manifest.json', m)
        addon = self.root / dest.name
        with ZipFile(addon, 'w') as z:
            z.writestr('META-INF/neoforge.mods.toml', '[[mods]]\nmodId="rpgterrain"\n')
        args = SimpleNamespace(name=target.name, terrain_addon=addon, fresh_streams_3=True, update_addon=True,
                               plan=False, offline_only=False, force=False)
        with patch.object(reuse, 'live_match', return_value=None), self.assertRaisesRegex(RuntimeError, "changed"):
            cli.prepare(args)
        self.assertEqual(dest.read_bytes(), b'original')
        old_root = cli.manifest_root
        with patch.object(reuse, 'live_match', return_value=(target, m)), redirect_stdout(io.StringIO()):
            result = cli.prepare(args)
        self.assertIs(cli.manifest_root, old_root)
        self.assertEqual(result['status'], 'updated')
        self.assertEqual(dest.read_bytes(), addon.read_bytes())
        self.assertEqual(reuse.identity(reuse.read(target / 'input-manifest.json')), result['key'])
        self.assertEqual((target / 'addon-builds' / m['terrain_addon']['sha256'] / dest.name).read_bytes(), b'original')
        (target / 'process.json').write_text('{}')
        with self.assertRaisesRegex(RuntimeError, 'unrun'):
            cli.prepare(args)

    def test_renamed_live_request_can_match_only_identical_effective_files(self):
        current = deepcopy(self.manifest)
        del current['terrain_addon']
        current['source_files'] = {'mods/terrain.jar': current['files']['mods/terrain.jar']}
        self.assertEqual(reuse.identity(current), reuse.identity(self.manifest))
        current['files']['mods/terrain.jar']['sha256'] = '4' * 64
        self.assertNotEqual(reuse.identity(current), reuse.identity(self.manifest))

    def test_lane_replacement_official_compare_requires_real_source_and_candidate(self):
        c=reuse.saved
        left,right=self.root/'a',self.root/'b'
        base,lane='mods/rpg-terrain-0.1.0.jar','mods/'+c.LANE
        for trial in (left,right):
            synthetic.fixture(trial)
            if trial==right:
                shutil.copyfile(left/'mods/td.jar',right/'mods/td.jar')
            for file,mod in ((base,'rpgterrain'),(lane,'rpglane')):
                with ZipFile(trial/file,'w') as z:
                    z.writestr('META-INF/neoforge.mods.toml',f'[[mods]]\nmodId="{mod}"\n')
                    if file==lane and trial==right:
                        z.writestr('revision','new')
            if trial==right:
                shutil.copyfile(left/base,right/base)
            m=reuse.read(trial/'input-manifest.json')
            for file in (base,lane,'mods/td.jar'):
                m['files'][file]=synthetic.record(trial/file)
                m['source_files'][file]=synthetic.record(left/file)
            m['terrain_diffusion_artifact'].update(m['files']['mods/td.jar'])
            m['active_mod_jars']=m['expected_active_mod_jars']=4
            if trial==right:
                m['terrain_addon']=dict(filename=c.LANE,**m['files'][lane],
                                        replaces_installed=deepcopy(m['source_files'][lane]))
            synthetic.put(trial/'input-manifest.json',m)
        with patch.object(c,'STREAMS_SHA',synthetic.record(left/'mods'/c.STREAMS)['sha256']), \
             patch.object(c,'LANE_SOURCE',synthetic.record(left/lane)):
            report=c.compare(left,right)
            self.assertEqual(report['status'],'identical',report['errors'])
            self.assertEqual(set(report['allowed_changes']),{'inference_prep'})
            self.assertNotEqual(reuse.identity(reuse.read(left/'input-manifest.json')),reuse.identity(m))
            for key in (lane,base):
                bad=deepcopy(m)
                bad['source_files'][key]['sha256']='e'*64
                with self.assertRaises(ValueError):
                    reuse.identity(bad)
                synthetic.put(right/'input-manifest.json',bad)
                self.assertEqual(c.compare(left,right)['status'],'invalid')
            shutil.copyfile(right/base,right/lane)
            m['files'][lane]=synthetic.record(right/lane)
            m['terrain_addon'].update(m['files'][lane])
            synthetic.put(right/'input-manifest.json',m)
            self.assertEqual(c.compare(left,right)['status'],'invalid')

    def test_deferred_preparation_preserves_real_path_and_plan_does_not_write(self):
        self.args.name = 'newname'
        self.args.plan = False
        with patch.object(reuse, 'live_match', return_value=(self.old, self.manifest)), redirect_stdout(io.StringIO()):
            self.assertEqual(cli.prepare(self.args)['status'], 'deferred')
        self.assertFalse((self.work / self.args.name).exists())
        self.args.plan = True
        with patch.object(reuse, 'verify'):
            result = self.invoke()
            self.assertEqual(result['source']['path'], str(self.old))
            self.assertFalse(reuse.STORE.exists())
            self.args.plan = False
            self.assertEqual(self.invoke()['status'], 'reused')
        self.write('receipt', {'status': 'failed'})
        self.args.offline_only = True
        self.assertEqual(self.invoke()['status'], 'offline')

    def test_history_prefilter_looks_past_other_regions_and_older_copy_conditions(self):
        target = self.work / 'query'
        source, world = self.root / 'instance', self.root / 'saves/world'
        self.args.regions = '4,5;6,7'
        sizes = {name: item['bytes'] for name, item in self.manifest['files'].items()}
        manifest = dict(self.manifest, source=str(source), source_world=str(world))
        synthetic.put(self.old / 'input-manifest.json', manifest)
        self.write('launch-result', {'passed': True})
        other = self.work / 'correct-region'
        other.mkdir()
        synthetic.put(other / 'process.json', dict(self.process, regions=self.args.regions))
        synthetic.put(other / 'launch-result.json', {'passed': True})
        wrong = deepcopy(manifest)
        wrong['files']['mods/terrain.jar']['bytes'] += 1
        synthetic.put(other / 'input-manifest.json', wrong)
        self.assertFalse(reuse.possible_history(self.work, target, self.args, source, world, sizes))
        synthetic.put(other / 'input-manifest.json', manifest)
        synthetic.put(other / 'launch-result.json', {'passed': False})
        self.assertFalse(reuse.possible_history(self.work, target, self.args, source, world, sizes))
        synthetic.put(other / 'launch-result.json', {'passed': True})
        self.assertTrue(reuse.possible_history(self.work, target, self.args, source, world, sizes))

    def test_history_prefilter_is_opt_in_for_read_only_planner(self):
        self.args.plan = True
        with patch.object(reuse, 'live_match', return_value=None) as live, redirect_stdout(io.StringIO()):
            cli.prepare(self.args)
            self.assertEqual(live.call_args.kwargs, {})
            with patch.dict(os.environ, MC_TEST_CHUNK_HISTORY_ONLY='1'):
                cli.prepare(self.args)
                self.assertEqual(live.call_args.kwargs, {'history_only': True})

    def test_pinned_lane_update_plan_then_live_match_and_rebuild(self):
        c=reuse.saved
        target=self.work/'unrun'
        instance=self.root/'mock'
        mods=instance/'mods'
        world=instance/'saves/example'
        for folder in (mods,world,instance/'config',target/'mods'):
            folder.mkdir(parents=True)
        versions=self.manifest['versions']
        synthetic.put(self.root/'mmc-pack.json',dict(components=[dict(uid=k,version=v) for k,v in versions.items()]))
        for p in (self.root/'instance.cfg',instance/'config/iris.properties',instance/'options.txt',world/'level.dat',
                  mods/'rpg-terrain-0.1.0.jar',mods/c.STREAMS):
            p.write_bytes(b'base')
        def lane(p,revision):
            with ZipFile(p,'w') as z:
                z.writestr('META-INF/neoforge.mods.toml','[[mods]]\nmodId="rpglane"\n')
                z.writestr('revision',revision)
        lane(mods/c.LANE,'0')
        candidate=self.root/c.LANE
        lane(candidate,'1')
        args=argparse.Namespace(**vars(self.args))
        args.name,args.world,args.fresh_streams_3,args.terrain_addon=target.name,world.name,True,candidate
        args.update_addon=True
        inventory={'mods/'+p.name:synthetic.record(p) for p in mods.glob('*.jar')}
        stream=inventory['mods/'+c.STREAMS]
        pin=inventory['mods/'+c.LANE]
        dest=target/'mods'/c.LANE
        for jar in mods.glob('*.jar'):
            shutil.copyfile(jar,target/'mods'/jar.name)
        files={**inventory,**{name:synthetic.record(p) for src,rel in cli.source_payload(instance,world,args,[])
                              for name,p in reuse.flatten(src,rel)}}
        m=dict(self.manifest,source=str(instance),source_world=str(world),source_files=inventory,files=files,
               source_world_metadata_sha256={'level.dat':synthetic.record(world/'level.dat')['sha256']},
               streams_setup=dict(kind='new-world-pre218',artifact=stream),
               terrain_diffusion_artifact=dict(kind='installed'),decoder_precision=dict(selection='installed-fp32'),
               missing_selected_resourcepacks_in_source=[],
               active_mod_jars=3,expected_active_mod_jars=3,shaders_disabled_for_diagnostic=False,input_overrides={})
        del m['terrain_addon']
        file=target/'input-manifest.json'
        synthetic.put(file,m)
        with patch.object(cli.launch,'DEFAULT_INSTANCE',instance), patch.object(cli,'require_live_inputs'), \
                patch.object(c,'LANE_SOURCE',pin),patch.object(c,'STREAMS_SHA',stream['sha256']), \
                patch.object(cli,'STREAMS3_SHA',stream['sha256']),redirect_stdout(io.StringIO()):
            api=SimpleNamespace(**vars(cli))
            clone=self.root/'same'/c.LANE
            clone.parent.mkdir()
            shutil.copyfile(mods/c.LANE,clone)
            with patch.object(args,'terrain_addon',clone):
                self.assertEqual(reuse.live_match(api,args,target),(target,m))
                self.assertFalse(cli.prepare(args)['changed'])
                old=deepcopy(m)
                old['terrain_addon']=dict(filename=c.LANE,**old['source_files'].pop('mods/'+c.LANE))
                synthetic.put(file,old)
                self.assertEqual(reuse.live_match(api,args,target),(target,old))
                self.assertEqual(reuse.identity(old),reuse.identity(m))
                synthetic.put(file,m)
            for revision in ('1','2'):
                if revision=='2':
                    lane(candidate,revision)
                before=file.read_bytes(),dest.read_bytes()
                args.plan=True
                planned=cli.prepare(args)
                self.assertEqual((file.read_bytes(),dest.read_bytes()),before)
                args.plan=False
                result=cli.prepare(args)
                self.assertEqual((result['status'],result['key']),('updated',planned['key']))
                self.assertEqual(dest.read_bytes(),candidate.read_bytes())
                self.assertEqual(synthetic.record(mods/c.LANE),pin)
                match=reuse.live_match(api,args,target)
                self.assertEqual(match[0],target)
                self.assertEqual(match[1]['source_files'],inventory)
                self.assertEqual(reuse.identity(match[1]),planned['key'])
                with patch.object(args,'terrain_addon',None):
                    self.assertIsNone(reuse.live_match(api,args,target))
            moved=self.root/'moved'/c.LANE
            moved.parent.mkdir()
            candidate.rename(moved)
            fresh=deepcopy(args)
            fresh.name,fresh.terrain_addon,fresh.update_addon='fresh',moved,False
            with patch.object(reuse,'candidates',return_value=[target]):
                self.assertEqual(cli.prepare(fresh)['status'],'deferred')
            with patch.object(reuse,'profile') as profile:
                cli.run(fresh)
                profile.assert_called_once()
            self.assertEqual(fresh._lane_path,str(moved))
            with patch.object(api,'_prepare',return_value=target) as prepare:
                reuse.materialize(api,fresh,match[1])
                self.assertEqual(prepare.call_args.args[0].terrain_addon,moved)
                moved.write_bytes(b'tampered')
                with self.assertRaisesRegex(RuntimeError,'candidate changed'):
                    reuse.materialize(api,fresh,match[1])
            shutil.copyfile(dest,candidate)
            (instance/'options.txt').write_bytes(b'edit')
            self.assertIsNone(reuse.live_match(api,args,target))
            with self.assertRaisesRegex(RuntimeError,'changed'):
                cli.prepare(args)
            (instance/'options.txt').write_bytes(b'base')
            with patch.object(args,'terrain_addon',clone):
                self.assertEqual(cli.prepare(args)['key'],reuse.identity(m))
                self.assertEqual(reuse.read(file),m)
            (mods/c.LANE).write_bytes(b'changed')
            with self.assertRaises(RuntimeError):
                reuse.live_match(api,args,target)

    def test_different_process_options_do_not_reuse(self):
        for key, value in [('request_telemetry', True), ('regions', '0,0'), ('side', 4), ('settle_seconds', 20),
                           ('wetland_spatial_audit', True), ('instance_properties', [reuse.saved.VERIFY]),
                           ('streams_batch_sampling', 'false'), ('phase_timeout_seconds', 60),
                           ('diagnostic_sha256', '7'*64), ('timeout_seconds', 1800), ('heap_max_mib', 8192)]:
            with self.subTest(key=key), patch.object(reuse, 'verify') as verify:
                self.write('process', {**self.process, key: value})
                self.assertIsNone(self.invoke()['source'])
                verify.assert_not_called()

    def test_runtime_change_cannot_fall_back_to_weaker_legacy_record(self):
        old = dict(self.process)
        del old['runtime'], old['timeout_seconds']
        (self.old / 'resources.csv').write_text('epoch,elapsed\n7,2.0\n')
        with patch.object(reuse, 'LEGACY_RUNTIMES', {reuse.compatibility_key(self.runtime)}), patch.object(reuse, 'verify'):
            for record in [self.process, old]:
                self.write('process', record)
                self.assertIsNotNone(self.invoke()['source'])
                for field in ['java', 'libraries', 'environment', 'drivers', 'command', 'latest_ns']:
                    value = 10**11 if field == 'latest_ns' else 'changed'
                    with self.subTest(field=field, legacy=record is old), patch.dict(self.runtime, {field: value}):
                        self.assertEqual(bool(self.invoke()['source']), field == 'latest_ns' and record is self.process)
            self.write('process', {**old, 'timeout_seconds': 1500})
            self.assertIsNone(self.invoke()['source'])

    def test_cold_probe_renamed_reuse_and_failed_force_do_not_replay_previous_result(self):
        # Use actual synthetic NBT, region and river records. Only the compiler and game are stand-ins.
        source = self.root / 'synthetic'
        synthetic.fixture(source)
        m = reuse.read(source / 'input-manifest.json')
        m['files']['source-instance.cfg'] = synthetic.record(self.cfg)
        m['streams_ablation'] = self.manifest['streams_ablation']
        streams = m['streams_setup']['artifact']['sha256']
        self.args.plan, self.args.side, self.args.regions = False, 1, '-1,32'
        self.args.name = 'initial'
        attempts = []
        compiled = []

        def stage(name):
            target = self.work / name
            for relative in m['files']:
                file = target / relative
                file.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(self.cfg if relative == self.cfg.name else source / relative, file)
            synthetic.put(target / 'input-manifest.json', m)
            return target

        def compile_probe():
            compiled.append(self.jar)
            return self.jar

        def fake_launch(args, restart):
            self.assertFalse(restart)
            if not compiled:
                cli.build()
            target = self.work / args.name
            attempts.append(target)
            shutil.copytree(source, target, dirs_exist_ok=True)
            synthetic.put(target / 'input-manifest.json', m)
            synthetic.put(target / 'process.json', {**self.process, 'regions': args.regions, 'side': args.side,
                                                   'runtime': self.runtime.copy()})
            result = reuse.read(source / 'launch-result.json')
            result.update(thread_dump_requests=[], passed=not args.force)
            result['receipt']['phases'][0]['tdAfter']['snapshot'] = {}
            synthetic.put(target / 'launch-result.json', result)
            synthetic.put(target / 'receipt.json', result['receipt'])
            (target / 'logs/launcher.log').write_text('All dimensions are saved\n')

        initial = stage(self.args.name)
        with patch.object(cli, 'STREAMS3_SHA', streams), patch.object(reuse.saved, 'STREAMS_SHA', streams), \
                patch.object(cli, 'cached_probe', side_effect=lambda _: compiled[0] if compiled else None), \
                patch.object(cli, 'build', side_effect=compile_probe), patch.object(cli, '_launch', side_effect=fake_launch), \
                patch.object(cli, 'active_java_workload', return_value=False), \
                patch.object(reuse, 'materialize', side_effect=lambda api, args, manifest: stage(args.name)), \
                patch.object(cli.subprocess, 'Popen', side_effect=AssertionError('no game')):
            for plan, offline in ((True, False), (False, True)):
                self.args.plan, self.args.offline_only = plan, offline
                result = self.invoke()
                self.assertEqual(result['status'], 'planned' if plan else 'offline')
                self.assertIsNone(result['source'])
                self.assertEqual((compiled, attempts), ([], []))
            self.args.plan = self.args.offline_only = False
            with reuse.runner.batch():
                first = self.invoke()
                self.assertEqual(first['status'], 'ran')
                self.args.name = 'renamed'
                with patch.object(reuse, 'live_match', return_value=(initial, m)), redirect_stdout(io.StringIO()):
                    self.assertEqual(cli.prepare(self.args)['status'], 'deferred')
                self.runtime['latest_ns'] += 1
                again = self.invoke()
                self.assertEqual((again['status'], again['key'], again['source']),
                                 ('reused', first['key'], first['source']))
                self.assertEqual(attempts, [initial])
            stored = reuse.STORE / (first['key'] + '.json')
            original = stored.read_bytes()
            self.args.name, self.args.force = 'initial', True
            with self.assertRaisesRegex(RuntimeError, '새 측정 검증 실패'):
                self.invoke()
            self.assertEqual(len(attempts), 2)
            self.assertNotEqual(attempts[0], attempts[1])
            self.assertEqual(stored.read_bytes(), original)
            self.assertTrue(stored.with_suffix('.pending').is_file())
            self.args.name, self.args.force, self.args.plan = 'renamed', False, True
            self.runtime['latest_ns'] += 1
            retry = self.invoke()
            self.assertEqual(retry['key'], first['key'])
            self.assertIsNone(retry['source'])
            self.assertEqual(compiled, [self.jar])

    def test_runtime_hashes_contents_order_and_flags_without_exposing_environment(self):
        java = self.root / 'jdk/bin/javaw.exe'
        libs = [self.root / 'a.jar', self.root / 'b.jar']
        driver = self.root / 'driver.dll'
        fake = SimpleNamespace(DEFAULT_JAVA=java, DEFAULT_LIBRARIES=self.root, DEFAULT_ASSETS=self.root,
                               ASSET_INDEX='assets', production_libraries=lambda _: (libs, [], {}))
        for item in [*libs, driver, self.root / 'indexes/assets.json', java, java.parent / 'server/jvm.dll',
                     java.parent / 'java.dll', java.parent / 'jli.dll', self.root / 'jdk/lib/modules',
                     self.root / 'jdk/release']:
            item.parent.mkdir(parents=True, exist_ok=True)
            item.write_bytes(b'before')

        def snapshot():
            return runtime_evidence(fake, ['java', '-Xmx1G', str(self.old)], self.old)

        with patch.object(reuse, 'graphics', return_value=([], [driver])):
            before = snapshot()
            for item, field in [(java, 'java'), (java.parent / 'server/jvm.dll', 'java'),
                                (libs[0], 'libraries'), (driver, 'drivers')]:
                item.write_bytes(b'change')
                self.assertNotEqual(before[field], snapshot()[field])
                item.write_bytes(b'before')
            libs.reverse()
            self.assertNotEqual(before['libraries'], snapshot()['libraries'])
            with patch.dict(os.environ, {'JAVA_TOOL_OPTIONS': '-Dsecret=never-print'}):
                after = snapshot()
                self.assertNotEqual(before['environment'], after['environment'])
                self.assertNotIn('never-print', json.dumps(after))

    def test_block_invalid_same_name_and_force_preserves_original(self):
        self.args.plan = False
        with self.assertRaisesRegex(RuntimeError, 'Existing profile'):
            self.invoke()
        self.args.force = self.args.plan = True
        result = self.invoke()
        self.assertIsNone(result['source'])
        self.assertNotEqual(result['name'], self.old.name)
        self.assertEqual(reuse.read(self.old / 'process.json'), self.process)

    def test_failed_logs_and_verification_contamination(self):
        for message in ('', 'Failed to save chunk', 'columns verify=true', '[RpgTerrain] columns failed=2',
                        'AccessDeniedException', 'Mixin apply failed', 'OutOfMemoryError'):
            with self.subTest(message=message), self.assertRaises(ValueError):
                self.log.write_text('All dimensions are saved\n' + message if message else '')
                reuse.validate_log(self.old, self.process)

    def test_saved_chunks_must_be_full_and_at_requested_coordinate(self):
        self.write('launch-result', {'thread_dump_requests': [], 'receipt': {'phases': []}})
        chunk = {('Status',): [0, 0, 0, 'minecraft:full'],
                 ('xPos',): [0, 0, 0, 1], ('zPos',): [0, 0, 0, -5]}
        with patch.object(reuse, 'normal_chunks', return_value=([(1, -5)], lambda coord: b'x', 'world')), \
                patch.object(reuse.saved, 'nbt_fields', return_value=chunk):
            self.assertEqual(reuse.verify(self.old, self.manifest, self.process), 'world')
            for key, bad in [('xPos', 2), ('Status', 'minecraft:noise')]:
                with self.subTest(key=key), self.assertRaises(ValueError):
                    with patch.dict(chunk, {(key,): [0, 0, 0, bad]}):
                        reuse.verify(self.old, self.manifest, self.process)

    def test_checks_reuse_only_matching_dependencies_and_successful_logs(self):
        scripts = self.root / 'tools/terrain_sampling'
        scripts.mkdir(parents=True)
        script = 'tools/terrain_sampling/test_analyze_wetland_spatial.py'
        (self.root / script).write_text('# test')
        analyzer = scripts / 'analyze_wetland_spatial.py'
        analyzer.write_text('# source')
        self.args.plan = False
        self.args.offline_only = True

        def action(*args, **kwargs):
            kwargs['stdout'].write('OK\n')
            return SimpleNamespace(returncode=0)

        def check(i):
            directory = reuse.STORE / 'chunk-checks' / str(i)
            directory.mkdir(parents=True)
            return reuse.check(self.root, directory, script, self.args, lambda: False)

        with patch.object(reuse.subprocess, 'run', side_effect=action) as process:
            log, _, status = check(1)
            self.assertEqual(status, 'ran')
            self.assertEqual(check(2)[2], 'reused')
            log.write_text('changed')
            self.assertEqual(check(3)[2], 'ran')
            analyzer.write_text('# changed')
            self.assertEqual(check(4)[2], 'ran')
            self.assertEqual(process.call_count, 3)
            self.args.force = True
            process.side_effect = None
            process.return_value = SimpleNamespace(returncode=1)
            with self.assertRaisesRegex(RuntimeError, 'Audit preflight failed'):
                check(5)


if __name__ == '__main__':
    unittest.main()
