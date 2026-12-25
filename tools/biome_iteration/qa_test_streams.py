"""Regression checks for the independent survey. Execute with python -B."""
import unittest

if __package__:
    from .qa_streams_network import along, branches, growth, transect
    from .qa_streams_world import State, STREAM, WATER, World, bank_spill, at_seam, fixed_controls
else:
    from qa_streams_network import along, branches, growth, transect
    from qa_streams_world import State, STREAM, WATER, World, bank_spill, at_seam, fixed_controls


class Scene:
    def __init__(self):
        self.blocks = {}
        self.water = {}
        self.full = {(x, z) for x in (-1, 0) for z in (-1, 0)}
        self.surface = {(x, z): 65 for x in range(-3, 3) for z in range(-10, 10)}

    def get(self, x, y, z):
        if (x, y, z) in self.water:
            return State(WATER, True, self.water[x, y, z])
        return self.blocks.get((x, y, z), State("minecraft:air"))


class SurveyTests(unittest.TestCase):
    def test_source_requires_flow_and_distinguishes_neighbors(self):
        scene = Scene()
        p = (-16, 67, -1)
        self.assertTrue(at_seam(*p))
        scene.water[p] = 0
        scene.blocks[-16, 66, -1] = State("minecraft:mud")
        self.assertFalse(World.source_types(scene))
        scene.water[-15, 67, -1] = 1
        self.assertIn(p, World.source_types(scene)["isolated"])
        scene.blocks[-17, 67, -1] = State("terrain_slabs:mud_slab", True)
        self.assertIn(p, World.source_types(scene)["touchesPool"])
        scene.blocks[-16, 66, -1] = State(STREAM, True)
        self.assertIn(p, World.source_types(scene)["touchesStream"])

    def test_fan_stops_at_main_river(self):
        scene = Scene()
        scene.water = {(-605, y, -650): 0 if y == 67 else 8 for y in range(64, 68)}
        scene.water[-604, 66, -650] = 1
        scene.water[-602, 67, -650] = 1
        self.assertEqual(bank_spill(scene), {(-605, 67, -650), (-605, 66, -650),
                                            (-605, 65, -650), (-604, 66, -650)})

    def test_missing_full_chunk_does_not_end_width(self):
        scene = Scene()
        _, point = along([(0., -10., 65., 3.), (0., 10., 65., 3.)])
        self.assertAlmostEqual(transect(scene, point, 10), 6.)
        scene.full.remove((-1, 0))
        self.assertIsNone(transect(scene, point, 10))

    def test_annotating_empty_ticks_and_buried_rock_keeps_strict_findings(self):
        old, new = Scene(), Scene()
        dry, wet = (-605, 67, -650), (-600, 67, -650)
        deep, bed = (-615, 62, -535), (-615, 63, -535)
        new.pending_water = {dry, wet}
        new.water[wet] = 0
        for p in (deep, bed):
            old.blocks[p], new.blocks[p] = State("minecraft:stone"), State("minecraft:mud")
        strict, notes = fixed_controls(old, new, {dry, wet})
        self.assertEqual(strict, {"pendingInSpill": {dry, wet}, "centers": {deep, bed}})
        self.assertEqual(notes["waterTickAtAir"], {dry})
        self.assertEqual(notes["waterTickAtNonAir"], {wet})
        self.assertEqual(notes["buriedSolidDifferences"], {deep})
        self.assertEqual(notes["otherCenterDifferences"], {bed})

    def test_do_not_bridge_a_gap_or_junction(self):
        a, b, c, d = [(x, z, 64., 4.) for x, z in ((0, 0), (1, 0), (1, 1), (2, 0))]
        paths, degree = branches([(a, b), (c, b), (b, d)])
        self.assertEqual(degree[b[:2]], (2, 1))
        self.assertEqual(len(paths), 3)
        _, point = along([a, d])
        widths = {i: 10 + .25 * i for i in range(21)}
        self.assertEqual(growth(widths, point)["max"], 5.)
        del widths[10]
        self.assertEqual(growth(widths, point)["n"], 0)


if __name__ == "__main__":
    unittest.main()
