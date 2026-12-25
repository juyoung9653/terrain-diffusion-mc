"""Small block fixtures for the saved river photo diagnostics."""
import unittest

from river_artifacts import (SIDES, label, passable, projection, soil_component, stone_pillar,
                             unsupported_sources, water_peak, wet)


class Blocks:
    def __init__(self):
        self.values = {}
        self.levels = {}

    def state(self, x, y, z):
        return self.values.get((x, y, z), ("minecraft:air", False))

    def fluid_level(self, x, y, z):
        return self.levels.get((x, y, z), "8")

    def water(self, x, y, z, level):
        self.values[x, y, z] = ("minecraft:water", True)
        self.levels[x, y, z] = str(level)


class ArtifactTest(unittest.TestCase):
    def test_two_dirt_blocks_over_grass_and_flowing_water_are_floating(self):
        world = Blocks()
        world.values = {(0, 67, 0): ("minecraft:dirt", False), (1, 67, 0): ("minecraft:grass_block", False),
                        (0, 66, 0): ("minecraft:tall_grass", False), (1, 66, 0): ("minecraft:water", True)}
        self.assertEqual(soil_component(world, (0, 67, 0)), ("detached", {(0, 67, 0), (1, 67, 0)}))
        self.assertEqual(label(world, (1, 66, 0)), "minecraft:water[level=8]")
        world.values[2, 67, 0] = ("minecraft:mud", False)
        world.values[2, 66, 0] = ("minecraft:stone", False)
        self.assertEqual(soil_component(world, (0, 67, 0))[0], "attached")

    def test_unknown_chunk_is_not_air_and_diagonal_is_not_support(self):
        world = Blocks()
        world.values[0, 65, 0] = ("terrain_slabs:grass_slab", False)
        world.values[1, 64, 0] = ("minecraft:stone", False)
        self.assertEqual(soil_component(world, (0, 65, 0))[0], "detached")
        world.values[1, 65, 0] = None
        self.assertEqual(soil_component(world, (0, 65, 0))[0], "unknown")

    def test_waterlogged_solid_counts_as_water_and_support(self):
        world = Blocks()
        slab = ("terrain_slabs:mud_slab", True)
        self.assertTrue(wet(slab))
        self.assertFalse(passable(slab))
        self.assertTrue(wet(("streamsreflowing:stream", False)))
        world.values[0, 65, 0] = ("minecraft:dirt", False)
        world.values[0, 64, 0] = slab
        world.values[0, 63, 0] = ("minecraft:stone", False)
        self.assertEqual(soil_component(world, (0, 65, 0))[0], "attached")

    def test_isolated_wet_stack_and_ordinary_one_way_drop(self):
        surface = {(x, z): 62 for x in range(-5, 6) for z in range(-5, 6)}
        surface[0, 0] = 65
        for side in SIDES:
            surface[side] = 65
        self.assertEqual(water_peak(surface, 0, 0), [3, 3, 3, 3])
        self.assertIsNone(water_peak({p: 65 if p[0] <= 0 else 62 for p in surface}, 0, 0))
        self.assertIsNone(water_peak({p: min(v, 63) for p, v in surface.items()}, 0, 0))

    def test_marsh_sources_surrounded_by_floating_dirt_are_not_peaks(self):
        world = Blocks()
        pair = {(-604, 67, -651), (-603, 67, -651)}
        dirt = {(x + dx, y, z + dz) for x, y, z in pair for dx, dz in SIDES} - pair
        for x, y, z in dirt:
            world.values[x, y, z] = ("minecraft:dirt", False)
            world.water(x, y - 1, z, 1)
        for x, y, z in pair:
            world.water(x, y, z, 0)
            world.water(x, y - 1, z, 8)
        surface = {(x, z): y for x, y, z in pair}
        for x, support in ((-605, "dirt"), (-600, "stone")):
            world.water(x, 67, -650, 0)
            world.values[x, 66, -650] = ("minecraft:" + support, False)
            surface[x, -650] = 67
        self.assertTrue(all(water_peak(surface, x, z) is None for x, _, z in pair))
        self.assertEqual(unsupported_sources(world, surface, dirt), (pair, pair))
        self.assertEqual(unsupported_sources(world, surface, set()), (pair, set()))

    def test_waterfall_edge_anchors_the_whole_group(self):
        world = Blocks()
        surface = {(0, 0): 65, (1, 0): 65}
        pair = {(0, 65, 0), (1, 65, 0)}
        for x, y, z in pair:
            world.water(x, y, z, 0)
            world.water(x, y - 1, z, 8)
        world.water(2, 65, 0, 1)
        self.assertEqual(unsupported_sources(world, surface, set()), (pair, pair))
        world.water(2, 65, 0, 0)
        world.values[2, 64, 0] = ("minecraft:stone", False)
        for side in (("minecraft:water", True), ("streamsreflowing:stream", False),
                     ("minecraft:stone", False), ("terrain_slabs:mud_slab", True), None):
            world.values[2, 65, 0] = side
            self.assertEqual(unsupported_sources(world, surface, set()), (pair, set()))

    def test_flowing_or_submerged_water_is_not_a_floating_source(self):
        world = Blocks()
        for x, level, below in ((0, 1, 8), (1, 0, 1), (2, 0, 8)):
            world.water(x, 65, 0, level)
            world.water(x, 64, 0, below)
        world.water(2, 66, 0, 8)
        self.assertEqual(unsupported_sources(world, {(x, 0): 65 for x in range(3)}, set()), (set(), set()))

    def test_stone_pillar_requires_exposed_sides_and_water_around_its_base(self):
        world = Blocks()
        for y, name in enumerate(("cobblestone", "stone", "cobblestone_slab"), start=64):
            world.values[0, y, 0] = ("minecraft:" + name, False)
        for x, z in SIDES:
            world.values[x, 64, z] = ("streamsreflowing:stream", False)
        self.assertTrue(stone_pillar(world, 0, 66, 0))
        world.values[1, 65, 0] = ("minecraft:stone", False)
        self.assertFalse(stone_pillar(world, 0, 66, 0))

    def test_camera_uses_standing_eye_height_and_rejects_points_behind(self):
        camera = dict(x=-690.5, y=94, z=-418.5, yaw=135., pitch=57.934864)
        self.assertEqual(projection(camera, (-737, 65, -414)), [14.6, 35.])
        self.assertIsNone(projection(camera, (-650, 100, -400)))


if __name__ == "__main__":
    unittest.main()
