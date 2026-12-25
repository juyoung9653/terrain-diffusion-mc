"""Focused checks for the read-only river width audit."""
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

if __package__:
    from . import audit_river_width as audit
else:
    import audit_river_width as audit


class RiverWidthTest(unittest.TestCase):
    def test_graph_projection_and_lake_mask(self):
        for version in (33, 36):
            with self.subTest(version=version), TemporaryDirectory() as folder:
                path = Path(folder) / "r.-1.-1.srn"
                raw = (audit.HEADER.pack(b"SRN1", version, 123, 1)
                       + audit.EDGE.pack(-20, -10, 78, 2, -10, -10, 76, 5, 1, 1)
                       + struct.pack(">i", 1) + audit.LAKE.pack(74, 0, 4, -20, -12, 2, 2, 1)
                       + struct.pack(">Q", 4))
                path.write_bytes(raw)
                _, edges, lakes = audit.read_graph(path.parent)
                near = audit.nearest_channel(edges, lakes, -15, -8)
                self.assertEqual(near["nearestSavedSegment"]["fullWidth"], 7)
                self.assertEqual(near["nearestSavedSegment"]["distance"], 2)
                self.assertIsNone(near["lake"])
                self.assertEqual(audit.lake_at(lakes, -19, -8)["area"], 16)
                path.write_bytes(raw[:-1])
                with self.assertRaises(ValueError):
                    audit.read_graph(path.parent)

    def test_fixed_distance_excludes_source_junction_terminal_and_lake(self):
        points = [(x, 0, 70, 1 + x / 32) for x in range(0, 161, 10)]
        edges = list(zip(points, points[1:]))
        bounds = (0, -4, 160, 4)
        rows = list(audit.windows(edges, [], bounds, 16, 32))
        self.assertEqual(rows[0]["from"][0], 32)
        self.assertEqual(rows[-1]["to"][0], 128)
        self.assertTrue(all(row["growth"] == 1 for row in rows))
        edges.append(((80, 10, 70, 2), points[8]))
        rows = list(audit.windows(edges, [], bounds, 16, 32))
        self.assertEqual([r["from"][0] for r in rows], [32, 112])
        lake = (67, 1, 42, 0, 1, 1, (1,))
        self.assertEqual(len(list(audit.windows(edges, [lake], bounds, 16, 32))), 1)

    def test_missing_chunk_is_not_a_bank(self):
        class Sample:
            def water(self, pos):
                return pos[0] in (14, 15, 16)

            def chunk(self, cx, cz):
                return True if cx == 0 else None

            def block(self, x, y, z):
                return "streamsreflowing:stream" if x == 13 else "minecraft:air"

        sample = Sample()
        self.assertEqual(audit.transect(sample, sample, [], 14, 0, 67, 1, 0)["status"], "clipped")
        sample.chunk = lambda cx, cz: True
        self.assertEqual(audit.transect(sample, sample, [], 14, 0, 67, 1, 0)["width"], 4.)

    def test_orthogonal_reach_separates_bars_and_stops_at_a_bank(self):
        def wet(x, z):
            self.assertEqual(z, -7)
            return 62 if -6 <= x <= -3 or 0 <= x <= 4 or x == 13 else 0

        result = audit.cross_section(wet, .5, -6.5, 0, 20)
        self.assertEqual(result["outer"], 11)
        self.assertEqual(result["water"], 9)
        self.assertEqual(result["longest"], 5)
        self.assertEqual(result["dryGaps"], 2)
        self.assertEqual(result["runs"], [5, 4])
        def limited(x, z):
            return wet(x, z) if x < 7 else None
        self.assertEqual(audit.cross_section(limited, .5, -6.5, 0, 20)["status"], "clipped")

    def test_saved_reach_uses_twenty_block_arc_and_excludes_both_ends(self):
        class World:
            max_y = 61

            def chunk(self, cx, cz):
                return self

            def block(self, x, y, z):
                return "streamsreflowing:stream" if x == 0 and y == 60 else "minecraft:air"

            def water(self, pos):
                x, y, z = pos
                return y == 61 and 1 <= x <= (3 if z < 52 else 5)

        world = World()
        r = audit.saved_reach(world, world, [((0, 0, 64, 2), (0, 84, 63, 2))], (0, 0, 0, 84))
        self.assertEqual(r["pairs"], 1)
        self.assertEqual(r["peakChanges"]["water"]["growth"], 2)
        self.assertEqual(r["sections"][0]["water"], 4)
        self.assertEqual([r["sections"][i]["station"] for i in (0, -1)], [32, 52])


if __name__ == "__main__":
    unittest.main()
