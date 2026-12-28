import io
from pathlib import Path
import struct
import unittest

from .run import Band, _compare, _predict, run


class GeologyReplayTest(unittest.TestCase):
    def test_roof_preserves_cap_ore_and_void(self):
        band = Band("strata", "산", -2, 3, None, 7)
        names = "podzol dirt dirt stone stone iron_ore cave_air".split()
        columns = [(90, 90, ["minecraft:" + s for s in names])]
        stream = io.BytesIO(b"andesite\n" + bytes([0, 0, 0, 0, 1, 1, 1]))
        site, check, _ = _compare(band, 1, columns, stream, "")
        self.assertEqual((check["total"], check["different"]), (1, 1))
        self.assertEqual(site["before"][:4], site["after"][:4])
        self.assertEqual(site["after"][4:], [[0, 86, "minecraft:andesite"], [0, 85, "minecraft:iron_ore"]])

    def test_dry_flooded_and_rock_are_separate(self):
        band = Band("aquifer", "물", -5, 7, -31, 5)
        names = "air cave_air water basalt stone".split()
        columns = [(95, -31, ["minecraft:" + s for s in names])]
        stream = io.BytesIO(b"cave_air water andesite\n" + bytes([1, 2, 3, 1, 3]))
        site, check, stats = _compare(band, 1, columns, stream, "")
        self.assertEqual((check["total"], check["different"]), (5, 3))
        self.assertEqual(stats, dict(savedAir=2, savedWater=1, predictedAir=2, predictedWater=1))
        self.assertEqual(site["after"][0], [0, -32, "minecraft:water"])
        self.assertEqual((site["kind"], site["cut"]), ("prediction", -31))
        with self.assertRaises(ValueError):
            _compare(band, 1, columns, io.BytesIO(b"cave_air\n"), "")

    def test_model_uses_absolute_coordinates_and_column_order(self):
        # A four-column square and a shifted square share the first square's east edge.
        data = struct.pack(">qiiifff?i", 8984794872968810960, 1, -64, 2, 30, 30, 12, True, 2)
        for x in (1639, 1640):
            data += struct.pack(">?8i", True, x, 156, -31, 12, 100, 100, 100, 100)
        result = _predict(data)
        windows = []
        for _ in range(2):
            palette = [None] + result.readline().decode().split()
            windows.append([[palette[i] for i in result.read(12)] for _ in range(4)])
        self.assertEqual(result.read(), b"")
        self.assertEqual(windows[0][1::2], windows[1][::2])
        self.assertEqual(windows[1][0][:3], ["water"] * 3)

    def test_invalid_parameters_fail_before_reading_a_world(self):
        for settings in (dict(depth=-1), dict(temperature=float("nan")), dict(regional=1)):
            with self.assertRaises(ValueError):
                run(Path("."), 64, **settings)
