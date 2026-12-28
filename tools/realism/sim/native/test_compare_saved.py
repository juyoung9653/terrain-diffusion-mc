"""Use a tiny recorded frame to exercise comparison semantics without a world or GPU."""
import hashlib
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np

from tools.realism.atlas.voxels import encode
from . import compare_saved as compare


def snapshot():
    n = 32
    blocks = [['minecraft:' + name, ''] for name in
              ('air', 'gravel', 'oak_leaves', 'oak_log', 'short_grass', 'stone', 'water')]
    frame = np.zeros((3, n*n), dtype='<u2')
    frame[0, :] = 1
    frame[0, 3] = 5
    frame[1, [0, 1, 2, 4, 5, 16]] = [6, 2, 3, 4, 2, 6]
    # The metadata expects two wet columns in the first chunk but frame 1 lacks the second.
    water = [None] * (n*n)
    for i in (0, 6, 16):
        water[i] = -63
    cols = dict(water=water, ground=[-64]*(n*n), riverGround=[-64]*(n*n),
                bed=[None]*(n*n), waterKind=['river' if w else 'dry' for w in water])
    scene = dict(x0=0, z0=0, y0=-64, y1=-62, size=n, biomeIds=[1]*(n*n),
                 data=[encode(np.zeros_like(frame)), encode(frame)])
    signature = hashlib.sha256(compare.digest(blocks[1:]).encode() + frame[:2].tobytes()).hexdigest()
    return dict(scenes={'seed': scene}, settings=dict(size=n, x=16, z=16, rivers=True), blocks=blocks,
                profile=6, scale=1, schema=1, columns=cols, blocksSha256=signature,
                terrainSha256=compare.digest([cols, scene['biomeIds']]))


class FinalSceneTest(unittest.TestCase):
    def setUp(self):
        self.data = snapshot()
        self.reader = SimpleNamespace(missing_chunks={(1, 0), (1, 1)}, non_full_chunks={(0, 1): 'minecraft:noise'},
                                      _chunk=lambda x, z: (x, z) == (0, 0), stable=lambda: True)
        self.enterContext(patch.object(compare, 'SavedWorld', return_value=self.reader))
        self.chunk = SimpleNamespace(sections={-4: True}, block=lambda x, y, z:
                                     'minecraft:water' if y == -63 else 'minecraft:air')
        self.enterContext(patch.object(compare, 'read_chunk', return_value=self.chunk))
        self.enterContext(patch.object(compare, '_extract', side_effect=self._extract))

    @staticmethod
    def _extract(chunks, x, z, size, palette):
        palette['minecraft:gravel'] = 0
        palette['minecraft:birch_leaves'] = 1
        palette['minecraft:oak_leaves'] = 2
        palette['minecraft:oak_log'] = 3
        palette['minecraft:short_grass'] = 4
        ground = [-64] * 256
        ground[7] = -63
        return dict(ground=ground, material=[0]*256, water=[0, -63, 0, 6, -63, 0, 10, -63, 0],
                    leaves=[1, -63, 1, 1, -62, 2], logs=[9, -63, 3], plants=[4, -63, 4])

    def test_default_frame_water_material_and_covered_positions(self):
        result = compare._final_scene(self.data, Path('.'))
        self.assertEqual(result['coverage'], 'partial')
        self.assertEqual(result['chunks']['checked'], 1)
        self.assertEqual(result['chunks']['unfinished'], [[0, 1, 'minecraft:noise']])
        self.assertEqual(result['surface'], dict(total=256, missing=768, heightDifferent=1,
                                                  materialDifferent=1, different=2))
        self.assertEqual(result['water'], dict(total=2, missing=1, different=1, savedOnly=1))
        self.assertEqual(result['vegetation']['leaves'], dict(saved=1, predicted=2, common=1))
        self.assertEqual(result['vegetation']['logs'], dict(saved=1, predicted=1, common=0))
        self.assertEqual(result['vegetation']['plants'], dict(saved=1, predicted=1, common=1))
        self.assertEqual(result['vegetationBlocks']['leaves'], dict(saved=2, predicted=2, samePosition=1, common=0))
        self.assertEqual(result['vegetationBlocks']['plants'], dict(saved=1, predicted=1, samePosition=1, common=1))

    def test_unavailable_is_not_a_pass(self):
        self.reader.missing_chunks.add((0, 0))
        self.reader._chunk = lambda x, z: False
        result = compare._final_scene(self.data, Path('.'))
        self.assertEqual(result['coverage'], 'unavailable')
        self.assertEqual(result['surface']['total'], 0)
        self.assertEqual(result['water']['missing'], 3)

    def test_reject_corrupt_frame_or_changes_during_read(self):
        self.data['blocks'][1][0] = 'minecraft:sand'
        with self.assertRaisesRegex(ValueError, '블록이 변경'):
            compare._final_scene(self.data, Path('.'))
        self.reader.stable = lambda: False
        with self.assertRaisesRegex(ValueError, '월드가 변경'):
            compare._final_scene(snapshot(), Path('.'))
