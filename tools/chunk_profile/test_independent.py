"""Fresh-only Terralith exclusion and the separate 3-D biome coverage contract."""
from __future__ import annotations

from copy import deepcopy
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools'))
from chunk_profile import independent as variant, run
from biome_review import presets


def name(value):
    return struct.pack('>H', len(value)) + value


def pack_list(items):
    return struct.pack('>BI', 8, len(items)) + b''.join(name(i) for i in items)


def example():
    # Keep unknown and non-ASCII identifiers in their original order.
    values = [b'mod/other', variant.OLD_ZIP.encode(), variant.OLD_PACK.encode(), 'file/기존.zip'.encode()]
    on, off = pack_list(values), pack_list([variant.PACK.encode(), b'file/other.zip'])
    return (b'\x01' + on + off, {
        variant.SOURCE + ('terralith',): (1, 0, 1, 1),
        variant.PACKS + ('Enabled',): (9, 1, 1 + len(on), None),
        variant.PACKS + ('Disabled',): (9, 1 + len(on), 1 + len(on) + len(off), None),
    })


class IndependentTest(unittest.TestCase):
    def test_habitat_tag_has_the_saved_type_and_profile(self):
        tag = variant.SOURCE + ('habitat_revision',)
        showcase = variant.SOURCE + ('ecology_showcase',)
        for profile in range(1, 7):
            variant.verify_habitat({}, profile, 0)
            variant.verify_habitat({tag: (3, 0, 4, 0)}, profile, 0)
        trial = {tag: (3, 0, 4, 1)}
        variant.verify_habitat(trial, 6, 1)
        variant.verify_habitat({tag: (3, 0, 4, 2)}, 6, 2)
        variant.verify_habitat({**trial, showcase: (8, 4, 6, '')}, 6, 1)
        for args in [({}, 6, 1), (trial, 6, 0), (trial, 5, 1), (trial, 6, True),
                     ({tag: (1, 0, 1, 1)}, 6, 1), ({tag: (3, 0, 4, 3)}, 6, 3),
                     ({tag: (3, 0, 4, 2)}, 5, 2), ({tag: (3, 0, 4, 1)}, 6, 2),
                     ({**trial, showcase: (8, 4, 12, 'desert')}, 6, 1)]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                variant.verify_habitat(*args)

    def test_startup_monitor_only_stops_after_confirmed_world_open_failure(self):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp) / 'launcher.log'
            log.write_bytes(b'Asset error\nUnbound values in registry structure: [terralith:igloo]\n')
            offset, tail, error = run._registry_stop(log, 0, b'')
            self.assertIsNone(error)
            with log.open('ab') as stream:
                stream.write(b"Failed to load level data or datapacks, can't proceed with server load\n"
                             b"Caused by: Failed to load registries due to above errors\n")
            _, _, error = run._registry_stop(log, offset, tail)
            self.assertIn('terralith:igloo', error)

    def test_pack_list_is_surgical(self):
        raw, fields = example()
        edited = raw
        for start, end, value in sorted(variant.level_edits(raw, fields), reverse=True):
            edited = edited[:start] + value + edited[end:]
        self.assertEqual(edited, bytes([0]) + pack_list([b'mod/other', 'file/기존.zip'.encode(),
                                                        variant.PACK.encode()]) + pack_list([b'file/other.zip']))
        self.assertEqual(raw, example()[0])
        with self.assertRaises(ValueError):
            variant.level_edits(raw.replace(variant.OLD_ZIP.encode(), b'X' * len(variant.OLD_ZIP)), fields)
        with self.assertRaises(ValueError):
            variant.read_packs(b'\x01\x07' + raw[2:], fields, 'Enabled')

    def test_registered_data(self):
        path = ROOT / 'neoforge/src/main/resources/compat'
        preset = json.loads((path / 'td_independent' / variant.PRESET).read_bytes())
        legacy = json.loads((path / 'td_realism' / variant.PRESET).read_bytes())
        default = json.loads((ROOT / 'common/src/main/resources' / variant.PRESET).read_bytes())
        variant.validate_preset(default, 6, 2)
        self.assertEqual(preset, default)
        with self.assertRaises(ValueError):
            variant.validate_preset(legacy, 6, 2)
        preset['dimensions']['minecraft:overworld']['generator']['biome_source']['terralith'] = True
        source = preset['dimensions']['minecraft:overworld']['generator']['biome_source']
        self.assertEqual(source.pop('habitat_revision'), 2)
        source['biome_profile'] = 3
        self.assertEqual(preset, legacy)
        for lang in ('en_us', 'ko_kr'):
            data = json.loads((ROOT / 'common/src/main/resources/assets/terrain-diffusion-mc/lang'
                               / f'{lang}.json').read_bytes())
            for key in presets.CAVE_IDS:
                self.assertTrue(data['biome.' + key.replace(':', '.').replace('/', '.')])
            self.assertIn('pack.terrain-diffusion-mc.independent', data)

    def test_exclusions_require_declared_identity_and_no_staged_artifact(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source, target = root / 'source', root / 'target'
            jar = source / 'mods/Terralith_test.jar'
            jar.parent.mkdir(parents=True)
            (target / 'mods').mkdir(parents=True)
            source_pack = source / variant.ZIP
            source_pack.parent.mkdir(parents=True)
            packs = ROOT / 'neoforge/src/main/resources/compat'
            with zipfile.ZipFile(source_pack, 'w') as z:
                z.write(packs / 'td_realism' / variant.PRESET, variant.PRESET)
            with zipfile.ZipFile(root / 'build.jar', 'w') as z:
                z.write(packs / 'td_independent' / variant.PRESET, 'compat/td_independent/' + variant.PRESET)
            for mod in ('other', 'terralith'):
                with zipfile.ZipFile(jar, 'w') as z:
                    z.writestr('META-INF/neoforge.mods.toml', '[[mods]]\nmodId="' + mod + '"')
                if mod == 'other':
                    with self.assertRaises(ValueError):
                        variant.exclusions(source, root / 'build.jar')
            info = variant.exclusions(source, root / 'build.jar')
            manifest = dict(td_surface_rivers=dict(biome_profile=3, independent_biomes=info),
                            files={}, source_files={info['jar']: info['removed'][info['jar']]})
            self.assertEqual(variant.verify_exclusions(target, manifest), info['jar'])
            (target / info['jar']).touch()
            with self.assertRaises(ValueError):
                variant.verify_exclusions(target, manifest)

    def test_cave_evidence_cannot_substitute_for_changed_surface_biomes(self):
        sites = json.loads((ROOT / 'tools/realism/fixtures/independent/caves.json').read_bytes())
        plan = dict(playerPhotos=True, previewProfile=3, undergroundSites=sites, requiredBiomes=['td:land'])
        data = dict(td_surface_rivers=dict(independent_biomes={'jar': 'mods/Terralith_x.jar'}))
        presets.verify_plan(plan, data, ROOT, ROOT, presets.CAVE_IDS | {'td:land'})
        for profile in (4, 5, 6):
            presets.verify_plan(plan | {'previewProfile': profile}, data, ROOT, ROOT, presets.CAVE_IDS | {'td:land'})
        with self.assertRaises(ValueError):
            presets.verify_plan(plan, data, ROOT, ROOT, presets.CAVE_IDS | {'td:changed_surface'})
        with self.assertRaises(ValueError):
            presets.verify_plan(plan | {'undergroundSites': sites[:-1]}, data, ROOT, ROOT, presets.CAVE_IDS)
        palette = sorted(presets.CAVE_IDS | {'minecraft:' + str(i) for i in range(15)}
                         | {'terrain-diffusion-mc:ecology/' + str(i) for i in range(23)})
        capture = dict(independentBiomes=dict(source='test', declared=palette, palette=palette,
                       undergroundSites=[r | {'block': 'minecraft:cave_air', 'surfaceY': r['y'] + 25} for r in sites]))
        presets.verify_underground(plan, capture)
        for changes in ({'x': 123456}, {'block': 'minecraft:stone'}, {'biome': 'terralith:cave'},
                        {'surfaceY': sites[0]['y'] + 3}):
            changed = deepcopy(capture)
            changed['independentBiomes']['undergroundSites'][0].update(changes)
            with self.assertRaises(ValueError):
                presets.verify_underground(plan, changed)
        with self.assertRaises(ValueError):
            presets.verify_underground(plan, {})


if __name__ == '__main__':
    unittest.main()
