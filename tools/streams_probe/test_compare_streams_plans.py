"""Small saved-plan comparisons, without launching Minecraft."""
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

if __package__:
    from . import compare_streams_plans as plans
else:
    import compare_streams_plans as plans


class StreamsPlanTest(unittest.TestCase):
    def test_longest_upstream_path_counts_once_and_rejects_splits(self):
        a, b, c, d = (0, 0), (3, 4), (3, 2), (9, 4)
        edges = [(a, b), (c, b), (b, d), (b, d)]
        self.assertEqual(plans.mainstems(edges), ({d: 11}, 0))
        self.assertEqual(plans.mainstems(edges + [(b, (10, 5))]), ({}, 2))
        self.assertEqual(plans.mainstems(edges + [(b, a)]), ({}, 1))

    @staticmethod
    def fixture(path, x, width):
        folder = path / "streamsreflowing/minecraft_overworld"
        folder.mkdir(parents=True)
        (folder / "watershed.pin").write_text("2048")
        data = (plans.audit.HEADER.pack(b"SRN1", 36, 1, 1) +
                plans.audit.EDGE.pack(x, 0, 80, .4, x, 800, 70, width, 0, 0) +
                struct.pack(">i", 0))
        (folder / "r.0.0.srn").write_bytes(data)
        return folder

    def test_same_tiles_only_and_missing_channel_is_not_zero_growth(self):
        with TemporaryDirectory() as tmp, patch.object(plans, "identity", return_value=(123, 1)):
            ref, candidate = Path(tmp) / "old", Path(tmp) / "new"
            a = self.fixture(ref, 0, 10)
            (a / "r.1.0.srn").write_bytes(b"out of scope")
            b = self.fixture(candidate, 2, 5)
            bounds = (-10, 0, 10, 800)
            report = plans.compare(ref, candidate, bounds)
            self.assertEqual(report["sharedTiles"], ["r.0.0.srn"])
            self.assertEqual(report["reference"]["medianLength"], 800)
            self.assertEqual(report["reference"]["sourceWidthP95"], .8)
            self.assertIsNone(report["candidateAtReferencePeakRoundedXZ"])
            self.assertEqual(report["unmatchedLongTerminalXZ"], 1)
            (b / "watershed.pin").write_text("4096")
            with self.assertRaisesRegex(ValueError, "watershed"):
                plans.compare(ref, candidate, bounds)

    def test_identity_guard(self):
        with patch.object(plans, "identity", side_effect=[(123, 1), (123, 2)]):
            with self.assertRaisesRegex(ValueError, "scale"):
                plans.compare(Path("old"), Path("new"), (0, 0, 20, 20))

    def test_by_site_uses_distinct_networks_and_filters_boundary_candidates(self):
        def tile(path, x, start, finish):
            path.write_bytes(plans.audit.HEADER.pack(b"SRN1", 36, 1, 1) +
                             plans.audit.EDGE.pack(x, start, 80, 1, x, finish, 75, 5, 0, 0) +
                             struct.pack(">i", 0))

        with TemporaryDirectory() as tmp, patch.object(plans, "identity", return_value=(123, 1)):
            ref, candidate = Path(tmp) / "old", Path(tmp) / "new"
            self.fixture(ref, 0, 10)
            folder = self.fixture(candidate, 3, 5)
            (folder / "watershed.pin").write_text("4096")
            tile(folder / "r.1.0.srn", 3, 800, 3000)
            # This longer network must not inflate either the count or the joins.
            tile(folder / "r.2.0.srn", 900, 0, 2000)
            tile(folder / "r.3.0.srn", 900, 2000, 6000)
            result = plans.compare_sites(ref, candidate, ((1, 100), (2, 500)))
            before, after = result["reference"], result["candidate"]
            self.assertEqual(before["atLeast3000"], 0)
            self.assertEqual(after["atLeast3000"], 1)
            self.assertEqual(after["savedMainstems"], 1)
            self.assertEqual([s["network"] for s in after["sites"]], [0, 0])
            self.assertEqual([s["nearestSavedSegment"]["distance"] for s in after["sites"]], [2, 1])
            self.assertEqual(after["networks"][0]["maxLength"], 3000)
            self.assertGreater(after["networks"][0]["growthP95"], 0)
            self.assertEqual(after["boundaryCandidates"]["crossTileEndpointMatches"], 1)
            separate = plans.site_networks(folder, 4096, ((1, 100), (890, 100)))
            self.assertEqual(separate["atLeast3000"], 2)
            self.assertEqual([s["network"] for s in separate["sites"]], [0, 1])

    def test_by_site_empty_graph_and_equal_size_guard(self):
        with TemporaryDirectory() as tmp, patch.object(plans, "identity", return_value=(123, 1)):
            ref, candidate = Path(tmp) / "old", Path(tmp) / "new"
            self.fixture(ref, 0, 1)
            folder = self.fixture(candidate, 2, 2)
            with self.assertRaisesRegex(ValueError, "equal watershed"):
                plans.compare_sites(ref, candidate)
            (folder / "watershed.pin").write_text("4096")
            (folder / "r.0.0.srn").write_bytes(plans.audit.HEADER.pack(b"SRN1", 36, 1, 0) +
                                              struct.pack(">i", 0))
            result = plans.compare_sites(ref, candidate)["candidate"]
            self.assertEqual(result["networks"], [])
            self.assertEqual([s["at"] for s in result["sites"]], list(plans.SITES))
            self.assertTrue(all(s["nearestSavedSegment"] is None for s in result["sites"]))


if __name__ == "__main__":
    unittest.main()
