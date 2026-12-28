"""Synthetic inputs exercise the offline adapter without loading models or saved chunks."""
import subprocess
import tempfile
import unittest

import numpy as np

from .fresh import CLIMATE, SOURCE_FILES, TRACE, _pack, _surface_biomes, generate, java_bin


def _field(size=32):
    area = size*size
    climate = dict(zip(CLIMATE, (.5, 12., 1., .1, 0., 0., 0.), strict=True))
    return dict(size=size, seed=8984794872968810960, x0=1616, z0=144,
                original=[100]*area, ground=[100]*area, water=[None]*area, meters=[1140]*area,
                waterKind=["dry"]*area, seal=[None]*area, bed=[None]*area, sediment=[None]*area,
                biomeIds=[1]*area, terrainBiomeIds=[0]*area, groundwaterDepth=[30.]*area,
                lakeDelta=[0]*area, bedPatch=[.7]*area,
                trace={k: [0.]*area for k in TRACE}, climate={k: [v]*area for k, v in climate.items()})


def _edit(field, i, **values):
    for k, v in values.items():
        (field["climate"] if k in CLIMATE else field)[k][i] = v


def _block(result, i, y):
    _, n, _ = result["blocks"].shape
    return result["palette"][result["blocks"][y-result["low"], i//n, i%n]]


class SeedGeologyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.classes = cls.enterClassContext(tempfile.TemporaryDirectory(prefix="td-seed-block-tests-"))
        subprocess.run([java_bin() / "javac", "-source", "21", "-target", "21", "-proc:none",
                        "-encoding", "UTF-8", "-d", cls.classes, *SOURCE_FILES], check=True)
        f = _field()
        _edit(f, 1, waterKind="river", water=99, ground=96, seal=93, sediment="GRAVEL", bed="minecraft:gravel")
        _edit(f, 2, waterKind="lake", water=103, ground=98, seal=94)
        _edit(f, 3, waterKind="wetland", water=101, biomeIds=21)
        _edit(f, 4, waterKind="bank", ground=98, seal=94, sediment="SAND")
        _edit(f, 5, waterKind="lake", water=100, ground=99, seal=96, lakeDelta=65)
        _edit(f, 6, waterKind="ocean", water=62, ground=59, original=59, meters=-20,
              terrainBiomeIds=-14, biomeIds=0, temperature=25.)
        _edit(f, 7, waterKind="ocean", water=62, ground=35, original=35, meters=-830,
              terrainBiomeIds=-15, biomeIds=0, temperature=-20.)
        _edit(f, 8, terrainBiomeIds=-1, biomeIds=0, ground=63, original=63, meters=30)
        _edit(f, 9, terrainBiomeIds=-4, biomeIds=0, ground=64, original=64, meters=60)
        _edit(f, 10, biomeIds=11, temperature=30., moisture=.02)
        _edit(f, 11, biomeIds=19, temperature=-25., snowRetention=1., original=391, ground=391, meters=9870)
        _edit(f, 12, waterKind="lake_bank", ground=102, seal=100)
        _edit(f, 13, waterKind="ocean", water=62, ground=57, original=55, seal=55,
              terrainBiomeIds=-12, biomeIds=0, meters=-74)
        for k, key in (("haloTerrainBiomeIds", "terrainBiomeIds"), ("haloMeters", "meters")):
            f[k] = np.pad(np.asarray(f[key]).reshape(32, 32), 18, mode="edge").ravel().tolist()
        # Retain a water table under a raised bank, one outside the visible crop
        # and two distinct neighbouring planes which must not cut their divide.
        wet = np.zeros((68, 68), dtype=np.int16)
        wet[18, 18+3] = 102
        _edit(f, 16*32, ground=101, waterKind="bank", seal=99, sediment="ORIGINAL", biomeIds=21)
        wet[18+16, 18] = 101
        _edit(f, 16*32+31, ground=101, original=101, biomeIds=21)
        wet[18+16, 18+32] = 101
        _edit(f, 20*32+16, ground=101, original=101, biomeIds=21)
        wet[18+20, 18+15] = 101
        wet[18+20, 18+17] = 100
        f["haloWetlandWaterLevels"] = wet.ravel().tolist()
        cls.result = generate(f, classes=cls.classes)

    def test_seeded_disks_and_wetland_filter(self):
        f = _field(48)
        f.update(x0=1920, z0=-32)

        def index(x, z):
            return x - f["x0"] + (z - f["z0"]) * 48

        # Same two sand draws as the saved river, one in a synthetic swamp.
        # Clay and gravel have independent streams. The gravel disk reaches
        # across the chunk boundary into an otherwise dry forest.
        for x, z in [(1925, -22), (1954, -2), (1933, -20), (1935, -13)]:
            _edit(f, index(x, z), waterKind="river", ground=99, water=101, seal=96, sediment="GRAVEL")
        for z in range(-12, 8):
            for x in range(1945, 1966):
                _edit(f, index(x, z), biomeIds=21)
        r = generate(f, classes=self.classes)
        self.assertEqual(_block(r, index(1925, -22), 99), "minecraft:gravel")
        self.assertEqual(_block(r, index(1925, -22), 100), "minecraft:water")
        self.assertEqual(_block(r, index(1930, -22), 100), "minecraft:sand")
        self.assertEqual(_block(r, index(1931, -22), 100), "minecraft:grass_block")
        self.assertEqual(_block(r, index(1933, -19), 99), "minecraft:clay")
        self.assertEqual(_block(r, index(1936, -13), 100), "minecraft:gravel")
        self.assertEqual(_block(r, index(1955, -2), 100), "minecraft:grass_block")

    def test_water_bed_support_and_sediment(self):
        r = self.result
        # A dry, non-arid bank can repaint the sand cap after the river pass.
        self.assertEqual(r["surface"][1:6], ["minecraft:" + k for k in
                         ("gravel", "clay", "mud", "grass_block", "gravel")])
        self.assertEqual(_block(r, 1, 93), "minecraft:stone")
        self.assertEqual(_block(r, 1, 99), "minecraft:water")
        self.assertEqual(_block(r, 1, 100), "minecraft:air")
        self.assertEqual(_block(r, 3, 98), "minecraft:mud")
        self.assertEqual(_block(r, 12, 102), "minecraft:clay")
        self.assertEqual(_block(r, 13, 56), "minecraft:clay")

    def test_wetland_plan_survives_river_and_halo(self):
        r = self.result
        self.assertEqual(r["surface"][16*32], "minecraft:mud")
        self.assertEqual(r["ground"][16*32+31], 100)
        self.assertEqual(_block(r, 16*32+31, 101), "minecraft:air")
        self.assertEqual(r["ground"][20*32+16], 101)

    def test_ocean_shore_desert_and_snow(self):
        r = self.result
        self.assertEqual(_block(r, 6, 62), "minecraft:water")
        self.assertEqual(_block(r, 6, 57), "minecraft:sand")
        self.assertEqual(_block(r, 7, 62), "minecraft:ice")
        self.assertEqual(_block(r, 7, 61), "minecraft:water")
        self.assertEqual(r["surface"][8:11], ["minecraft:sand", "minecraft:gravel", "minecraft:sand"])
        self.assertEqual(_block(r, 8, 62), "minecraft:sandstone")
        self.assertIn(r["surface"][11], ("minecraft:packed_ice", "minecraft:snow_block"))
        self.assertEqual(_block(r, 11, 390), "minecraft:packed_ice")
        if r["snow"][11]:
            self.assertEqual(_block(r, 11, 392), "minecraft:snow")

    def test_yzx_and_real_model_groundwater(self):
        r = self.result
        self.assertEqual((r["low"], r["palette"][0], r["blocks"].dtype), (-64, "minecraft:air", np.uint16))
        self.assertTrue(np.all(r["blocks"][0] == r["palette"].index("minecraft:bedrock")))
        i = (156 - 144)*32 + 1640 - 1616
        self.assertEqual([_block(r, i, y) for y in (-33, -32, -31)], ["minecraft:water"]*3)
        self.assertGreater(r["metrics"]["cutCells"], 0)
        self.assertLess(r["cut"], 62)
        self.assertEqual(r["surface"], [_block(r, i, y) for i, y in enumerate(r["ground"])])

    def test_reject_inconsistent_planes(self):
        for values in (dict(waterKind="river"), dict(temperature=float("nan")), dict(water=100)):
            f = _field(2)
            _edit(f, 0, **values)
            with self.assertRaises(ValueError):
                _pack(f)
        f = _field(2)
        f["haloMeters"] = [0]*4
        with self.assertRaises(ValueError):
            _pack(f)

    def test_quart_neighbour_outside_the_plant_chunk(self):
        # These four caps in a 64-block window used to take the local forest
        # climate because their shared swamp quart lies beyond the west edge.
        f = _field(64)
        f.update(seed=20261228, x0=1568, z0=144, haloMeters=[1140]*10000, haloTerrainBiomeIds=[0]*10000)
        caps = [(1568, 74, 190), (1568, 75, 191), (1569, 75, 191), (1568, 75, 192)]
        sites = [(z-f["z0"])*64 + x-f["x0"] for x, y, z in caps]
        for i, (_, y, _) in zip(sites, caps):
            _edit(f, i, original=y, ground=y)
        self.assertTrue(np.all(_surface_biomes(f, 18)[sites] == 1))
        owners = np.ones((100, 100), dtype=int)
        owners[188-f["z0"]+18, 1564-f["x0"]+18] = 21
        f["haloBiomeIds"] = owners.ravel().tolist()
        self.assertTrue(np.all(_surface_biomes(f, 18)[sites] == 21))
        f["haloBiomeIds"][18*100+18] = 21
        with self.assertRaisesRegex(ValueError, "바이옴"):
            _pack(f)

    def test_full_512_window_and_nested_128_across_negative_tiles(self):
        def window(n):
            f = _field(n + 32)
            f["x0"], f["z0"] = -256-n//2-16, 256-n//2-16
            side = n + 68
            z, x = np.indices((side, side))
            cliff = (x - side//2 >= 0) & (z - side//2 >= 0)
            heights = np.where(cliff, 1470, 1140)
            f.update(haloMeters=heights.ravel().tolist(), haloTerrainBiomeIds=[0]*side**2,
                     meters=heights[18:-18, 18:-18].ravel().tolist(),
                     original=np.where(cliff[18:-18, 18:-18], 111, 100).ravel().tolist())
            f["ground"] = f["original"].copy()
            if n == 512:
                _edit(f, 0, biomeIds=19, temperature=-25., snowRetention=1.)
            return generate(f, margin=16, classes=self.classes)

        large, small = window(512), window(128)
        self.assertEqual(large["blocks"].shape[1:], (544, 544))
        self.assertGreater(large["snow"][0], 0)
        self.assertEqual(large["metrics"]["snowColumns"], 0)
        ids = np.array([large["palette"].index(b) for b in small["palette"]], dtype=np.uint16)
        np.testing.assert_array_equal(large["blocks"][:, 192:-192, 192:-192], ids[small["blocks"]])
        terrain = np.array(large["ground"]).reshape(544, 544)[16:-16, 16:-16]
        air = water = 0
        water_id = large["palette"].index("minecraft:water")
        for row in range(len(large["blocks"])):
            buried = terrain > row + large["low"]
            layer = large["blocks"][row, 16:-16, 16:-16]
            air += np.count_nonzero(buried & (layer == 0))
            water += np.count_nonzero(buried & (layer == water_id))
        self.assertEqual((air, water), (large["metrics"]["caveAir"], large["metrics"]["caveWater"]))
