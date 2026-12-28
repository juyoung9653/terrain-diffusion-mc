"""Small checks for the offline comparison contract. No world or model access."""
import copy
import json
from pathlib import Path
import tempfile
import unittest

import numpy as np

from tools.realism.atlas.voxels import Palette
from tools.realism.sim.run import options
from tools.realism.sim.scenes import heights, pack, sparse
from tools.realism.sim.viewer import add_previous, decode, export


class SimulatorTest(unittest.TestCase):
    def test_dry_ground_and_submerged_cells(self):
        p = Palette()
        grid = heights([4, 3, 3, 3], [5, None, 4, None], 2, 5, p)
        self.assertEqual(grid[:, 0].tolist(), [p.code('sim:ground')]*2 +
                         [p.code('sim:surface'), p.code('sim:water')])
        self.assertEqual(grid[2, 1], 0)
        self.assertEqual(grid[2, 2], p.code('sim:water'))

    def test_sparse_negative_y_and_air(self):
        p = Palette()
        grid = sparse([[1, -2, 'minecraft:stone'], [2, -1, 'minecraft:cave_air']], 2, -2, 0, p)
        self.assertEqual(np.count_nonzero(grid), 1)
        self.assertEqual(grid[0, 1], p.code('minecraft:stone'))
        with self.assertRaises(ValueError):
            sparse([[-1, 0, 'minecraft:water']], 2, -2, 0, p)

    def fixture(self, p, low=1, y=3):
        grid = heights([y, 4, 4, 4], None, low, 5, p)
        scene = pack('설산', -7, 0, 2, low, [grid, grid], ['전', '후'], '비교')
        scene['group'] = 'terrain'
        return dict(scenes={'hill': scene}, blocks=p.blocks, schema=1, seed='123', profile=6,
                    scale=1, manifest='test', reference='test', settings={}, source='test')

    def test_compare_reindexes_palette_and_aligns_voxels(self):
        a, b = Palette(), Palette()
        b.code('minecraft:stone')
        current, old = self.fixture(a), self.fixture(b, 0, 4)
        add_previous(current, old, a)
        scene = current['scenes']['hill']
        self.assertEqual(scene['changed'], 2)  # original surface became fill, new surface above it
        self.assertEqual(len(scene['labels']), 3)
        self.assertEqual(decode(scene, 2, np.arange(len(a.blocks)))[4, 0], a.code('sim:surface'))

    def test_reject_wrong_seed_position_and_truncated_volume(self):
        p = Palette()
        data = self.fixture(p)
        for field in ['seed', 'x0', 'data']:
            old = copy.deepcopy(data)
            if field == 'seed':
                old['seed'] = '124'
            else:
                old['scenes']['hill'][field] = -1 if field == 'x0' else ['', '']
            with self.assertRaises(ValueError):
                add_previous(data, old, p)

    def test_standalone_template_escapes_data(self):
        data = self.fixture(Palette())
        data['notes'] = ['</script>']
        with tempfile.TemporaryDirectory() as tmp:
            export(data, Path(tmp))
            page = (Path(tmp)/'index.html').read_text(encoding='utf-8')
            self.assertEqual(page.count('</script>'), 2)
            self.assertNotIn('/*DATA*/', page)
            self.assertIn('function draw()', page)
            self.assertEqual(json.loads((Path(tmp)/'result.json').read_bytes())['notes'], data['notes'])

    def test_only_selected_rules_and_sizes(self):
        args = options(['--only', 'water', '--at', '-64', '120', '--size', '32'])
        self.assertEqual((args.only, args.at, args.size), (['water'], [-64, 120], 32))


if __name__ == '__main__':
    unittest.main()
