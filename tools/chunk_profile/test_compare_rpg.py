"""Small synthetic 1.21.1 MCA fixtures. No game, model files or player saves."""
from contextlib import redirect_stdout
import gzip
from hashlib import sha256
import importlib.util
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile
import zlib

SPEC = importlib.util.spec_from_file_location("compare_rpg", Path(__file__).with_name("compare_rpg.py"))
C = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(C)
COORD = [-1, 32]


def put(path, data):
    path.write_text(json.dumps(data), encoding="utf8")


def tag(kind, name, payload):
    return bytes([kind]) + text(name) + payload


def text(s):
    return struct.pack(">H", len(s)) + s.encode("ascii")


def named(key, value):
    return tag(8, key, text(value))


def integer(key, value):
    return tag(3, key, struct.pack(">i", value))


def compound(key, *tags):
    return tag(10, key, b"".join(tags)+b"\0")


def items(key, kind, *parts):
    return tag(9, key, struct.pack(">Bi", kind, len(parts))+b"".join(parts))


def chunk(level="0", reverse=False, biome="plains", box=5, status="full", ground=0, water_at=(0,),
          water_id="minecraft:water"):
    water = named("Name", water_id) + compound("Properties", named("level", level)) + b"\0"
    air = named("Name", "minecraft:air")+b"\0"
    palette = [air, water]
    if reverse:
        palette.reverse()
    mask = 0x1111111111111111 if reverse else 0
    words = [mask]*256
    for i in water_at:
        words[i//16] ^= 1 << (4*(i%16))
    data = tag(12, "data", struct.pack(">i256Q", 256, *words))
    section = (tag(1, "Y", b"\xff") + compound("block_states", items("palette", 10, *palette), data)
               + compound("biomes", items("palette", 8, text("minecraft:"+biome))) + b"\0")
    piece = named("id", "minecraft:jigsaw") + tag(11, "BB", struct.pack(">7i", 6,-10,-3,512,box,4,522)) + b"\0"
    start = compound("minecraft:village", named("id", "minecraft:village"), integer("ChunkX", -1),
                     integer("ChunkZ", 32), items("Children", 10, piece))
    return compound("", integer("xPos", -1), integer("zPos", 32), named("Status", "minecraft:"+status),
                    items("sections", 10, section), compound("structures", compound("starts", start)),
                    compound("Heightmaps", tag(12, "MOTION_BLOCKING_NO_LEAVES",
                        struct.pack(">i22Q",22,ground,*([0]*21)))))


def save_chunk(path, codec=2, **options):
    region = path / C.WORLD / "region"
    region.mkdir(parents=True, exist_ok=True)
    buf = bytearray(8192)
    struct.pack_into(">I", buf, 31*4, 0x201)
    encoded = zlib.compress(chunk(**options))
    buf += struct.pack(">IB", len(encoded)+1, codec) + encoded
    (region / "r.-1.1.mca").write_bytes(buf.ljust(12288, b"\0"))


def record(path):
    return dict(sha256=sha256(path.read_bytes()).hexdigest(), bytes=path.stat().st_size)


SRN = "streamsreflowing/minecraft_overworld/r.-2.0.srn"


def river(path, *, x=3.0, grade=4.2, width=1.4, version=36, tail=b"", count=1):
    file = path/C.WORLD/SRN
    file.parent.mkdir(parents=True, exist_ok=True)
    row = struct.pack(">10d", x,0.0,grade,width,5.,6.,7.,8.,9.,10.)
    file.write_bytes(struct.pack(">4siqi", b"SRN1",version,47,count) + row*count + bytes(4) + tail)


def fixture(path, addon=False):
    mods = path / "mods"
    mods.mkdir(parents=True)
    save_chunk(path)
    river(path)
    (path / "logs").mkdir()
    (path / "logs/latest.log").write_text(
        "INFO [SR-PLANTIME] plate PlateKey[cx=-2, cz=0]: 38.51 s total, 0 segs\n"
        "INFO [SR-NETHASH] plate PlateKey[cx=-2, cz=0] segs=0 lakes=0 shape=cbf29ce484222325\n",
        encoding="utf8")
    level = compound("", compound("Data", compound("WorldGenSettings", tag(4, "seed", struct.pack(">q", 123)),
                         compound("dimensions", compound("minecraft:overworld",
                            named("type", "terrain-diffusion-mc:terrain_diffusion_scale_1"))))))
    level_file = path / C.WORLD / "level.dat"
    level_file.write_bytes(gzip.compress(level, mtime=0))
    (mods / C.STREAMS).write_bytes(b"pre218")
    (mods / "chunk-profile-123.jar").write_bytes(b"diagnostic")
    with ZipFile(mods / "td.jar", "w") as z:
        z.writestr("data/terrain-diffusion-mc/dimension_type/terrain_diffusion_scale_1.json",
                   '{"height":16,"min_y":-16}')
    files = {"mods/"+name: record(mods / name) for name in (C.STREAMS, "td.jar")}
    td = dict(source_filename="td.jar", kind="installed", **files["mods/td.jar"])
    streams = dict(source_filename=C.STREAMS, mod_id="streamsreflowing", **files["mods/"+C.STREAMS])
    setup = dict(kind="new-world-pre218", artifact=streams,
                 excluded_metadata=["data/terrain_diffusion_natural_rivers.dat","data/terrain_diffusion_streams_exact_v1.txt"])
    level_hash = record(level_file)
    m = dict(complete=True, seed=123, scale=1, versions={"net.minecraft":"1.21.1", "net.neoforged":"21.1.264"},
             files=files, source_files=dict(files), streams_cache=dict(enabled=False),
             excluded_world_data=["Streams graphs"], streams_setup=setup, terrain_diffusion_artifact=td,
             source_world_metadata_sha256={"level.dat":level_hash["sha256"]}, streams_ablation=dict(enabled=False),
             input_overrides={}, fresh_level_dat_sha256=level_hash["sha256"],
             active_mod_jars=2+int(addon), expected_active_mod_jars=2+int(addon))
    files[C.WORLD+"level.dat"] = level_hash
    if addon:
        with ZipFile(mods/"addon.jar", "w") as z:
            z.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="rpgterrain"\n')
        files["mods/addon.jar"] = record(mods/"addon.jar")
        m["terrain_addon"] = dict(filename="addon.jar", **files["mods/addon.jar"])
    put(path/"input-manifest.json", m)
    p = dict(diagnostic_sha256=record(mods/"chunk-profile-123.jar")["sha256"], instance_properties=[C.VERIFY] if addon else [],
             settle_seconds=45, streams_settle_seconds=0, request_telemetry=False, copied_streams_cache=m["streams_cache"], side=1, regions="-1,32", prefetch=8, restart=False,
             pid=42, start_epoch=100)
    put(path/"process.json", p)
    sample = dict(chunk=COORD, center=[-8,-10,520], worldSurfaceY=-10, biome="minecraft:plains", structures=[], status="full")
    fp = sha256(b"[-1, 32]|-10|minecraft:plains|[]\n").hexdigest()
    phase = dict(status="success", phaseIndex=0, phaseCount=1, timingIsolated=True, world="chunk-profile",
                 startedUtc="2026-12-25T00:00:00Z", alreadyLoadedBefore=[], elapsedSeconds=2 if addon else 3,
                 target=dict(firstChunk=COORD, side=1, count=1, prefetch=8), chunks=[sample], terrainStructureFingerprint=fp)
    phase.update(availableProcessors=8, timingScope="full", processCpuScope="JVM", preloadedTargetPolicy="reject",
                 readiness=dict(settleSecondsRequested=45, streamsSettleSecondsRequested=0,
                                idleConfirmationSeconds=3, maxSettleSeconds=300))
    phase.update({k: {"available":True} for k in ("tdBefore", "tdAfter", "onnxBefore", "onnxAfter")})
    receipt = dict(status="success", timingIsolated=True, verifyRestart=False, requestedRegions=[COORD],
                   world="chunk-profile", phases=[phase])
    put(path/"receipt.json", receipt)
    put(path/"launch-result.json", dict(passed=True, exit_code=0, timed_out=False,
                                        source_world_metadata_unchanged=True, receipt=receipt))


def wetland_fixture(path, different=False):
    process = C.read(path/"process.json")
    sites = [[1072,-1056],[-12256,32544],[16416,16416],[-752,-352]]
    centers = dict(zip(C.WETLAND_NAMES, sites))
    measured = ";".join(f"{x},{z}" for x,z in sites)
    process.update(instance_properties=[], wetland_spatial_audit=True, wetland_sites=measured, wetland_baseline=None)
    put(path/"process.json", process)
    # Use tiny windows only for integration tests. The unpatched verifier must reject them.
    data = bytearray(C.WETLAND_HEADER+b"\n")
    for name, (cx, cz) in centers.items():
        for z in range(cz-512, cz-504, 4):
            for x in range(cx-512, cx-504, 4):
                data.extend(f"{name},{x},{z},20,{int(different)},0,0,0,0,0,0,0,0,0,0\n".encode())
    (path/C.WETLAND_CSV).write_bytes(data)
    receipt = C.read(path/"receipt.json")
    receipt["timingIsolated"] = False
    phase = receipt["phases"][0]
    phase.update(timingIsolated=False, wetlandPhysicalAuditSeconds=.25,
                 batches=[dict(count=1,physicalAuditSeconds=.25)])
    sample = dict(phase="post_full_chunk_generation_before_ticket_release", chunk=COORD,
                  featureGenerationProven=False, savedBiomeColumnCounts={"minecraft:plains":256},
                  waterColumns=3, sourceWaterColumns=2, mudBedWaterColumns=1, shallowMudBedWaterColumns=1,
                  interiorShallowMudBedWaterColumns=1, logBlocksAllHeights=1, oakLogBlocksAllHeights=1,
                  mangroveLogBlocksAllHeights=0, reeds=int(different), lilyPads=0,
                  waterSamples=[dict(position=[-15,-7,514], depthBlocks=1, sourceWater=True,
                                     interiorCardinalWaterNeighbors=True)])
    phase["chunks"][0]["wetlandPhysicalAudit"] = sample
    receipt["wetlandPhysicalAudit"] = dict(status="passed", requestedFullChunkCount=1, measuredFullChunkCount=1,
        chunks=[sample], phase="per-chunk post-FULL generation before ticket release", featureGenerationProven=False)
    receipt["wetlandSpatialAudit"] = dict(status="passed", samples=262144, windows=4, sideBlocks=1024,
        stepBlocks=4, seed=123, file=C.WETLAND_CSV, csvSha256=sha256(data).hexdigest(),
        sites=[dict(name=k, center=v, fixedComparisonSite=True) for k,v in centers.items()])
    put(path/"receipt.json", receipt)
    summary = path/C.WETLAND_SUMMARY
    summary.parent.mkdir(exist_ok=True)
    manifest = path/"input-manifest.json"
    info = dict(seed=123, scale=1, sites=measured, csvSha256=sha256(data).hexdigest(), baseline=None,
                tdArtifact=C.read(manifest)["terrain_diffusion_artifact"],inputManifestSha256=record(manifest)["sha256"])
    windows = {name:dict(sampleCount=65536,gridStepBlocks=4,extentBlocks=dict(x=[x-512,x+512],z=[z-512,z+512]))
               for name,(x,z) in centers.items()}
    put(summary, dict(provenance=info, windows=windows))
    launch = C.read(path/"launch-result.json")
    launch.update(receipt=receipt,wetland_analysis=dict(status="measured",summary=C.WETLAND_SUMMARY,
                  summarySha256=record(summary)["sha256"]))
    put(path/"launch-result.json", launch)


def tiny_grid():
    validate = C.validate_wetland_csv
    return patch.object(C, "validate_wetland_csv", lambda raw, sites:validate(raw, sites, grid=2))


class CompareTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(dir=C.ROOT/"build")
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.a, self.b = root/"a", root/"b"
        with patch("zipfile.time.time", return_value=1735500000):
            fixture(self.a)
            fixture(self.b, True)
        patcher = patch.object(C, "STREAMS_SHA", sha256(b"pre218").hexdigest())
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_installed_addon_requires_verified_inventory_and_jar(self):
        manifest = self.b / "input-manifest.json"
        m = C.read(manifest)
        filename = "rpg-terrain-0.1.0.jar"
        (self.b / "mods/addon.jar").rename(self.b / "mods" / filename)
        m.pop("terrain_addon")
        key = "mods/" + filename
        m["files"][key] = m["files"].pop("mods/addon.jar")
        m["source_files"][key] = dict(m["files"][key])
        put(manifest, m)
        result = C.compare(self.a, self.b)
        self.assertEqual(result["status"], "identical", result["errors"])
        self.assertTrue(result["allowed_changes"]["terrain_addon"][1]["installed"])
        m["source_files"][key]["sha256"] = "f" * 64
        put(manifest, m)
        self.assertEqual(C.compare(self.a, self.b)["status"], "invalid")
        m["source_files"][key] = dict(m["files"][key])
        put(manifest, m)
        (self.b / key).write_bytes(b"unverified")
        self.assertEqual(C.compare(self.a, self.b)["status"], "invalid")

    def test_prep_requires_unchanged_terrain_and_correct_mod_id(self):
        base = "mods/rpg-terrain-0.1.0.jar"
        prep = "mods/rpg-prep-0.1.0.jar"
        for path in (self.a, self.b):
            m = C.read(path/"input-manifest.json")
            (path/base).write_bytes((self.b/"mods/addon.jar").read_bytes())
            m["source_files"][base] = m["files"][base] = record(path/base)
            m["active_mod_jars"] += 1
            m["expected_active_mod_jars"] += 1
            if path == self.b:
                (path/"mods/addon.jar").rename(path/prep)
                del m["files"]["mods/addon.jar"]
                with ZipFile(path/prep, "w") as z:
                    z.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="rpgprep"\n')
                m["files"][prep] = record(path/prep)
                m["terrain_addon"] = dict(filename=Path(prep).name, **record(path/prep))
            put(path/"input-manifest.json", m)
        report = C.compare(self.a, self.b)
        self.assertEqual(report["status"], "identical", report["errors"])
        self.assertIn("inference_prep", report["allowed_changes"])
        m = C.read(self.b/"input-manifest.json")
        (self.b/prep).write_bytes((self.b/base).read_bytes())
        m["files"][prep] = record(self.b/prep)
        m["terrain_addon"].update(record(self.b/prep))
        put(self.b/"input-manifest.json", m)
        self.assertEqual(C.compare(self.a, self.b)["status"], "invalid")

    def test_palette_order_and_a_b_and_a_a(self):
        save_chunk(self.b, reverse=True)
        report = C.compare(self.a, self.b)
        self.assertEqual(report["status"], "identical", report)
        self.assertEqual(report["total"]["difference_seconds"], -1)
        self.assertEqual(set(report["allowed_changes"]), {"terrain_addon", "verifyColumns"})
        self.assertEqual(report["saved"]["totals"]["blocks"], 4096)
        self.assertEqual(report["saved"]["totals"]["biome_cells"], 64)
        self.assertEqual(C.compare(self.a, self.a)["status"], "identical")

    def test_properties_biomes_structures(self):
        save_chunk(self.b, level="2", biome="river", box=6)
        report = C.compare(self.a, self.b)
        self.assertEqual(report["status"], "different", report)
        totals = report["saved"]["totals"]
        self.assertEqual(totals["changed_blocks"], 1)
        self.assertEqual(totals["changed_biome_cells"], 64)
        self.assertEqual(totals["changed_structure_chunks"], 1)
        self.assertEqual(totals["changed_water_states"], 1)
        self.assertEqual(totals["changed_water_occupancy"], 0)
        pos = report["saved"]["examples"][0]
        self.assertEqual([pos[k] for k in "xyz"], [-16,-16,512])

    def test_save_error_and_bad_receipt(self):
        log = self.b / "logs/latest.log"
        with log.open("a", encoding="utf8") as f:
            f.write("ERROR Failed to save chunk 1,2\n")
        result = C.compare(self.a, self.b)
        self.assertEqual(result["status"], "incomplete")
        self.assertTrue(result["streams"]["after"]["save_warnings"])
        receipt = C.read(self.b/"receipt.json")
        receipt["phases"][0]["chunks"][0]["structures"] = ["minecraft:monument"]
        put(self.b/"receipt.json", receipt)
        launch = C.read(self.b/"launch-result.json")
        put(self.b/"launch-result.json", {**launch,"receipt":receipt})
        self.assertIn("fingerprint", C.compare(self.a,self.b)["errors"][0])

    def test_water_block_ids_and_properties(self):
        for flow in range(5):
            self.assertTrue(C.wet(f"streamsreflowing:stream[flow={flow},level=0]"))
        for state in ("streamsreflowing:stream", "minecraft:kelp", "minecraft:kelp_plant",
                      "minecraft:seagrass", "minecraft:tall_seagrass[half=upper]", "minecraft:bubble_column",
                      "minecraft:oak_slab[type=bottom,waterlogged=true]"):
            self.assertTrue(C.wet(state), state)
        for state in ("streamsreflowing:water_decoration", "streamsreflowing:flowing_stream", "other:stream",
                      "minecraft:water_cauldron", "other:test[notwaterlogged=true]", "other:test[waterlogged=trueish]",
                      "minecraft:oak_slab[type=bottom,waterlogged=false]"):
            self.assertFalse(C.wet(state), state)

    def test_stream_water_replacement_retains_block_differences(self):
        save_chunk(self.a, water_at=(0,1,256), water_id="streamsreflowing:stream")
        save_chunk(self.b, water_at=(0,1,256))
        result = C.compare(self.a,self.b)
        self.assertEqual(result["status"], "different")
        counts = dict(water_before=3, water_after=3, water_columns_before=2, water_columns_after=2,
                      changed_water_surface_columns=0, changed_water_occupancy=0, changed_water_states=3,
                      changed_blocks=3)
        for row in (result["saved"]["totals"], result["saved"]["chunks"][0]):
            self.assertEqual({k:row[k] for k in counts},counts)

    def test_highest_water_counts_only_shared_wet_columns(self):
        save_chunk(self.a, water_at=(0,256,1,2,258,3,259))
        save_chunk(self.b, water_at=(0,2,258,259,4,5), level="1")
        result = C.compare(self.a,self.b)
        counts = {"water_columns_before":4, "water_columns_after":5,
                  "water_columns_added":2, "water_columns_removed":1, "changed_water_surface_columns":1}
        for row in (result["saved"]["totals"], result["saved"]["chunks"][0]):
            self.assertEqual({k:row[k] for k in counts},counts)
        for path in (self.a,self.b):
            save_chunk(path,water_at=range(4096))
        full = C.compare(self.a,self.b)["saved"]["totals"]
        self.assertEqual(full["water_columns_before"],256)
        self.assertEqual(full["changed_water_surface_columns"],0)

    def test_non_leaf_heights_are_not_surface_or_block_counts(self):
        save_chunk(self.b, ground=1)
        result = C.compare(self.a, self.b)
        self.assertEqual(result["status"],"different")
        self.assertEqual(result["saved"]["totals"]["changed_blocks"],0)
        self.assertEqual(result["saved"]["heightmaps"]["MOTION_BLOCKING_NO_LEAVES"]["changed"],1)

    def test_non_full_and_unsupported(self):
        for kwargs in (dict(status="light"), dict(codec=4)):
            save_chunk(self.b, **kwargs)
            report = C.compare(self.a, self.b)
            self.assertEqual(report["status"], "incomplete", report)
            self.assertTrue(report["saved"]["unreadable"])
        (self.b/C.WORLD/"region/r.-1.1.mca").unlink()
        self.assertEqual(C.compare(self.a,self.b)["status"], "incomplete")

    def test_bad_run_and_inputs(self):
        for filename, changes in [
            ("process", dict(prefetch=4)), ("process", dict(heap_max_mib=8192)),
            ("process", dict(instance_properties=[C.VERIFY, "other=true"])),
            ("launch-result", dict(source_world_metadata_unchanged=False)),
            ("launch-result", dict(timed_out=True)), ("launch-result",dict(passed=False)),
            ("input-manifest", dict(streams_cache={"enabled":True})),
            ("input-manifest", dict(seed=4)), ("input-manifest", dict(fresh_level_dat_sha256="0"*64))]:
            path = self.b / (filename+".json")
            original = C.read(path)
            put(path, {**original, **changes})
            self.assertEqual(C.compare(self.a, self.b)["status"], "invalid", changes)
            put(path, original)
        (self.b/"mods/addon.jar").write_bytes(b"changed")
        self.assertEqual(C.compare(self.a,self.b)["status"], "invalid")

    def test_streams_hashes_and_telemetry(self):
        process = self.b / "process.json"
        put(process, {**C.read(process), "request_telemetry":True, "instance_properties":[]})
        result = C.compare(self.a, self.b)
        self.assertEqual(result["status"], "identical", result)
        self.assertFalse(result["formal_timing_eligible"])
        self.assertEqual(result["timing_scope"], "diagnostic_only")
        self.assertEqual(result["streams"]["before"]["plan_seconds"], {"-2,0":[38.51]})
        log = self.b / "logs/latest.log"
        text = log.read_text(encoding="utf8")
        log.write_text(text + text.replace("cx=-2", "cx=3"), encoding="utf8")
        result = C.compare(self.a, self.b)
        self.assertEqual(result["streams"]["only_after"], ["3,0"])
        self.assertEqual(result["streams"]["status"], "common_only")
        self.assertEqual(result["terrain_status"], "identical")
        log.write_text(text.replace("shape=cb", "shape=0a"), encoding="utf8")
        result = C.compare(self.a, self.b)
        self.assertEqual(result["status"], "different")
        self.assertEqual(result["streams"]["mismatches"][0]["fields"], ["shape"])
        log.write_text(text + text.replace("segs=0", "segs=1"), encoding="utf8")
        self.assertEqual(C.compare(self.a, self.b)["streams"]["after"]["conflicts"], ["-2,0"])
        log.unlink()
        self.assertEqual(C.compare(self.a,self.b)["status"], "incomplete")

    def test_archived_inputs_and_formal_timing(self):
        path = self.b
        process = path / "process.json"
        put(process, {**C.read(process), "instance_properties":[]})
        with patch.object(C, "ROOT", self.a.parent):
            staged = path/"mods/addon.jar"
            info = record(staged)
            store = C.ROOT/"build/probe-inputs/runtime-objects"
            store.mkdir(parents=True)
            staged.rename(store/info["sha256"])
            put(path/"archived-model-inputs.json", dict(fixture="b",
                files=[dict(path="mods/addon.jar", pool="runtime-objects", **info)]))
            report = C.compare(self.a, self.b)
            self.assertEqual(report["status"], "identical", report)
            self.assertTrue(report["formal_timing_eligible"])
            self.assertFalse(staged.exists())

    def test_export_archive_and_recheck(self):
        world = self.a/C.WORLD
        untargeted = world / "region/r.1.2.mca"
        untargeted.write_bytes(b"not requested")
        snapshot = {p: p.read_bytes() for p in world.rglob("*") if p.is_file()}
        with patch.object(C, "WORK", self.a.parent), redirect_stdout(io.StringIO()):
            self.assertEqual(C.main(["--export-saved", "a"]), 0)
            self.assertEqual(C.main(["--export-saved", "a"]), 2)
        self.assertEqual(snapshot, {p: p.read_bytes() for p in world.rglob("*") if p.is_file()})
        with ZipFile(self.a/C.ARCHIVE) as z:
            self.assertEqual(set(z.namelist()), {"level.dat","manifest.json","chunks/c.-1.32.nbt"})
            self.assertEqual(z.read("chunks/c.-1.32.nbt"), chunk())
            self.assertEqual(z.read("level.dat"), snapshot[world/"level.dat"])
        with ZipFile(self.a/C.RIVER_ARCHIVE) as z:
            self.assertEqual(set(z.namelist()), {"manifest.json", SRN})
            self.assertEqual(z.read(SRN), snapshot[world/SRN])
        self.assertFalse((self.b / C.ARCHIVE).exists())
        save_chunk(self.a, level="3")
        self.assertEqual(C.compare(self.a,self.b)["status"], "different")
        world.rename(self.a/"held-copy")
        result = C.compare(self.a,self.b)
        self.assertEqual(result["status"], "identical", result)
        self.assertEqual(result["runs"][0]["saved_source"]["kind"], "archive")
        process = self.a/"process.json"
        backup = process.read_bytes()
        put(process, {**C.read(process), "pid":1234})
        self.assertIn("archive and run records differ", C.compare(self.a,self.b)["errors"][0])
        process.write_bytes(backup)
        archive = self.a/C.ARCHIVE
        archive.write_bytes(archive.read_bytes()[:-2])
        self.assertIn("SHA-256 mismatch", C.compare(self.a,self.b)["errors"][0])

    def test_network_rounded_xz_preserves_raw_differences(self):
        for start, end, rounded in ((3.,3.49,0), (3.,3.5,1), (-3.,-3.5,0), (-3.,-3.51,1)):
            river(self.a,x=start)
            river(self.b,x=end)
            result = C.compare(self.a,self.b)
            self.assertEqual(result["status"], "different")
            networks = result["saved_networks"]
            for counts in (networks["totals"], networks["files"][0]["counts"]):
                self.assertEqual(counts["changed_xz"], 1)
                self.assertEqual(counts["changed_rounded_xz"], rounded)

    def test_network_precision_and_coverage(self):
        for before, after, category in [(4.2,4.200000000000001,"grade"), (1.4,1.4000000000000001,"half_width")]:
            self.assertNotEqual(before, after)
            river(self.b, **{"grade" if category=="grade" else "width":after})
            result = C.compare(self.a,self.b)
            self.assertEqual(result["status"], "different")
            sums = result["saved_networks"]["totals"]
            self.assertEqual(sums["changed_"+category], 1)
            self.assertEqual(sums["changed_rounded_"+category], 0)
        river(self.b,x=1.,grade=4.5,width=1.6,tail=b"tail",count=2)
        result = C.compare(self.a,self.b)
        sums = result["saved_networks"]["totals"]
        for field in ("changed_rounded_grade","changed_rounded_half_width","changed_xz","changed_segments"):
            self.assertEqual(sums[field],1)
        self.assertEqual(sums["segments_after"],2)
        self.assertFalse(result["saved_networks"]["files"][0]["tail_equal"])
        river(self.b,tail=b"detail")
        result = C.compare(self.a,self.b)
        self.assertEqual(result["status"],"different")
        self.assertEqual(result["saved_networks"]["totals"]["changed_segments"],0)
        river(self.b,version=33)
        self.assertEqual(C.compare(self.a,self.b)["status"],"invalid")

    def test_network_archive_missing_or_corrupt(self):
        second = (self.a/C.WORLD/SRN).with_name("r.-3.0.srn")
        second.write_bytes((self.a/C.WORLD/SRN).read_bytes())
        result = C.compare(self.a,self.b)
        self.assertEqual(result["saved_networks"]["status"],"incomplete")
        with patch.object(C,"WORK",self.a.parent):
            export = C.export_saved(self.a)
        self.assertEqual(export["networks"]["files"],2)
        (self.a/C.WORLD).rename(self.a/"held-copy")
        archive = self.a/C.RIVER_ARCHIVE
        archive.write_bytes(archive.read_bytes()[:-1])
        self.assertIn("SHA-256 mismatch", C.compare(self.a,self.b)["errors"][0])

    def test_refuse_incomplete_export(self):
        save_chunk(self.a, status="light")
        with patch.object(C, "WORK", self.a.parent), redirect_stdout(io.StringIO()):
            self.assertEqual(C.main(["--export-saved","a"]), 2)
        self.assertFalse((self.a/C.ARCHIVE).exists())
        self.assertFalse((self.a/C.CHECKSUM).exists())

    def test_wetland_strict_mode_and_archive(self):
        self.assertEqual(C.compare(self.a,self.b,True)["status"], "invalid")
        wetland_fixture(self.a)
        self.assertIn("row count",C.compare(self.a,self.b)["errors"][0])
        with tiny_grid(), patch.object(C,"WORK",self.a.parent), redirect_stdout(io.StringIO()):
            self.assertEqual(C.compare(self.a,self.b)["status"],"invalid")
            wetland_fixture(self.b)
            result = C.compare(self.a,self.b,True)
            self.assertEqual(result["status"],"identical",result)
            self.assertFalse(result["formal_timing_eligible"])
            self.assertEqual(result["timing_scope"],"diagnostic_only")
            self.assertEqual(C.main(["--wetland-spatial-audit","--export-saved","a"]),0)
            target = self.a/"standby"
            (self.a/C.WORLD).rename(target)
            for k in C.WETLAND_FILES:
                (self.a/k).rename(target/Path(k).name)
            out = self.a.parent/"compare-wetland.json"
            self.assertEqual(C.main(["a","b","--wetland-spatial-audit","--out",str(out)]),0)
            self.assertFalse(C.read(out)["formal_timing_eligible"])
            wetland_fixture(self.b, True)
            result = C.compare(self.a,self.b)
            self.assertEqual(result["status"],"different")
            self.assertFalse(result["wetland"]["csv_bytes_equal"])
            self.assertEqual(result["wetland"]["physical_changed_chunks"],[tuple(COORD)])

    def test_wetland_invalid_proof(self):
        wetland_fixture(self.a)
        wetland_fixture(self.b)
        def check(mutator):
            receipt = C.read(self.b/"receipt.json")
            launch = C.read(self.b/"launch-result.json")
            mutator(receipt)
            put(self.b/"receipt.json",receipt)
            put(self.b/"launch-result.json",{**launch,"receipt":receipt})
            result = C.compare(self.a,self.b)
            self.assertEqual(result["status"],"invalid",result)
            self.assertFalse(result["formal_timing_eligible"])
            wetland_fixture(self.b)
        with tiny_grid():
            check(lambda r:r.update(timingIsolated=True))
            check(lambda r:r["wetlandSpatialAudit"].update(samples=262143))
            check(lambda r:r["wetlandSpatialAudit"].update(seed=124))
            check(lambda r:r["wetlandSpatialAudit"]["sites"][0].update(center=[1,1]))
            check(lambda r:r["wetlandPhysicalAudit"].update(measuredFullChunkCount=0))
            check(lambda r:r["phases"][0]["chunks"][0].pop("wetlandPhysicalAudit"))
            check(lambda r:r["phases"][0].update(wetlandPhysicalAuditSeconds=0))
            for name in C.WETLAND_FILES:
                file = self.b/name
                file.write_bytes(file.read_bytes()+b" ")
                self.assertEqual(C.compare(self.a,self.b)["status"],"invalid")
                wetland_fixture(self.b)

    def test_cli(self):
        out = self.a.parent/"summary.json"
        with patch.object(C,"WORK",self.a.parent), redirect_stdout(io.StringIO()):
            self.assertEqual(C.main(["a","b","--out",str(out)]), 0)
        self.assertEqual(C.read(out)["status"], "identical")


if __name__ == "__main__":
    unittest.main()
