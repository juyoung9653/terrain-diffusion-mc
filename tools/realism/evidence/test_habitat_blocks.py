import unittest
from pathlib import Path
from unittest.mock import patch

import numpy as np

from tools.realism.atlas.voxels import Palette
from tools.realism.atlas.evidence import Run, scope
from tools.realism.evidence import habitat_blocks
from tools.realism.evidence.habitat_blocks import Cell, Volume, surface, passages, contact_span, longest


class HabitatBlocksTest(unittest.TestCase):
    def test_reject_nonmatching_order_or_inputs_before_loading_blocks(self):
        def run(fresh, restart, digest):
            row = dict(surveySites=[[0, 0]], independentPalette=['desert'], biomeSource='td')
            info = dict(seed=1, scale=1, mods=[], minY=-64, height=464)
            inputs = ({'model': digest}, {}, {}, scope(dict(row, surveyChunks=fresh)),
                      scope(dict(row, surveyChunks=restart)), None, None)
            return Run(Path('world'), row, set(map(tuple, fresh)), info, inputs)

        order = [[0, 0], [2, 1]]
        base = run(order, order, 'a')
        for trial in (run(order[::-1], order, 'a'), run(order, order[::-1], 'a'), run(order, order, 'b')):
            with self.subTest(inputs=trial.inputs), patch.object(habitat_blocks, 'source_fingerprint', return_value='s'), \
                    patch.object(habitat_blocks, 'read_run', side_effect=[base, trial]), \
                    patch.object(habitat_blocks, 'SavedWorld') as reader:
                with self.assertRaisesRegex(ValueError, '실제 조사 청크 순서'):
                    habitat_blocks.analyze([Path('base'), Path('trial')])
                reader.assert_not_called()

    def test_four_dry_columns_and_parallel_contacts(self):
        sand = Cell('beach', 62, 'sand', 62, 'sand')
        grass = Cell('desert', 62, 'grass_block', 62, 'grass_block')
        cells = {(x, z): sand if x < 0 else grass for z in range(5) for x in range(-2, 2)}
        cells[1, 2] = Cell('desert', 63, 'sand', 63, 'sand')
        row = surface(cells)['dryEdges']['beach|desert']
        self.assertEqual(row, dict(pairs=4, changes=4, insidePairs=8, insideChanges=0,
                                   longestStraight=2, maxContactSpan=2))

    def test_turning_edge_stays_connected_but_checkerboard_splits(self):
        edges = {(0, 0, 1, 0), (1, 0, 0, 1), (1, 1, 1, 0), (2, 1, 0, 1), (2, 2, 1, 0)}
        self.assertEqual(longest(edges), 1)
        self.assertEqual(contact_span(edges), 3)
        self.assertEqual(contact_span({(0, 0, 1, 0), (0, 1, 1, 0), (0, 0, 0, 1), (1, 0, 0, 1)}), 1)

    def test_depth_denominators_are_independent(self):
        cells = {(x, 0): Cell('ocean', 62, 'minecraft:water', h, bed)
                 for x, (h, bed) in enumerate(((55, 'sand'), (56, 'sand'), (57, 'stone'), (59, 'gravel')))}
        shelf = surface(cells)['shelf']
        self.assertEqual(set(shelf), {'ocean/6-7', 'ocean/5-6'})
        self.assertEqual(shelf['ocean/6-7']['changes'], 0)
        self.assertEqual(shelf['ocean/5-6']['changes'], 1)

    def test_steps_require_low_side_clearance(self):
        points = {(-1, -1, 0): 'ice', (0, 0, 0): 'stone', (1, 0, 0): 'stone'}
        open_route = passages(points, lambda *_: 'minecraft:air')
        self.assertEqual(open_route['witnessed']['steps'], 2)
        self.assertEqual(open_route['links']['ice|stone'], 1)
        blocked = passages(points, lambda *_: 'minecraft:stone')
        self.assertEqual(blocked['components'], 2)
        self.assertEqual(blocked['witnessed']['steps'], 1)

    def test_geode_chamber_stops_at_wall_and_unknown_chunk(self):
        volume = Volume.__new__(Volume)
        volume.palette = Palette()
        stone = volume.palette.code('minecraft:stone')
        shell = volume.palette.code('minecraft:amethyst_block')
        volume.low, volume.height = -16, 16
        blocks = np.full((16, 16, 16), stone, dtype=np.uint16)
        blocks[3, 5, 0] = shell
        blocks[3, 5, 1:12] = 0
        blocks[3, 5, 15] = 0
        volume.volumes = {(-1, 0): blocks}
        points = {(-5, -13, 5), (-1, -13, 5)}
        self.assertEqual(volume.linked_to_geode({(-1, 0)}, points), {(-5, -13, 5)})


if __name__ == '__main__':
    unittest.main()
