"""Small offline checks for the saved-profile extractor. No game files required."""
from pathlib import Path
import json
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from tools.ecology.compare_saved_vegetation import Chunk
from tools.realism.preview import profile_blocks as blocks


class ProfileBlocksTest(unittest.TestCase):
    def test_archived_mods_require_matching_fixture_and_intact_objects(self):
        from tools.probe_storage import GUARD, RUNTIME_ARCHIVE_SCHEMA
        from tools.runtime_inputs import object_path
        with tempfile.TemporaryDirectory() as tmp, patch.object(blocks, 'ROOT', Path(tmp)):
            run = blocks.ROOT / 'build/structure-density/closed'
            (run / 'mods').mkdir(parents=True)
            source = run / 'original'
            source.write_bytes(b'mod')
            digest = blocks.sha256(source)
            row = dict(path='mods/sample.jar', bytes=3, sha256=digest, mtime_ns=10, pool='runtime-objects')
            manifest = dict(mods=['sample.jar'], sha256={row['path']:digest})
            marker = dict(schema=RUNTIME_ARCHIVE_SCHEMA, kind='probe-input-archive',
                          fixture=run.relative_to(blocks.ROOT).as_posix(), runtime_inputs=[row])
            (run / GUARD).write_text(json.dumps(marker))
            backup = object_path(blocks.ROOT, row, write=True)
            backup.parent.mkdir(parents=True)
            backup.write_bytes(source.read_bytes())
            blocks._check_mods(run, manifest)
            backup.write_bytes(b'bad')
            with self.assertRaises(ValueError):
                blocks._check_mods(run, manifest)
            backup.write_bytes(source.read_bytes())
            (run / GUARD).write_text(json.dumps(dict(marker, fixture='elsewhere')))
            with self.assertRaises(ValueError):
                blocks._check_mods(run, manifest)

    def test_optional_mods_must_match_the_recorded_list_and_hashes(self):
        with tempfile.TemporaryDirectory() as tmp:
            run = Path(tmp)
            empty = dict(mods=[], sha256={})
            with self.assertRaises(ValueError):
                blocks._check_mods(run, empty)
            (run / 'mods').mkdir()
            blocks._check_mods(run, empty)
            first = run / 'mods/a.jar'
            first.write_bytes(b'a')
            with self.assertRaises(ValueError):
                blocks._check_mods(run, empty)
            jars = dict(mods=['a.jar', 'b.jar'], sha256={'mods/a.jar': blocks.sha256(first),
                                                        'mods/b.jar': blocks.sha256(first)})
            with self.assertRaises(ValueError):
                blocks._check_mods(run, jars)
            second = run / 'mods/b.jar'
            second.write_bytes(b'a')
            blocks._check_mods(run, jars)
            second.write_bytes(b'b')
            with self.assertRaises(ValueError):
                blocks._check_mods(run, jars)

    def test_explicit_samples_need_the_entire_neighbourhood(self):
        points = list(blocks.SITES.values())
        sites = [[x // 16 + dx, z // 16 + dz] for x, z in points
                 for dz in range(-1, 2) for dx in range(-1, 2)]
        blocks._check_sites(dict(geologyPoints=points, geologySites=sites))
        with self.assertRaises(ValueError):
            blocks._check_sites(dict(geologyPoints=points, geologySites=sites[1:]))

    def test_layers_above_ground_and_water_bed(self):
        names = ['air', 'stone', 'water', 'seagrass', 'ice', 'spruce_log', 'spruce_leaves',
                 'snow', 'fern', 'moss_carpet', 'packed_ice', 'mangrove_roots', 'mangrove_propagule', 'cocoa']
        section = SimpleNamespace(blocks=['minecraft:' + n for n in names],
                                  block_values=[1] * 256 + [0] * 3840,
                                  snow=[4 if n == 'snow' else 0 for n in names],
                                  half=[0] * len(names))
        for x, column in enumerate([[3, 2, 4], [5, 9], [5, 6, 7], [7], [8], [10], [2, 2], [11], [12], [13]]):
            for y, block in enumerate(column, start=1):
                section.block_values[y * 256 + x] = block
        palette = {}
        view = blocks._extract({(-2, 3): Chunk({4: section})}, -32, 48, 16, palette)
        self.assertEqual(view['ground'][:7], [64, 64, 64, 64, 64, 65, 64])
        self.assertEqual(view['water'], [0, 67, palette['minecraft:ice'], 6, 66, palette['minecraft:water']])
        self.assertEqual(view['logs'][::3], [1, 2, 7])
        self.assertEqual(view['leaves'][::3], [2])
        self.assertEqual(view['plants'][::3], [0, 1, 4, 8, 9])
        self.assertEqual(view['groundSnow'][:4], [0, 0, 0, 4])
        self.assertEqual(view['snowBlocks'][::4], [2, 3])
        self.assertEqual(view['top'][2], 67)

    def test_incomplete_ring_is_never_partially_included(self):
        readers = [SimpleNamespace(missing_chunks=set(), non_full_chunks={}, _chunk=lambda *_: None)
                   for _ in range(2)]

        def read(reader, x, z):
            if reader is readers[1] and (x, z) == (1, 1):
                reader.non_full_chunks[x, z] = 'minecraft:features'
                raise ValueError('not FULL')
            return x, z

        with patch.object(blocks, 'read_chunk', read):
            radius, groups = blocks._square(readers, -1, -1)
        self.assertEqual(radius, 1)
        self.assertEqual(len(groups[0]), 9)
        self.assertEqual(groups[0], groups[1])
        with patch.object(blocks, 'read_chunk', side_effect=ValueError('corrupt')):
            with self.assertRaisesRegex(ValueError, 'corrupt'):
                blocks._square(readers, -1, -1)

    def test_cliffs_use_saved_voxels_across_chunk_and_section_edges(self):
        names = ['air', 'stone', 'water', 'tuff', 'dirt', 'stone_slab']

        def section(fill):
            return SimpleNamespace(blocks=['minecraft:' + n for n in names],
                                   block_values=[fill] * 4096, snow=[0] * len(names),
                                   half=[int(n == 'stone_slab') for n in names])

        # X=-1 stands next to X=0. Both other neighbours and all four
        # outer sample cuts must be ignored for this face.
        chunks = {(x, z): Chunk({-1: section(1), 0: section(0)})
                  for x in (-1, 0) for z in (0, 1)}
        for z in (0, 1):
            for col in range(256):
                upper = chunks[-1, z].sections[0].block_values
                for y, slot in enumerate([2, 0, 3, 4]):
                    upper[256*y + col] = slot
                chunks[0, z].sections[-1].block_values[15*256+col] = 5
        palette = {}
        view = blocks._extract(chunks, -16, 0, 32, palette)
        values = view['cliffBlocks']
        self.assertEqual(len(values), 32 * 4 * 4)
        self.assertEqual(values[::4], [32*z+15 for z in range(32) for _ in range(4)])
        self.assertEqual(values[1:16:4], [2, 1, 0, -1])
        self.assertEqual(values[2:16:4], [palette['minecraft:' + n] for n in ('tuff', 'air', 'water', 'stone')])

    def test_detached_water_preserves_air_plants_and_lower_pool(self):
        names = ['air', 'stone', 'water', 'azalea', 'ice', 'moss_carpet', 'spruce_leaves']
        section = SimpleNamespace(blocks=['minecraft:' + n for n in names],
                                  block_values=[1] * 256 + [0] * 3840,
                                  snow=[0] * len(names), half=[0] * len(names))
        for x, column in enumerate([[0, 2], [3, 2], [5, 2], [0, 6, 2], [2, 0, 2, 4]]):
            for y, block in enumerate(column, start=1):
                section.block_values[y * 256 + x] = block
        palette = {}
        view = blocks._extract({(0, 0): Chunk({4: section})}, 0, 0, 16, palette)
        self.assertEqual(view['ground'][:5], [64] * 5)
        self.assertEqual(view['material'][:5], [palette['minecraft:stone']] * 5)
        self.assertEqual(view['plants'][::3], [1, 2])
        self.assertEqual(view['leaves'][:2], [3, 66])
        water, ice = palette['minecraft:water'], palette['minecraft:ice']
        self.assertEqual(view['water'], [4, 65, water])
        self.assertEqual(view['waterBlocks'], [0, 66, water, 1, 66, water, 2, 66, water, 3, 67, water,
                                               4, 68, ice, 4, 67, water])
