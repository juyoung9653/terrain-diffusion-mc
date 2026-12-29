import struct
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np

from tools.realism.evidence import habitat_water as water


def nbt(rows):
    name = b'terrain_diffusion_surface_currents'
    return (b'\x0a\x00\x00\x0c' + struct.pack('>H', len(name)) + name + struct.pack('>i', len(rows))
            + b''.join(struct.pack('>Hbbhh', *row) for row in rows) + b'\x00')


def flow_trace(revision):
    rows = []
    plan = water.PLANS['flow']
    for tick in ('initial', 'tick100'):
        for x, y, z in plan['watch']:
            expected = water.ICE if revision and [x, z] not in plan['sites'] else water.SOURCE
            cells = ', '.join([water.SOURCE, water.SOURCE, expected] + ['Block{minecraft:air}']*3)
            rows.append(dict(seq=len(rows)+1, x=x, y=y, z=z, stage='sample.' + tick,
                             detail=f'y-2..y+3=[{cells}] topY=62 top={expected}'))
    return dict(habitatTrace=rows, habitatWatch=plan['watch'], habitatDropped=0)


class HabitatWaterTest(unittest.TestCase):
    def test_new_cover_requires_same_mineral_writer_and_saved_cap(self):
        wet, dry = (166560, 60, 79376), (166568, 62, 79398)
        rows = [dict(stage='soil.compare', x=x, y=y, z=z,
                     detail=f'shelf depth={62-y} before=minecraft:gravel chosen={choice} after=minecraft:{choice.lower()}')
                for (x, y, z), choice in ((wet, 'ANDESITE'), (dry, 'SAND'))]
        saved = {wet[0]: ['andesite', 'water', 'water', 'air'], dry[0]: ['sand', 'air']}
        reader = SimpleNamespace(state=lambda x, y, z: ('minecraft:' + saved[x][y-(60 if x == wet[0] else 62)], False),
                                 fluid_level=lambda *_: '0')

        def check(events, revision=1):
            return water.shore_samples(dict(habitatTrace=events), reader, 'flow', revision)

        with patch.dict(water.SHORE, flow={p: water.SHORE['flow'][p] for p in (wet, dry)}):
            before = check(rows, 0)
            saved[wet[0]][2], saved[dry[0]][1] = 'ice', 'snow'
            self.assertEqual(before, check(rows))
            for events in (rows[:1], rows[1:], rows*2,
                           [rows[0], dict(rows[1], detail=rows[1]['detail'].replace('SAND', 'KEEP'))]):
                with self.assertRaisesRegex(ValueError, '연안 재료'):
                    check(events)
            for x, index, bad in ((wet[0], 0, 'gravel'), (wet[0], 1, 'ice'),
                                  (dry[0], 0, 'gravel'), (dry[0], 1, 'air')):
                saved[x][index], original = bad, saved[x][index]
                with self.assertRaisesRegex(ValueError, '저장한 연안'):
                    check(rows)
                saved[x][index] = original

    def test_reject_mismatched_pair_before_opening_any_region(self):
        def run(digest):
            info = dict(seed='0', scale=1, mods=[], minY=-64, height=464,
                        fresh=dict(diagnosticInputsSha256='probe'))
            return SimpleNamespace(info=info, inputs=(digest,), row=dict(independentPalette=[], biomeSource='td'))

        with patch.object(water, 'source_fingerprint', return_value='same'), \
                patch.object(water, 'read_run', side_effect=[run('a'), run('b')]), \
                patch.object(water, 'SavedWorld') as opened:
            with self.assertRaisesRegex(ValueError, '실제 조사 청크 순서'):
                water.analyze([Path('a'), Path('b')])
            opened.assert_not_called()

    def test_signed_axes_and_invalid_markers(self):
        one = 254, -2, 1, 62, 60
        self.assertEqual(water.markers(nbt([one])), {254: (60, 62, 1, -2)})
        for bad in ([], [one, one], [(256, -1, 0, 62, 61)], [(7, 0, 0, 62, 61)], [(7, 1, 0, 62, 62)]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                water.markers(nbt(bad))

    def test_live_ids_not_only_totals(self):
        known = {(8, -1): {3: (), 6: ()}}
        first = dict(phase='initial', cx=8, cz=-1, moving=[3, 6], water=[3, 6], ice=[])
        last = dict(first, phase='tick100')
        self.assertEqual(water.current_samples([first, last], known), {'initial': 2, 'tick100': 2})
        for bad in ([], [first], [last, last], [dict(last, ice=[3])], [dict(last, water=[3])],
                    [dict(last, moving=[3, 5], water=[3, 5])]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                water.current_samples([first, *bad], known)

    def test_both_control_sources_must_freeze_and_all_samples_are_required(self):
        for revision in range(2):
            row = flow_trace(revision)
            water.samples(row, 'flow', revision)
            with self.assertRaises(ValueError):
                water.samples(row, 'flow', 1-revision)
            row['habitatTrace'].pop()
            with self.assertRaises(ValueError):
                water.samples(row, 'flow', revision)

    def test_check_every_saved_source_including_second_layer(self):
        plan = water.PLANS['flow']
        chunks = {}
        for n, (x, z) in enumerate(plan['sites']):
            skip = {a%16 + b%16*16 for a, y, b in plan['watch'] if [a, b] not in plan['sites']}
            local = x%16 + z%16*16
            ids = [local] + [i for i in range(256) if i != local and i not in skip]
            packed = nbt([(i, -1, 1, 62, 60 if j < 24 else 61) for j, i in enumerate(ids[:108+(n < 2)])])
            chunks[x>>4, z>>4] = SimpleNamespace(sections={0: SimpleNamespace(raw=packed)},
                                                block=lambda *_: 'minecraft:water')
        reader = SimpleNamespace(fluid_level=lambda *_: '0', state=lambda *_: ('minecraft:ice', False))
        with patch.object(water, 'read_chunk', side_effect=lambda _, x, z: chunks[x, z]):
            columns, depths, still = water.saved_flow(reader, chunks, 1)
            self.assertEqual(sum(map(len, columns.values())), 434)
            self.assertEqual((depths, still), ({1: 338, 2: 96}, {'minecraft:ice': 2}))
            with self.assertRaisesRegex(ValueError, '옆 수원'):
                water.saved_flow(reader, chunks, 0)
            reader.fluid_level = lambda x, y, z: '1' if y == 61 else '0'
            with self.assertRaisesRegex(ValueError, '물살 구간'):
                water.saved_flow(reader, chunks, 1)

    def test_exit_requires_a_face_path_and_does_not_wrap(self):
        blocks = np.zeros((64, 3, 4), dtype=np.uint8)
        blocks[62, 0, 0] = 2
        blocks[61, 0, 0] = blocks[61, 0, -1] = blocks[61, 1, 1] = 1
        self.assertEqual(water.paths(blocks), dict(under=1, exits=0, lateral=0))
        blocks[60, 0, :] = 1
        self.assertEqual(water.paths(blocks), dict(under=1, exits=1, lateral=0))
        blocks[61, 0, 1] = 1
        self.assertEqual(water.paths(blocks), dict(under=1, exits=1, lateral=1))


if __name__ == '__main__':
    unittest.main()
