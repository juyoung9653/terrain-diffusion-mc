"""Check experiment staging and distinguish touching plans from duplicate tiles."""
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

if __package__:
    from . import prepare_streams_experiment as experiment
else:
    import prepare_streams_experiment as experiment


def graph(file, edges, fingerprint=123):
    header = experiment.audit.HEADER.pack(b"SRN1", 36, fingerprint, len(edges))
    rows = b"".join(experiment.audit.EDGE.pack(*a, 70, 1, *b, 69, 2, 0, 0) for a, b in edges)
    file.write_bytes(header + rows + struct.pack(">i", 0))


class ExperimentTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.out = self.root / "staged"
        self.config = self.root / "reflowing.properties"
        self.original = ("minStreamLength=512\nconnectNearbyWater=false\nconnectRadius=128\n"
                         "watershedSize=BLOCKS_768\nterrainAccuracyLevel=MEDIUM\n")
        self.config.write_text(self.original)

    def test_stage_changes_only_target_settings_and_refuses_reuse(self):
        experiment.prepare(self.out, 4096, True, self.config)
        self.assertEqual(self.config.read_text(), self.original)
        settings = experiment.properties((self.out / experiment.SETTINGS).read_text())
        pack = experiment.properties((self.out / experiment.RELATIVE_PACK).read_text())
        self.assertEqual(settings["terrainAccuracyLevel"], "MEDIUM")
        self.assertEqual(settings["watershedSize"], "BLOCKS_4096")
        self.assertEqual(settings["connectNearbyWater"], "true")
        self.assertEqual(settings["connectRadius"], "-1")
        for key in settings.keys() & pack.keys():
            self.assertEqual(settings[key], pack[key])
        for key, value in experiment.properties(experiment.PACK.read_text()).items():
            if key != "watershedSize":
                self.assertEqual(value, pack[key])
        with self.assertRaises(FileExistsError):
            experiment.prepare(self.out, 2048, False)

    def test_duplicate_override_rejected_before_writing(self):
        self.config.write_text(self.original + "minStreamLength=576\n")
        with self.assertRaisesRegex(ValueError, "duplicate"):
            experiment.prepare(self.out, 4096, False, self.config)
        self.assertFalse(self.out.exists())

    def test_verify_checks_pack_and_effective_size_independently(self):
        experiment.prepare(self.out, 2048, False)
        world = self.root / "world"
        folder = world / "streamsreflowing/minecraft_overworld"
        folder.mkdir(parents=True)
        graph(folder / "r.0.-1.srn", [])
        pack = (self.out / experiment.RELATIVE_PACK).read_text()
        pin = folder.parent / "config_packs.pin"
        pin.write_text(pack.replace("#minecraft:", r"\#minecraft\:"))
        (folder / "watershed.pin").write_text("2048")
        self.assertFalse(experiment.verify(self.out, world)["connectNearbyWaterInPack"])
        (folder / "watershed.pin").write_text("768")
        with self.assertRaisesRegex(ValueError, "Actual watershed"):
            experiment.verify(self.out, world)
        pin.write_text(pack.replace("connectNearbyWater=false", "connectNearbyWater=true"))
        with self.assertRaisesRegex(ValueError, "connectNearbyWater"):
            experiment.verify(self.out, world)

    def test_exact_directed_endpoints_only(self):
        a, b, c = (1, 0), (2, 0), (3, 0)
        graph(self.root / "r.-1.0.srn", [(a, b)])
        file = self.root / "r.0.0.srn"
        for edges in [[((2.01, 0), c)], [(c, b)], [(b, a)], [(a, b), (b, c)]]:
            graph(file, edges)
            self.assertEqual(experiment.boundary_links(self.root)["crossTileEndpointMatches"], 0)
        graph(file, [(b, c)])
        joins = experiment.boundary_links(self.root)
        self.assertEqual(joins["crossTileEndpointMatches"], 1)
        self.assertEqual(joins["examples"][0]["grades"], [69, 70])
        graph(file, [(b, c)], fingerprint=100)
        with self.assertRaisesRegex(ValueError, "matching"):
            experiment.boundary_links(self.root)


if __name__ == "__main__":
    unittest.main()
