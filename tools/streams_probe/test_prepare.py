"""Fresh Streams fixture scale selection without launching Minecraft."""
from __future__ import annotations

import gzip
import hashlib
import json
from pathlib import Path
import runpy
import sys
import tempfile
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from streams_probe import prepare

NBT_FIELDS = runpy.run_path(str(ROOT / "tools/river_planner/prepare-playtest.py"))["nbt_fields"]


class PrepareScaleTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "source"
        (self.source / "mods").mkdir(parents=True)
        (self.source / "config").mkdir()
        (self.source / "terrain-diffusion-models").mkdir()
        (self.source / "mods/StreamsReflowing-1.21.1-neoforge-2.17.1.jar").write_bytes(b"streams")
        (self.source / "config/terrain-diffusion-mc.properties").write_text("decoder_precision=fp32\n")
        (self.source / "config/streamsreflowing.properties").write_text("generateStreams=true\ngenerateLakes=true\n")
        for name in ("base_model.onnx", "coarse_model.onnx", "decoder_model.onnx",
                     "pipeline_data.json", "world_pipeline_config.json"):
            (self.source / "terrain-diffusion-models" / name).write_bytes(name.encode())

    def prepare(self, *arguments: str) -> Path:
        run_root = self.root / "runs"
        with mock.patch.object(prepare, "RUNS", run_root), mock.patch.object(
                sys, "argv", ["prepare.py", "--source", str(self.source), "--name", "scale", *arguments]):
            prepare.main()
        return run_root / "scale"

    def test_scale_one_persists_marker_and_preset(self) -> None:
        run = self.prepare("--streams-version", "2.17.1", "--scale", "1", "--seed", "42")
        manifest = json.loads((run / "input-manifest.json").read_text())
        marker = run / "world/data/terrain_diffusion_world_settings.dat"
        fields = NBT_FIELDS(gzip.decompress(marker.read_bytes()))
        preset = json.loads((run / "world/datapacks/td-probe-world-preset/data/"
                             "terrain-diffusion-mc/worldgen/world_preset/terrain_diffusion.json").read_text())
        self.assertEqual(manifest["scale"], 1)
        self.assertEqual(manifest["freshScaleMarker"], {
            "scale": 1, "sha256": hashlib.sha256(marker.read_bytes()).hexdigest()})
        self.assertEqual(fields[("data", "scale")][3], 1)
        self.assertEqual(fields[("data", "explicit_scale")][3], 1)
        self.assertEqual(fields[("data", "fast_ground_sampling")][3], 1)
        self.assertEqual(preset["dimensions"]["minecraft:overworld"]["type"],
                         "terrain-diffusion-mc:terrain_diffusion_scale_1")

    def test_default_scale_keeps_the_base_preset_but_is_explicit(self) -> None:
        run = self.prepare("--streams-version", "2.17.1")
        manifest = json.loads((run / "input-manifest.json").read_text())
        self.assertEqual(manifest["scale"], 2)
        self.assertTrue((run / "world/data/terrain_diffusion_world_settings.dat").is_file())
        self.assertFalse((run / "world/datapacks/td-probe-world-preset").exists())

    def test_native_streams_copies_both_migration_inputs_and_local_pack(self) -> None:
        version = prepare.STREAMS_300
        (self.source / f"mods/StreamsReflowing-1.21.1-neoforge-{version}.jar").write_bytes(b"fixture")
        names = ["reflowing.properties", "streamsreflowing-packs.properties",
                 "streamsreflowing/packs/td-natural-rivers.properties"]
        for name in names:
            path = self.source / "config" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(name)
        run = self.prepare("--streams-version", version)
        manifest = json.loads((run / "input-manifest.json").read_text())
        for name in [*names, "streamsreflowing.properties"]:
            self.assertEqual(manifest["configs"][name], prepare.digest(self.source / "config" / name))
            self.assertEqual(prepare.digest(run / "config" / name), manifest["configs"][name])

    def test_scaled_terralith_preset_keeps_natural_biomes(self) -> None:
        for name in ("Terralith_1.21.1_fixture_Neoforge.jar", "lithostitched-fixture.jar"):
            (self.source / "mods" / name).write_bytes(name.encode())
        run = self.prepare("--streams-version", "2.17.1", "--scale", "1", "--terralith")
        pack = run / "world/datapacks/terrain-diffusion-terralith-surface"
        relative = Path("data/terrain-diffusion-mc/worldgen/world_preset/terrain_diffusion.json")
        preset = json.loads((pack / relative).read_text(encoding="utf-8"))
        overworld = preset["dimensions"]["minecraft:overworld"]
        self.assertEqual(overworld["type"], "terrain-diffusion-mc:terrain_diffusion_scale_1")
        self.assertTrue(overworld["generator"]["biome_source"]["natural_biomes"])
        self.assertTrue(overworld["generator"]["biome_source"]["terralith"])
        self.assertFalse((run / "world/datapacks/td-probe-world-preset").exists())
        manifest = json.loads((run / "input-manifest.json").read_text())
        self.assertEqual(manifest["compatPack"][str(relative)], prepare.digest(pack / relative))


if __name__ == "__main__":
    unittest.main()
