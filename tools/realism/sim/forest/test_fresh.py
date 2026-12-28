"""Synthetic profile-6 columns exercise the fresh path without a model run or a saved world."""
import io
import struct
import unittest

import numpy as np

from tools.realism.sim.forest import fresh


BIOMES = ("temperate_forest temperate_woodland temperate_grassland boreal_forest boreal_woodland "
          "cold_grassland dry_woodland dry_grassland tropical_forest tropical_woodland desert "
          "snowy_boreal_forest temperate_rainforest montane_forest steppe snowy_boreal_woodland "
          "snowy_tundra alpine_tundra glacial_highlands reed_marsh freshwater_swamp mangrove_swamp "
          "riparian_forest").split()


def window(n=32):
    area = n*n
    climate = dict(treeCover=.9, temperature=11., moisture=1.1, slope=0., wetness=0., marineInfluence=0.)
    return dict(seed=str(-(1 << 63)), x0=-64, z0=16, size=n, biomeNames=BIOMES,
                biomeIds=[1]*area, terrainBiomeIds=[0]*area, meters=[390]*area,
                ground=[75]*area, water=[None]*area, haloMeters=[390]*(n+6)**2,
                trace=dict(slide=[0.]*area), climate={k: [v]*area for k, v in climate.items()})


class FreshTest(unittest.TestCase):
    def test_biome_labels(self):
        field = window()
        field["terrainBiomeIds"][:4] = [-1, -4, -10, -18]
        field["biomeIds"][:4] = [0]*4
        field["water"][4] = 78  # Inland water does not change the land biome.
        ids, names = fresh.display_biomes(field)
        self.assertEqual([names[i] for i in ids[:5]],
                         ["해변", "자갈 해변", "얼어붙은 바다", "깊고 미지근한 바다", "온대 숲"])

    def test_invalid_input(self):
        field = window()
        for seed in (1 << 63, -(1 << 63)-1, 2.5):
            with self.assertRaises(ValueError):
                fresh.generate(dict(field, seed=seed), [])
        for damaged in (dict(field, x0=7), dict(field, water=[]), dict(field, haloMeters=[0])):
            with self.assertRaises(ValueError):
                fresh.generate(damaged, ["minecraft:grass_block"]*1024)

    @unittest.skipUnless(fresh.forest.CLIENT.is_file(), "local tree dimensions unavailable")
    def test_native_climate_and_plant_support(self):
        field = window()
        surface = ["minecraft:grass_block"]*1024
        # The first half is unsuitable even though its supplied climate favours dense forest.
        # Make the glacier rock. A single biome sample no longer owns the plant above it.
        for i in range(512):
            k = i % 8
            if k == 0:
                field["water"][i] = 82
            elif k in (1, 2):
                field["biomeIds"][i] = 0
                field["terrainBiomeIds"][i] = -1 if k == 1 else -12
            elif k == 3:
                field["biomeIds"][i] = 19
                surface[i] = "minecraft:stone"
            else:
                surface[i] = "minecraft:" + ("snow_block", "ice", "stone", "mud")[k-4]
        stream = io.BytesIO()
        fresh._write(stream, field, surface)
        self.assertEqual(struct.unpack_from(">qiii", stream.getvalue()), (-(1 << 63), -64, 16, 32))
        result = fresh.generate(field, surface, density=0)
        self.assertEqual(list(result["variants"]), ["0.5배", "1배", "1.5배"])
        self.assertFalse(any(b.endswith(("_log", "_leaves")) for i, y, b in result["plants"]))
        normal = result["variants"]["1배"]
        self.assertTrue(any(b.endswith("_log") for i, y, b in normal))
        for plants in [result["plants"], *result["variants"].values()]:
            self.assertEqual(len(plants), len({(i, y) for i, y, _ in plants}))
            for i, y, b in plants:
                self.assertGreater(y, field["water"][i] or 75)
                if b.endswith("_log") and y == field["ground"][i] + 1:
                    self.assertGreaterEqual(i, 512)
                if i < 512 and i%8 != 7:
                    # A spreading oak's branches, like its leaves, can overhang a bank.
                    self.assertTrue(b.endswith("_leaves") or (b == "minecraft:oak_log" and y > 76))

    @unittest.skipUnless(fresh.forest.CLIENT.is_file(), "local tree dimensions unavailable")
    def test_lilies_only_in_slow_shallow_water(self):
        field = window(64)
        field.update(water=[76]*4096, waterKind=["river"]*4096,
                     flowSpeed=[0.]*2048 + [.8]*2048, biomeIds=[21]*4096)
        field["climate"]["wetness"] = [1.]*4096
        field["ground"][1024:2048] = [70]*1024
        plants = fresh.generate(field, ["minecraft:mud"]*4096)["plants"]
        self.assertTrue(plants)
        self.assertTrue(all(i < 1024 and y == 77 and b == "minecraft:lily_pad" for i, y, b in plants))

    def test_jittered_plant_biome_and_crop(self):
        field = window()
        field["biomeIds"][::4] = [19]*256
        owners, roots = fresh._owners(field, np.full(1024, 75))
        # All eight candidate quart cells are glacier in the interior.
        self.assertTrue((owners.reshape(32, 32)[4:-4, 4:-4] == 19).all())
        self.assertTrue((roots == owners).all())
        halo = np.pad(np.array(field["biomeIds"]).reshape(32, 32), 8, constant_values=4)
        field.update(haloBiomeIds=halo.ravel().tolist(), haloTerrainBiomeIds=[0]*48**2)
        expanded, _ = fresh._owners(field, np.full(1024, 75))
        self.assertTrue((expanded == 4).any())
        field["haloBiomeIds"][8*48+8] = 3
        with self.assertRaises(ValueError):
            fresh._owners(field, np.full(1024, 75))
        for margin in (-1, 16, 1.5):
            with self.assertRaises(ValueError):
                fresh.generate(field, [], margin=margin)
        lines = iter(['{"site":"fresh","phase":"after"}', "0 80 oak_log",
                      "132 82 oak_leaves", "891 76 fern", "end"])
        self.assertEqual(fresh._plants(lines, "fresh", [75]*1024, n=32, margin=4),
                         [[0, 82, "minecraft:oak_leaves"], [575, 76, "minecraft:fern"]])

    @unittest.skipUnless(fresh.forest.CLIENT.is_file(), "local tree dimensions unavailable")
    def test_mixed_banks_tropical_canopies_and_margin(self):
        n, margin = 160, 16
        field = window(n)
        surface = ["minecraft:grass_block"]*(n*n)
        field.update(flowSpeed=[0.]*(n*n), waterKind=["dry"]*(n*n))
        # Dry savanna, rainforest, flooded swamp, flooded mangrove and glacier.
        for band, (biome, temp, moisture, wet, sea) in enumerate(
                [(7, 27, .5, 0, 0), (9, 28, 1.7, 0, 0), (21, 15, 1.6, 1, 0),
                 (22, 27, 1.8, 1, .9), (19, -10, .2, 0, 0)]):
            section = slice(band*32*n, (band+1)*32*n)
            field["biomeIds"][section] = [biome]*(32*n)
            for k, v in dict(temperature=temp, moisture=moisture, wetness=wet, marineInfluence=sea).items():
                field["climate"][k][section] = [v]*(32*n)
            if wet:
                field["water"][section] = [76]*(32*n)
                field["waterKind"][section] = ["wetland"]*(32*n)
                surface[section] = ["minecraft:mud"]*(32*n)
        result = fresh.generate(field, surface, 0, margin=margin)
        self.assertFalse(any(b.endswith(("_log", "_leaves", "_roots")) for _, _, b in result["plants"]))
        rows = result["variants"]["1배"]
        names = {b.removeprefix("minecraft:") for _, _, b in rows}
        self.assertTrue({"acacia_log", "jungle_log", "cocoa", "vine", "mangrove_roots",
                         "mangrove_leaves", "mangrove_propagule"}.issubset(names))
        self.assertTrue(any(b == "minecraft:oak_log" and y == 76 and 48 <= i//128 < 80 for i, y, b in rows))
        self.assertTrue(all(0 <= i < 128**2 and y > 75 for i, y, _ in rows))
        self.assertFalse(any(i//128 >= 120 for i, _, _ in rows))
        self.assertEqual(result["metrics"]["coverage"]["1.0"]["줄기"],
                         len({i for i, _, b in rows if b.endswith(("_log", "mangrove_roots"))}))


if __name__ == "__main__":
    unittest.main()
