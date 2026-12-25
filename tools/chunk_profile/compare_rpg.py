"""Read-only comparison of two isolated 1.21.1 RPG chunk-profile runs."""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from datetime import datetime
import gzip
import hashlib
import io
import json
import math
from pathlib import Path
import re
import runpy
import struct
import sys
import tomllib
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "build/chunk-profile"
SAVED = runpy.run_path(str(ROOT / "tools/ecology/map_saved.py"))
nbt_fields, packed_values = SAVED["nbt_fields"], SAVED["packed_values"]
STREAMS = "StreamsReflowing-1.21.1-neoforge-3.0.0-pre218.jar"
STREAMS_SHA = "d021190b5fc6375aaf17f8b5270a62a70ef914dd0a8335b13719d597898b37db"
LANE = "rpg-lane-0.1.0.jar"
LANE_SOURCE = dict(sha256="395639d874036e71262abb6cb8ab8d86eb6fdee621d18d8bb2304078062d6e82", bytes=326100)
VERIFY = "rpgterrain.verifyColumns=true"
WETLAND_CSV = "wetland-spatial.csv"
WETLAND_SUMMARY = "wetland-analysis/summary.json"
WETLAND_FILES = (WETLAND_CSV, WETLAND_SUMMARY)
WETLAND_NAMES = ("reed", "mangrove", "freshwater", "riparian")
WETLAND_HEADER = (b"window,x,z,biomeId,elevation,wetness,marineInfluence,treeCover,temperature,moisture,"
                  b"slope,reedWeight,swampWeight,mangroveWeight,riparianWeight")
WORLD = "saves/chunk-profile/"
HEX = re.compile("[0-9a-f]{64}")
ERRORS = (ValueError, KeyError, TypeError, IndexError, OSError, OverflowError,
          struct.error, zlib.error, EOFError, zipfile.BadZipFile)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, allow_nan=False,
                                     separators=(",", ":")).encode()).hexdigest()


def jar_index(path):
    """Resolve only staged or archived copies, never fall back to the live instance."""
    jars = {p.name: (p, None) for p in (path / "mods").glob("*.jar")}
    archive = path / "archived-model-inputs.json"
    if archive.is_file():
        record = read(archive)
        require(record["fixture"] == path.relative_to(ROOT).as_posix(), "wrong archive fixture")
        for row in record["files"]:
            name = row["path"]
            if not name.startswith("mods/") or not name.lower().endswith(".jar"):
                continue
            sha = row["sha256"]
            require(row["pool"] == "runtime-objects" and HEX.fullmatch(sha), "invalid archived JAR")
            key = Path(name).name
            require(key not in jars, f"duplicate JAR {key}")
            jars[key] = (ROOT / "build/probe-inputs/runtime-objects" / sha, sha)
    return jars


def jar(jars, name, sha):
    path, _ = jars[name]
    require(hashlib.sha256(path.read_bytes()).hexdigest() == sha, f"JAR hash mismatch {name}")
    return path


ARCHIVE = "rpg-saved-chunks.zip"
CHECKSUM = ARCHIVE + ".sha256"
RIVER_ARCHIVE = "rpg-saved-networks.zip"
RIVER_SCHEMA = "rpg-saved-networks-pre218-1"
HEADER = struct.Struct(">4siqi")
EDGE = struct.Struct(">10d")
RECORDS = ("input-manifest.json", "process.json", "receipt.json", "launch-result.json")


def chunk_name(coord):
    return f"chunks/c.{coord[0]}.{coord[1]}.nbt"


def provenance(path):
    return {name: hashlib.sha256((path / name).read_bytes()).hexdigest() for name in RECORDS}


def verify_archive(path, data, expected, schema="rpg-saved-chunks-1"):
    require(HEX.fullmatch(expected) and hashlib.sha256(data).hexdigest() == expected,
            f"{schema} archive SHA-256 mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        record = json.loads(archive.read("manifest.json"))
        require(record["schema"] == schema and record["run"] == path.name
                and record["records"] == provenance(path), "archive and run records differ")
        names = record["sha256"]
        require(sorted(archive.namelist()) == sorted(["manifest.json", *names]), "archive entry set differs")
        result = {}
        for name, sha in names.items():
            raw = archive.read(name)
            require(hashlib.sha256(raw).hexdigest() == sha, f"archive entry SHA-256 mismatch {name}")
            result[name] = raw
    return result


def save_zip(path, filename, schema, entries):
    buffer = io.BytesIO()
    hashes = {k: hashlib.sha256(v).hexdigest() for k, v in entries.items()}
    record = dict(schema=schema, run=path.name, records=provenance(path), sha256=hashes)
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, raw in entries.items():
            archive.writestr(name, raw)
        archive.writestr("manifest.json", json.dumps(record, sort_keys=True))
    data = buffer.getvalue()
    checksum = hashlib.sha256(data).hexdigest()
    target, sidecar = path / filename, path / (filename + ".sha256")
    with target.open("xb") as out:
        out.write(data)
    restored = verify_archive(path, target.read_bytes(), checksum, schema)
    require(restored == entries, "archive did not preserve original bytes")
    with sidecar.open("x", encoding="ascii") as out:
        out.write(checksum+"\n")
    require(sidecar.read_text(encoding="ascii").strip() == checksum, "checksum write failure")
    return dict(file=filename, checksum_file=sidecar.name, sha256=checksum, bytes=len(data))


def srn_header(raw):
    magic, version, fingerprint, n = HEADER.unpack_from(raw)
    end = HEADER.size + n * EDGE.size
    require(magic == b"SRN1" and version == 36 and n >= 0 and end+4 <= len(raw),
            "invalid Streams 3.0.0-pre218 SRN1 file")
    count, = struct.unpack_from(">i", raw, end)
    pos = end + 4
    require(0 <= count <= (len(raw)-pos)//32, "invalid SRN lake count")
    for _ in range(count):
        _, _, grid, _, _, nx, nz, words = struct.unpack_from(">8i", raw, pos)
        pos += 32 + words*8
        require(min(nx,nz,grid) > 0 and words == (nx*nz+63)//64 and pos <= len(raw),
                "invalid SRN lake mask")
    for edge in EDGE.iter_unpack(memoryview(raw)[HEADER.size:end]):
        require(all(map(math.isfinite, edge)) and 0 <= min(edge[3],edge[7]) <= max(edge[3],edge[7]) <= 1024,
                "invalid SRN segment")
    return dict(segments=n, lakes=count, fingerprint=f"{fingerprint & ((1<<64)-1):016x}",
                sha256=hashlib.sha256(raw).hexdigest())


class SavedInputs:
    """A present world always wins. Do not patch holes with archived chunks."""
    def __init__(self, path):
        self.world = path / WORLD
        self.entries = None
        self.description = {"kind": "world"}
        self.networks = {f.relative_to(self.world).as_posix(): f.read_bytes()
                         for f in sorted((self.world / "streamsreflowing").rglob("*.srn"))}
        if not self.world.exists():
            checksum = (path / CHECKSUM).read_text(encoding="ascii").strip()
            self.entries = verify_archive(path, (path / ARCHIVE).read_bytes(), checksum)
            self.description = {"kind": "archive", "file": ARCHIVE, "sha256": checksum}
            river_sha = (path / (RIVER_ARCHIVE + ".sha256")).read_text(encoding="ascii").strip()
            self.networks = verify_archive(path, (path / RIVER_ARCHIVE).read_bytes(), river_sha, RIVER_SCHEMA)
            self.description.update(network_file=RIVER_ARCHIVE, network_sha256=river_sha)
        require(self.networks and all(k.startswith("streamsreflowing/") and k.endswith(".srn")
                                      for k in self.networks), "missing saved SRN files")
        self.graph_info = {k: srn_header(raw) for k, raw in self.networks.items()}
        self.level = ((self.world / "level.dat").read_bytes() if self.entries is None
                      else self.entries["level.dat"])

    def validate(self, coords, wetland):
        extras = WETLAND_FILES if wetland else ()
        if self.entries is not None:
            expected = {"level.dat", *map(chunk_name, coords), *extras}
            require(set(self.entries) == expected, "archived request set differs")
        self.evidence = {}
        for name in extras:
            file = self.world.parent.parent / name
            if self.entries is None:
                self.evidence[name] = file.read_bytes()
            else:
                self.evidence[name] = self.entries[name]
                if file.exists():
                    require(file.read_bytes() == self.entries[name], f"archived wetland file differs {name}")

    def chunk(self, coord):
        return raw_chunk(self.world, *coord) if self.entries is None else self.entries[chunk_name(coord)]


def export_saved(path, require_wetland=False):
    require(path.parent == WORK.resolve() and (path / WORLD).is_dir(), "original trial world required")
    for name in (ARCHIVE, RIVER_ARCHIVE):
        require(not (path / name).exists() and not (path / (name + ".sha256")).exists(), "archive already exists")
    _, proof, _, coords, source = load_run(path, require_wetland)
    require(proof["save_flushed"] is not False, "failed save")
    chunks = {"level.dat": source.level, **source.evidence}
    for coord in coords:
        raw = source.chunk(coord)
        decode_saved(raw, coord, proof["min_y"], proof["height"])
        chunks[chunk_name(coord)] = raw
    summary = save_zip(path, ARCHIVE, "rpg-saved-chunks-1", chunks)
    graphs = save_zip(path, RIVER_ARCHIVE, RIVER_SCHEMA, source.networks)
    graphs.update(files=len(source.networks), segments=sum(x["segments"] for x in source.graph_info.values()))
    return dict(status="verified", run=path.name, chunks=len(coords), networks=graphs,
                wetland_files=sorted(source.evidence), formal_timing_eligible=False, **summary)


def lane_replacement(m):
    """Validate the original installed file separately from its clone-only replacement."""
    addon = m.get("terrain_addon") or {}
    if "replaces_installed" not in addon:
        return False
    key = "mods/" + LANE
    setup = m["streams_setup"]
    active = {k: v for k, v in m["files"].items() if k.startswith("mods/")}
    require(addon["filename"] == LANE and addon["replaces_installed"] == m["source_files"][key] == LANE_SOURCE
            and setup["kind"] == "new-world-pre218" and setup["artifact"]["sha256"] == STREAMS_SHA
            and active["mods/" + STREAMS]["sha256"] == STREAMS_SHA
            and not m["streams_ablation"]["enabled"] and not m["streams_cache"]["enabled"]
            and "mods/rpg-terrain-0.1.0.jar" in active and "mods/rpg-prep-0.1.0.jar" not in active
            and active == {**m["source_files"], key: dict(sha256=addon["sha256"], bytes=addon["bytes"])},
            "Unexpected installed lane replacement")
    return True


def settings(path, manifest, process, source):
    """run.py verifies the complete staged file map before launch. Config and saves can then change."""
    m, p = dict(manifest), dict(process)
    require(m["complete"] is True and p["restart"] is False, "not an initial complete fixture")
    require(type(m["seed"]) is int and type(m["scale"]) is int and m["scale"] > 0, "seed or scale")
    require(m["versions"]["net.minecraft"] == "1.21.1" and m["versions"]["net.neoforged"], "wrong loader")
    require(m["streams_cache"] == p["copied_streams_cache"] == {"enabled": False}
            and "Streams graphs" in m["excluded_world_data"], "fresh Streams cache required")
    setup = m["streams_setup"]
    streams = setup["artifact"]
    require(setup["kind"] == "new-world-pre218" and streams["source_filename"] == STREAMS
            and streams["sha256"] == STREAMS_SHA and streams["mod_id"] == "streamsreflowing"
            and not m["streams_ablation"]["enabled"], "not the installed Streams 3.0.0-pre218")
    files = m["files"] = dict(m["files"])
    markers = {"data/terrain_diffusion_natural_rivers.dat", "data/terrain_diffusion_streams_exact_v1.txt"}
    require(set(setup["excluded_metadata"]) == markers and not any(WORLD + key in files for key in markers)
            and not any(k.startswith(WORLD + "streamsreflowing/") for k in files), "initial river data")
    for name, info in files.items():
        require(HEX.fullmatch(info["sha256"]) and info["bytes"] >= 0, f"invalid input hash {name}")
    require(all(HEX.fullmatch(h) for h in m["source_world_metadata_sha256"].values())
            and m["source_world_metadata_sha256"]["level.dat"] == files[WORLD+"level.dat"]["sha256"]
            and HEX.fullmatch(m["fresh_level_dat_sha256"]), "invalid world hashes")
    overrides = m["input_overrides"]
    require(all(k in files and not k.startswith("mods/") and HEX.fullmatch(v)
                for k, v in overrides.items()), "invalid input overrides")
    jars = jar_index(path)
    mods = {k[5:]: v for k, v in files.items() if k.startswith("mods/") and k.lower().endswith(".jar")}
    count = len(mods)
    require(count == m["active_mod_jars"] == m["expected_active_mod_jars"], "unexpected mod count")
    extra = set(jars) - set(mods)
    require(len(extra) == 1 and set(mods) <= set(jars), "unexpected staged JAR set")
    diagnostic = extra.pop()
    require(diagnostic.startswith("chunk-profile-") and HEX.fullmatch(p["diagnostic_sha256"]), "diagnostic JAR")
    jar(jars, diagnostic, p["diagnostic_sha256"])
    for name, info in mods.items():
        _, archived = jars[name]
        require(not archived or archived == info["sha256"], f"archived mod hash differs {name}")
    replacement = lane_replacement(m)
    addon = m.pop("terrain_addon", None)
    # A normal run can now include the previously tested add-on in the
    # installed set. Verify its membership, bytes and mod ID before allowing
    # exactly this single difference in otherwise comparable measurements.
    installed = "rpg-terrain-0.1.0.jar"
    prep = None
    extensions = {"rpg-prep-0.1.0.jar": "rpgprep", "rpg-lane-0.1.0.jar": "rpglane"}
    selected = set(extensions) & mods.keys()
    require(len(selected) <= 1, "multiple inference extensions")
    if selected:
        extension, = selected
        require(installed in mods and "mods/" + installed in m["source_files"], "missing RPG Terrain")
        key = "mods/" + extension
        if replacement:
            m["source_files"] = dict(m["source_files"])
            m["source_files"].pop(key)
            prep, addon = addon, None
        elif key in m["source_files"]:
            m["source_files"] = dict(m["source_files"])
            require(m["source_files"].pop(key) == mods[extension], "installed inference extension changed")
            prep = dict(filename=extension, installed=True, **mods[extension])
        else:
            require(addon and addon["filename"] == extension and
                    mods[extension] == {"sha256": addon["sha256"], "bytes": addon["bytes"]}, "wrong inference extension")
            prep, addon = addon, None
        with zipfile.ZipFile(jar(jars, extension, prep["sha256"])) as z:
            meta = tomllib.loads(z.read("META-INF/neoforge.mods.toml").decode())
            require([entry["modId"] for entry in meta["mods"]] == [extensions[extension]], "wrong inference extension ID")
        del files[key], mods[extension]
    if installed in mods and "mods/" + installed in m["source_files"]:
        require(addon is None, "multiple terrain add-ons")
        m["source_files"] = dict(m["source_files"])
        require(m["source_files"].pop("mods/" + installed) == mods[installed], "installed add-on changed")
        addon = dict(filename=installed, installed=True, **mods[installed])
    if addon is not None:
        name = addon["filename"]
        require(mods[name] == {"sha256": addon["sha256"], "bytes": addon["bytes"]}
                and "mods/" + name not in m["source_files"], "add-on is not an extra JAR")
        with zipfile.ZipFile(jar(jars, name, addon["sha256"])) as z:
            meta = tomllib.loads(z.read("META-INF/neoforge.mods.toml").decode())
            require([entry["modId"] for entry in meta["mods"]] == ["rpgterrain"], "wrong add-on mod ID")
        del files["mods/" + name], mods[name]
        m["active_mod_jars"] = m["expected_active_mod_jars"] = len(mods)
    require({"mods/" + k: v for k, v in mods.items()} == m["source_files"], "non-add-on mod change")
    require(mods[STREAMS]["sha256"] == STREAMS_SHA, "Streams input mismatch")
    jar(jars, STREAMS, STREAMS_SHA)
    td = m["terrain_diffusion_artifact"]
    require(td["kind"] == "installed" and mods[td["source_filename"]]["sha256"] == td["sha256"],
            "not installed Terrain Diffusion")
    dimension = f"terrain_diffusion_scale_{m['scale']}"
    with zipfile.ZipFile(jar(jars, td["source_filename"], td["sha256"])) as z:
        dimension_type = json.loads(z.read(f"data/terrain-diffusion-mc/dimension_type/{dimension}.json"))
    y0, height = dimension_type["min_y"], dimension_type["height"]
    require(y0 % 16 == height % 16 == 0 and 0 < height <= 4096, "unsupported height")
    level = nbt_fields(gzip.decompress(source.level))
    gen = ("Data", "WorldGenSettings")
    require(level[gen + ("seed",)][3] == m["seed"] and
            level[gen + ("dimensions", "minecraft:overworld", "type")][3] == "terrain-diffusion-mc:" + dimension,
            "saved seed or dimension differs")
    props = p["instance_properties"]
    verify = VERIFY in props
    require(not verify or (addon and props.count(VERIFY) == 1 and props[-1] == VERIFY),
            "unexpected verifyColumns option")
    if verify:
        p["instance_properties"] = props[:-1]
    telemetry = p.pop("request_telemetry")
    require(type(telemetry) is bool, "missing telemetry mode")
    del p["pid"], p["start_epoch"]
    effective = {k: v["sha256"] for k, v in files.items()}
    effective.update(overrides)
    effective[WORLD + "level.dat"] = m["fresh_level_dat_sha256"]
    evidence = dict(run=path.name, seed=m["seed"], scale=m["scale"], versions=m["versions"],
                    source_world_metadata_unchanged=True, diagnostic_sha256=p["diagnostic_sha256"],
                    streams_version="3.0.0-pre218", streams_sha256=STREAMS_SHA, initial_streams_cache="fresh",
                    source_mods=len(mods), staged_mods=count, source_mods_sha256=digest(m["source_files"]),
                    common_inputs=len(effective), common_inputs_sha256=digest(effective),
                    fresh_level_dat_sha256=m["fresh_level_dat_sha256"], settings_sha256=digest(p),
                    terrain_addon=addon, inference_prep=prep, verifyColumns=verify, request_telemetry=telemetry, min_y=y0, height=height)
    return {"manifest": m, "settings": p}, evidence


def phase_rows(phase, start, index, n, process):
    side = process["side"]
    target = dict(firstChunk=start, side=side, count=side*side, prefetch=process["prefetch"])
    require(phase["status"] == "success" and phase["phaseIndex"] == index and phase["phaseCount"] == n
            and phase["world"] == "chunk-profile"
            and phase["timingIsolated"] is (not process.get("wetland_spatial_audit", False))
            and phase["alreadyLoadedBefore"] == [] and phase["target"] == target, f"phase {index} not fresh")
    when = datetime.fromisoformat(phase["startedUtc"].replace("Z", "+00:00")).timestamp()
    require(when >= process["start_epoch"] - 1, "stale phase receipt")
    require(all(phase[key]["available"] is True for key in ("tdBefore", "tdAfter", "onnxBefore", "onnxAfter")),
            "missing TD or ONNX counters")
    readiness = phase["readiness"]
    require(readiness["settleSecondsRequested"] == process["settle_seconds"]
            and readiness["streamsSettleSecondsRequested"] == process["streams_settle_seconds"],
            "actual idle settings differ from process")
    elapsed = phase["elapsedSeconds"]
    require(math.isfinite(elapsed) and elapsed > 0, "invalid phase duration")
    chunks = phase["chunks"]
    positions = [[start[0]+x, start[1]+z] for x in range(side) for z in range(side)]
    require([row["chunk"] for row in chunks] == positions, "missing, duplicate or reordered FULL chunks")
    fingerprint = hashlib.sha256()
    rows = []
    for row in chunks:
        x, z = row["chunk"]
        y, biome, starts = row["worldSurfaceY"], row["biome"], row["structures"]
        require(row["status"] == "full" and row["center"] == [x*16+8, y, z*16+8]
                and type(y) is int and biome and starts == sorted(starts), "bad FULL sample")
        fingerprint.update(f"[{x}, {z}]|{y}|{biome}|[{', '.join(starts)}]\n".encode())
        rows.append(dict(chunk=[x,z], worldSurfaceY=y, biome=biome, structures=starts))
    require(fingerprint.hexdigest() == phase["terrainStructureFingerprint"], "sample fingerprint mismatch")
    runtime = {key: phase[key] for key in ("availableProcessors", "timingScope", "processCpuScope",
                                           "preloadedTargetPolicy")}
    runtime.update({k: readiness[k] for k in ("idleConfirmationSeconds", "maxSettleSeconds")})
    return dict(target=target, elapsed_seconds=elapsed, samples=rows, fingerprint=fingerprint.hexdigest(),
                runtime=runtime)


def validate_wetland_csv(raw, sites, grid=256):
    """The pinned Java writer emits four z-major regular windows, without CSV quoting."""
    stream = io.BytesIO(raw)
    require(stream.readline().rstrip(b"\r\n") == WETLAND_HEADER, "invalid wetland CSV header")
    for name, (cx, cz) in sites.items():
        window = name.encode("ascii")
        for iz in range(grid):
            z = str(cz - 512 + iz*4).encode()
            for ix in range(grid):
                row = stream.readline().split(b",")
                require(len(row) == 15 and row[:3] == [window, str(cx-512+ix*4).encode(), z],
                        f"wetland CSV coordinates or row count differ in {name}")
                int(row[3])
                require(all(map(math.isfinite, map(float, row[4:]))), "non-finite wetland sample")
    require(not stream.read(1), "extra wetland CSV rows")


def physical_proof(receipt):
    measurements = []
    for phase in receipt["phases"]:
        seconds = phase["wetlandPhysicalAuditSeconds"]
        batches = phase["batches"]
        require(0 < seconds <= phase["elapsedSeconds"] and batches
                and sum(b["count"] for b in batches) == len(phase["chunks"])
                and all(b["physicalAuditSeconds"] > 0 for b in batches)
                and math.isclose(sum(b["physicalAuditSeconds"] for b in batches), seconds, abs_tol=1e-8),
                "incomplete physical phase measurement")
        for row in phase["chunks"]:
            audit = row["wetlandPhysicalAudit"]
            require(audit["phase"] == "post_full_chunk_generation_before_ticket_release"
                    and audit["chunk"] == row["chunk"] and audit["featureGenerationProven"] is False,
                    "physical measurement outside the requested FULL chunk")
            counts = audit["savedBiomeColumnCounts"]
            require(isinstance(counts, dict) and all(type(n) is int and n > 0 for n in counts.values())
                    and sum(counts.values()) == 256, "unmeasured wetland biome columns")
            keys = ("waterColumns", "sourceWaterColumns", "mudBedWaterColumns", "shallowMudBedWaterColumns",
                    "interiorShallowMudBedWaterColumns", "logBlocksAllHeights", "oakLogBlocksAllHeights",
                    "mangroveLogBlocksAllHeights", "lilyPads", "reeds")
            require(all(type(audit[k]) is int and audit[k] >= 0 for k in keys)
                    and audit["sourceWaterColumns"] <= audit["waterColumns"] <= 256
                    and audit["interiorShallowMudBedWaterColumns"] <= audit["shallowMudBedWaterColumns"]
                    <= audit["mudBedWaterColumns"] <= audit["waterColumns"]
                    and audit["oakLogBlocksAllHeights"] + audit["mangroveLogBlocksAllHeights"]
                    <= audit["logBlocksAllHeights"], "invalid physical wetland counts")
            samples = audit["waterSamples"]
            require(len(samples) == min(16, audit["interiorShallowMudBedWaterColumns"]),
                    "missing physical water samples")
            for sample in samples:
                x, y, z = sample["position"]
                require(all(type(v) is int for v in (x,y,z)) and [x//16, z//16] == row["chunk"]
                        and 0 < x % 16 < 15 and 0 < z % 16 < 15
                        and type(sample["sourceWater"]) is bool and 1 <= sample["depthBlocks"] <= 4
                        and sample["interiorCardinalWaterNeighbors"] is True, "invalid physical water sample")
            measurements.append(audit)
    total = receipt["wetlandPhysicalAudit"]
    require(total["status"] == "passed" and total["phase"] == "per-chunk post-FULL generation before ticket release"
            and total["featureGenerationProven"] is False and total["chunks"] == measurements
            and total["requestedFullChunkCount"] == total["measuredFullChunkCount"] == len(measurements) > 0,
            "retained wetland physical evidence differs from per-chunk samples")
    return [digest(a) for a in measurements]


def wetland_proof(path, receipt, launch, process, manifest, evidence):
    audit = receipt["wetlandSpatialAudit"]
    raw, summary = evidence[WETLAND_CSV], evidence[WETLAND_SUMMARY]
    require(audit["status"] == "passed" and audit["seed"] == manifest["seed"]
            and audit["file"] == WETLAND_CSV and audit["csvSha256"] == hashlib.sha256(raw).hexdigest()
            and audit["samples"] == 262144 and audit["windows"] == 4 and audit["sideBlocks"] == 1024
            and audit["stepBlocks"] == 4, "invalid wetland seed, CSV, or grid receipt")
    require([s["name"] for s in audit["sites"]] == list(WETLAND_NAMES), "invalid wetland sites")
    centers = {}
    for site in audit["sites"]:
        center = site["center"]
        require(isinstance(center, list) and len(center) == 2 and all(type(i) is int for i in center)
                and site["fixedComparisonSite"] is (process["wetland_sites"] is not None),
                "invalid wetland site coordinates or source")
        centers[site["name"]] = center
    measured = ";".join(f"{x},{z}" for x,z in centers.values())
    require(process["wetland_sites"] in (None, measured), "wetland sites differ from requested coordinates")
    analysis = launch["wetland_analysis"]
    require(analysis["status"] == "measured" and analysis["summary"] == WETLAND_SUMMARY
            and analysis["summarySha256"] == hashlib.sha256(summary).hexdigest(), "invalid wetland analysis")
    report = json.loads(summary)
    provenance = report["provenance"]
    require(provenance["seed"] == audit["seed"] and provenance["scale"] == manifest["scale"]
            and provenance["sites"] == measured and provenance["csvSha256"] == audit["csvSha256"]
            and provenance["inputManifestSha256"] == hashlib.sha256((path/"input-manifest.json").read_bytes()).hexdigest()
            and provenance["tdArtifact"] == manifest["terrain_diffusion_artifact"]
            and provenance["baseline"] == process["wetland_baseline"]
            and set(report["windows"]) == set(centers), "wetland analysis provenance mismatch")
    for key, (x,z) in centers.items():
        info = report["windows"][key]
        require(info["sampleCount"] == 65536 and info["gridStepBlocks"] == 4
                and info["extentBlocks"] == {"x":[x-512,x+512], "z":[z-512,z+512]},
                f"wrong wetland window geometry {key}")
    physical = physical_proof(receipt)
    validate_wetland_csv(raw, centers)
    return dict(sites=measured, samples=audit["samples"], csv_sha256=audit["csvSha256"],
                summary_sha256=analysis["summarySha256"], physical_chunks=len(physical), physical_hashes=physical)


def load_run(path, require_wetland=False):
    launch = read(path / "launch-result.json")
    receipt = read(path / "receipt.json")
    process = read(path / "process.json")
    wetland = process.get("wetland_spatial_audit", False)
    require(type(wetland) is bool and (wetland or not require_wetland), "wetland audit not requested")
    if not wetland:
        require("wetlandSpatialAudit" not in receipt and "wetlandPhysicalAudit" not in receipt,
                "unexpected wetland receipt")
    require(launch["exit_code"] == 0 and launch["passed"] is True and launch["timed_out"] is False
            and launch["source_world_metadata_unchanged"] is True and receipt["status"] == "success"
            and launch["receipt"] == receipt and receipt["verifyRestart"] is False
            and receipt["timingIsolated"] is (not wetland) and receipt["world"] == "chunk-profile",
            "failed run, changed source metadata, or unverified receipt")
    source = SavedInputs(path)
    manifest = read(path / "input-manifest.json")
    normalized, proof = settings(path, manifest, process, source)
    starts = [list(map(int, pair.split(","))) for pair in process["regions"].split(";")] if process["regions"] else [
        [process["chunk_x"], process["chunk_z"]]]
    require(process["side"] > 0 and starts == receipt["requestedRegions"]
            and len(starts) == len(receipt["phases"]), "requested region mismatch")
    phases = [phase_rows(phase, starts[i], i, len(starts), process) for i, phase in enumerate(receipt["phases"])]
    coords = [tuple(row["chunk"]) for phase in phases for row in phase["samples"]]
    require(len(set(coords)) == len(coords), "overlapping requested chunks")
    normalized["runtime"] = [phase["runtime"] for phase in phases]
    proof["save_flushed"] = receipt.get("saveFlushed")
    proof["receipt_sha256"] = digest(receipt)
    source.validate(coords, wetland)
    if wetland:
        proof["wetland"] = wetland_proof(path, receipt, launch, process, manifest, source.evidence)
        normalized["wetland_sites"] = proof["wetland"]["sites"]
    proof["saved_source"] = source.description
    return normalized, proof, phases, coords, source


def raw_chunk(world, x, z):
    region = world / "region"
    with (region / f"r.{x >> 5}.{z >> 5}.mca").open("rb") as f:
        f.seek(((z & 31)*32 + (x & 31))*4)
        loc = struct.unpack(">I", f.read(4))[0]
        offset, sectors = loc >> 8, loc & 255
        require(offset >= 2 and sectors, "chunk not saved")
        f.seek(offset*4096)
        size, codec = struct.unpack(">IB", f.read(5))
        require(0 < size <= sectors*4096-4, "invalid chunk size")
        if codec & 128:
            require(size == 1, "bad external chunk")
            data = (region / f"c.{x}.{z}.mcc").read_bytes()
            codec &= 127
        else:
            data = f.read(size-1)
            require(len(data) == size-1, "truncated chunk")
    if codec == 1:
        return gzip.decompress(data)
    if codec == 2:
        return zlib.decompress(data)
    if codec == 3:
        return data
    raise ValueError(f"unsupported Anvil compression {codec}")


def decode_section(raw, section):
    names, props, biomes = {}, defaultdict(dict), {}
    for key, (_, _, _, val) in section.items():
        if key[:2] == ("block_states", "palette"):
            if len(key) == 4 and key[3] == "Name":
                names[int(key[2])] = val
            if len(key) == 5 and key[3] == "Properties":
                props[int(key[2])][key[4]] = val
        elif key[:2] == ("biomes", "palette") and len(key) == 3:
            biomes[int(key[2])] = val
    require(names and biomes and props.keys() <= names.keys(), "missing palette")
    blocks = []
    for i in range(len(names)):
        suffix = ",".join(f"{k}={v}" for k, v in sorted(props[i].items()))
        blocks.append(names[i] + ("[" + suffix + "]" if suffix else ""))
    ids = packed_values(raw, section.get(("block_states", "data")), len(blocks), 4096, 4)
    cells = packed_values(raw, section.get(("biomes", "data")), len(biomes), 64, 1)
    return [blocks[i] for i in ids], [biomes[i] for i in cells]


def structures(raw, fields):
    starts = {}
    refs = {}
    require(("structures", "starts") in fields, "missing structure starts")
    for key, (kind, start, end, value) in fields.items():
        if key[:2] == ("structures", "starts") and len(key) == 4 and key[3] == "id" and value != "INVALID":
            prefix = key[:3]
            pos = [fields[prefix + (k,)][3] for k in ("ChunkX", "ChunkZ")]
            pieces = []
            for part, (tag, lo, hi, _) in fields.items():
                if part[:4] == prefix + ("Children",) and len(part) == 6 and part[-1] == "BB":
                    require(tag == 11 and hi-lo == 28 and struct.unpack_from(">i", raw, lo)[0] == 6,
                            "unexpected structure bounding box")
                    piece = fields[part[:-1] + ("id",)][3]
                    pieces.append([piece, *struct.unpack_from(">6i", raw, lo+4)])
            starts[key[2]] = dict(id=value, origin=pos, pieces=sorted(pieces))
        if key[:2] == ("structures", "References") and len(key) == 3:
            require(kind == 12, "unsupported structure references")
            refs[key[2]] = sorted([cx, cz] for cz, cx in struct.iter_unpack(">ii", raw[start+4:end]))
    return dict(starts=starts, references=refs)


def decode_saved(raw, coord, min_y, height):
    fields = nbt_fields(raw)
    require(fields[("Status",)][3] == "minecraft:full" and
            tuple(fields[(k,)][3] for k in ("xPos", "zPos")) == coord, "wrong chunk coordinates or status")
    parts = defaultdict(dict)
    markers = defaultdict(dict)
    for key, entry in fields.items():
        if key[:1] == ("sections",) and len(key) >= 3:
            parts[key[1]][key[2:]] = entry
        elif key[:1] == ("terrain_diffusion_river_channels",) and len(key) == 3:
            markers[key[1]][key[2]] = entry[3]
    sections = {}
    for part in parts.values():
        y = part[("Y",)][3]
        if ("block_states",) not in part and ("biomes",) not in part:
            continue  # Light-only sections beyond the dimension.
        require(y not in sections, f"duplicate section {y}")
        sections[y] = decode_section(raw, part)
    require(sorted(sections) == list(range(min_y//16, (min_y+height)//16)), "incomplete vertical coverage")
    heights = {key[1]: packed_values(raw, field, height+1, 256, 1)
               for key, field in fields.items() if len(key) == 2 and key[0] == "Heightmaps"
               and key[1] in {"WORLD_SURFACE", "MOTION_BLOCKING_NO_LEAVES", "OCEAN_FLOOR", "MOTION_BLOCKING"}}
    return sections, structures(raw, fields), sorted(markers.values(), key=digest), heights


def wet(state):
    # ReflowingCore pre218 stores the stream block for both stream and flowing_stream fluids.
    name, _, properties = state.partition("[")
    return (name in {"minecraft:water", "minecraft:kelp", "minecraft:kelp_plant", "minecraft:seagrass",
                     "minecraft:tall_seagrass", "minecraft:bubble_column", "streamsreflowing:stream"}
            or properties.endswith("]") and "waterlogged=true" in properties[:-1].split(","))


def disk_compare(inputs, coords, proof):
    errors, samples, rows = [], [], []
    changes, names, biome_changes = Counter(), Counter(), Counter()
    changes_by_section = Counter()
    heightmaps = defaultdict(lambda: Counter(columns=0, changed=0, missing_either=0))
    totals = Counter(dict(requested_chunks=len(coords), compared_chunks=0, blocks=0, changed_blocks=0,
                          biome_cells=0, changed_biome_cells=0, changed_structure_chunks=0,
                          water_before=0, water_after=0, changed_water_states=0, changed_water_occupancy=0,
                          water_columns_before=0, water_columns_after=0, water_columns_added=0,
                          water_columns_removed=0, changed_water_surface_columns=0,
                          river_markers_before=0, river_markers_after=0, changed_marker_chunks=0,
                          surface_columns=0, changed_surface_columns=0, unavailable_surface_chunks=0))
    for coord in coords:
        chunks = []
        for path, source in inputs:
            try:
                chunks.append(decode_saved(source.chunk(coord), coord, proof["min_y"], proof["height"]))
            except ERRORS as exc:
                errors.append(dict(run=path.name, chunk=coord, reason=f"{type(exc).__name__}: {exc}"))
        if len(chunks) != 2:
            continue
        (left, sa, ma, ha), (right, sb, mb, hb) = chunks
        row = dict(chunk=coord, changed_blocks=0, changed_biome_cells=0, water_before=0, water_after=0,
                   changed_water_states=0, changed_water_occupancy=0, changed_structure_chunks=int(sa != sb),
                   river_markers_before=len(ma), river_markers_after=len(mb), changed_marker_chunks=int(ma != mb))
        for key in ("WORLD_SURFACE", "MOTION_BLOCKING_NO_LEAVES", "OCEAN_FLOOR", "MOTION_BLOCKING"):
            if key in ha and key in hb:
                changed = sum(a != b for a, b in zip(ha[key], hb[key]))
                heightmaps[key]["columns"] += 256
                heightmaps[key]["changed"] += changed
                if key == "WORLD_SURFACE":
                    row.update(surface_columns=256, changed_surface_columns=changed)
                else:
                    row["changed_" + key.lower() + "_columns"] = changed
            else:
                heightmaps[key]["missing_either"] += 1
                if key == "WORLD_SURFACE":
                    row["unavailable_surface_chunks"] = 1
                if (key in ha) != (key in hb):
                    errors.append(dict(chunk=coord, reason=f"only one run saved {key}"))
        top_a, top_b = [None]*256, [None]*256
        for y in sorted(left):
            blocks, biomes = left[y]
            other, other_biomes = right[y]
            counts = Counter(blocks)
            wet_states = {state for state in counts if wet(state)}
            water = sum(counts[state] for state in wet_states)
            row["water_before"] += water
            row["water_after"] += water
            totals["blocks"] += len(blocks)
            totals["biome_cells"] += len(biomes)
            # Sections and local Y both ascend. Overwrite each XZ only when water exists.
            if blocks == other and water == 4096:
                top_a, top_b = [y*16+15]*256, [y*16+15]*256
            elif water or blocks != other:
                for i, (a, b) in enumerate(zip(blocks, other)):
                    wa = a in wet_states
                    wb = wa if a == b else wet(b)
                    if wa:
                        top_a[i & 255] = y*16 + (i >> 8)
                    if wb:
                        top_b[i & 255] = y*16 + (i >> 8)
                    if a == b:
                        continue
                    changes[a, b] += 1
                    changes_by_section[y * 16] += 1
                    names[a.partition("[")[0], b.partition("[")[0]] += 1
                    row["changed_blocks"] += 1
                    row["water_after"] += wb-wa
                    row["changed_water_states"] += wa or wb
                    row["changed_water_occupancy"] += wa != wb
                    if len(samples) < 24:
                        samples.append(dict(x=coord[0]*16+(i&15), y=y*16+(i>>8), z=coord[1]*16+((i>>4)&15),
                                            before=a, after=b))
            for a, b in zip(biomes, other_biomes):
                if a != b:
                    biome_changes[a, b] += 1
                    row["changed_biome_cells"] += 1
        row.update(water_columns_before=256-top_a.count(None), water_columns_after=256-top_b.count(None),
                   water_columns_added=sum(a is None and b is not None for a,b in zip(top_a,top_b)),
                   water_columns_removed=sum(a is not None and b is None for a,b in zip(top_a,top_b)),
                   changed_water_surface_columns=sum(a != b and a is not None and b is not None
                                                     for a,b in zip(top_a,top_b)))
        totals["compared_chunks"] += 1
        totals.update({k: v for k, v in row.items() if k != "chunk"})
        row["structures_before"] = sa
        if sa != sb:
            row["structures_after"] = sb
        if ma != mb:
            row["marker_examples"] = [ma[:4], mb[:4]]
        rows.append(row)

    def top(counter):
        return [dict(before=a, after=b, count=count) for (a, b), count in counter.most_common(20)]

    return dict(totals=dict(totals), chunks=rows, unreadable=errors, examples=samples,
                changes_by_section_min_y=dict(sorted(changes_by_section.items())), heightmaps=dict(heightmaps),
                top_block_state_changes=top(changes), top_block_types=top(names), top_biome_changes=top(biome_changes),
                water_scope="Column height is the highest wet block at any depth, compared only where both sides are wet. "
                            "Stored water blocks and levels, waterlogged states, aquatic plants, bubble columns "
                            "and Streams water states. Not the internal river graph.",
                structure_scope="Valid starts, origin chunks, piece IDs and bounding boxes, structure references.")


PLATE = r"plate PlateKey\[cx=(-?\d+),\s*cz=(-?\d+)\]"
NETWORK = re.compile(r"\[SR-NETHASH\]\s+" + PLATE + r"\s+segs=(\d+) lakes=(\d+) shape=([0-9a-fA-F]+)\b")
PLAN = re.compile(r"\[SR-PLANTIME\]\s+" + PLATE + r":\s*(\d+(?:\.\d+)?)\s+s total\b")


def river_log(path):
    hashes, seconds, errors, warnings = defaultdict(list), defaultdict(list), [], []
    try:
        with (path / "logs/latest.log").open(encoding="utf8", errors="replace") as log:
            for line_num, line in enumerate(log, 1):
                if any(token in line for token in ("AccessDeniedException", "Failed to save chunk",
                                                   "Failed to save level", "Failed to write chunk")):
                    warnings.append(dict(line=line_num, text=line[:400].strip()))
                if "[SR-NETHASH]" in line:
                    match = NETWORK.search(line)
                    if match:
                        x, z, segs, lakes, shape = match.groups()
                        hashes[f"{x},{z}"].append((shape.lower(), int(segs), int(lakes)))
                    else:
                        errors.append(f"unparsed SR-NETHASH line {line_num}")
                if "[SR-PLANTIME]" in line:
                    match = PLAN.search(line)
                    if match:
                        x, z, value = match.groups()
                        seconds[f"{x},{z}"].append(float(value))
                    else:
                        errors.append(f"unparsed SR-PLANTIME line {line_num}")
    except OSError as exc:
        errors.append(str(exc))
    conflicts = sorted(k for k, values in hashes.items() if len(set(values)) > 1)
    return dict(network={k: [dict(shape=h, segs=n, lakes=l) for h, n, l in values]
                         for k, values in hashes.items()}, conflicts=conflicts, plan_seconds=dict(seconds),
                hash_without_plan=sorted(hashes.keys()-seconds.keys()),
                plan_without_hash=sorted(seconds.keys()-hashes.keys()), errors=errors, save_warnings=warnings)


def rivers(before, after):
    a, b = river_log(before), river_log(after)
    left, right = a["network"], b["network"]
    common = sorted(left.keys() & right.keys())
    only_a = sorted(left.keys() - right.keys())
    only_b = sorted(right.keys() - left.keys())
    mismatches = []
    for key in common:
        fields = [attr for attr in ("shape", "segs", "lakes")
                  if {x[attr] for x in left[key]} != {x[attr] for x in right[key]}]
        if fields:
            mismatches.append(dict(plate=key, fields=fields, before=left[key], after=right[key]))
    if mismatches or a["conflicts"] or b["conflicts"]:
        status = "different"
    elif not common or a["errors"] or b["errors"] or a["plan_without_hash"] or b["plan_without_hash"]:
        status = "incomplete"
    elif only_a or only_b:
        status = "common_only"
    else:
        status = "identical"
    return dict(status=status, before=a, after=b, common=common, only_before=only_a, only_after=only_b,
                mismatches=mismatches, note="Plate planning may overlap and span phase boundaries. "
                "Extra plates can reflect background prefetch. Never sum these times into measured chunk times.")


def compare_srn(a, b):
    """Compare records in saved order and preserve every raw difference, including signed zero."""
    left, right = a.graph_info, b.graph_info
    common = sorted(left.keys() & right.keys())
    only_a, only_b = sorted(left.keys() - right.keys()), sorted(right.keys() - left.keys())
    totals = Counter(segments_before=sum(v["segments"] for v in left.values()),
                     segments_after=sum(v["segments"] for v in right.values()))
    rows = []
    maxima = Counter()
    for name in common:
        l, r = left[name], right[name]
        x, y = a.networks[name], b.networks[name]
        n = min(l["segments"], r["segments"])
        counts = Counter(compared_segments=n, changed_segments=0, changed_xz=0, changed_grade=0,
                         changed_half_width=0, changed_other=0, changed_rounded_xz=0,
                         changed_rounded_grade=0, changed_rounded_half_width=0)
        max_abs = dict(xz=0.0, grade=0.0, half_width=0.0)
        examples = []
        if x != y:
            for i in range(n):
                p = HEADER.size + i*EDGE.size
                u, v = x[p:p+EDGE.size], y[p:p+EDGE.size]
                if u == v:
                    continue
                counts["changed_segments"] += 1
                source, candidate = EDGE.unpack(u), EDGE.unpack(v)
                changed = []
                for key, indices in (("xz", (0,1,4,5)), ("grade", (2,6)), ("half_width", (3,7)), ("other", (8,9))):
                    if not any(u[k*8:k*8+8] != v[k*8:k*8+8] for k in indices):
                        continue
                    changed.append(key)
                    counts["changed_" + key] += 1
                    if key in max_abs:
                        max_abs[key] = max(max_abs[key], *(abs(source[k]-candidate[k]) for k in indices))
                    if key in ("xz", "grade", "half_width") and any(
                            math.floor(source[k]+0.5) != math.floor(candidate[k]+0.5) for k in indices):
                        counts["changed_rounded_" + key] += 1
                if len(examples) < 3:
                    examples.append(dict(index=i, fields=changed, before=source, after=candidate))
        totals.update(counts)
        for key, delta in max_abs.items():
            maxima[key] = max(maxima[key], delta)
        rows.append(dict(file=name, before=l, after=r, bytes_equal=x == y, counts=dict(counts),
                         max_abs=max_abs, examples=examples, header_equal=x[:HEADER.size] == y[:HEADER.size],
                         tail_equal=x[HEADER.size+l["segments"]*EDGE.size:] == y[HEADER.size+r["segments"]*EDGE.size:]))
    if any(not row["bytes_equal"] for row in rows):
        status = "different"
    elif only_a or only_b or not common:
        status = "incomplete"
    else:
        status = "identical"
    return dict(status=status, totals=dict(totals), max_abs=dict(maxima), files=rows, only_before=only_a,
                only_after=only_b, before=left, after=right,
                note="All pre218 files are compared byte-for-byte. Counts pair saved segment indices in common files "
                     "and count either endpoint once per segment. Rounded values use floor(x+0.5) for diagnosis "
                     "only. Tail includes lakes and other data. Geometry comparisons assume unchanged segment order.")


def timing(a, b):
    return dict(before_seconds=a, after_seconds=b, difference_seconds=b-a, change_percent=(b-a)*100/a)


def differences(a, b, prefix=""):
    if isinstance(a, dict) and isinstance(b, dict):
        for key in sorted(a.keys() | b.keys()):
            name = f"{prefix}.{key}" if prefix else key
            if key not in a or key not in b:
                yield name
            else:
                yield from differences(a[key], b[key], name)
    elif a != b or type(a) is not type(b):
        yield prefix


def legacy_launch_match(before, after, a, b):
    """Accept only the common runner's pinned pre218 runtime and verified older logs."""
    if ("runtime" in a["settings"]) == ("runtime" in b["settings"]):
        return None
    old, new = (before, after) if "runtime" in b["settings"] else (after, before)
    # Import lazily because reuse also imports this module for save validation.
    sys.path.insert(0, str(ROOT / "tools"))
    try:
        from chunk_profile import reuse
    finally:
        sys.path.remove(str(ROOT / "tools"))
    previous, current = [read(path / "process.json") for path in (old, new)]
    expected = {k:v for k,v in current.items() if k not in ("pid", "start_epoch")}
    if not reuse.settings_match(previous, expected, old):
        return None
    reuse.validate_log(old, previous)
    files = read(new / "input-manifest.json")["files"]
    reuse.validate_log(new, current, prep="mods/rpg-prep-0.1.0.jar" in files, lane="mods/rpg-lane-0.1.0.jar" in files)
    return dict(legacy=old.name, recorded=new.name, method="pinned-runtime-log-and-file-dates",
                key=reuse.compatibility_key(current["runtime"]), timeout_seconds=current["timeout_seconds"])


def compare(before, after, require_wetland=False):
    report = {"schema": "rpg-chunk-comparison-1", "status": "invalid", "runs": [], "errors": [],
              "formal_timing_eligible": False, "timing_scope": "diagnostic_only"}
    runs = []
    for path in (before, after):
        try:
            runs.append(load_run(path, require_wetland))
            report["runs"].append(runs[-1][1])
        except ERRORS as exc:
            report["errors"].append(f"{path.name}: {type(exc).__name__}: {exc}")
    if report["errors"]:
        return report
    (a, ap, left, coords, src_a), (b, bp, right, _, src_b) = runs
    report["input_mismatches"] = list(differences(a, b))
    try:
        legacy = legacy_launch_match(before, after, a, b)
    except ERRORS as exc:
        report["errors"].append(f"Runtime evidence: {exc}")
        return report
    if legacy:
        report["runtime_comparison"] = legacy
        report["input_mismatches"] = [name for name in report["input_mismatches"]
                                      if name not in ("settings.runtime", "settings.timeout_seconds")]
    if ap["inference_prep"] or bp["inference_prep"]:
        # The retained baseline was staged before that exact JAR was installed.
        # Require identical filename and verified bytes regardless of source path.
        keys = ("filename", "bytes", "sha256")
        base = [tuple((x["terrain_addon"] or {}).get(k) for k in keys) for x in (ap, bp)]
        if base[0] != base[1]:
            report["input_mismatches"].append("terrain_addon")
    report["allowed_changes"] = {k: [ap[k], bp[k]] for k in ("terrain_addon", "inference_prep", "verifyColumns", "request_telemetry")
                                 if ap[k] != bp[k]}
    report["verification_overhead_possible"] = ap["verifyColumns"] or bp["verifyColumns"]
    report["same_run"] = before == after
    if report["input_mismatches"]:
        report["errors"].append("Unmatched inputs or measurement settings")
        return report
    if "wetland" in ap:
        l, r = ap["wetland"], bp["wetland"]
        report["wetland"] = dict(csv_bytes_equal=l["csv_sha256"] == r["csv_sha256"],
            physical_changed_chunks=[coord for coord, x, y in zip(coords, l["physical_hashes"], r["physical_hashes"])
                                     if x != y])
    phases = []
    for l, r in zip(left, right):
        per_chunk = [dict(before=x, after=y) for x, y in zip(l["samples"], r["samples"]) if x != y]
        phases.append(dict(target=l["target"], **timing(l["elapsed_seconds"], r["elapsed_seconds"]),
                           fingerprint_before=l["fingerprint"], fingerprint_after=r["fingerprint"],
                           samples_before=l["samples"], sample_changes=per_chunk))
    report["phases"] = phases
    report["total"] = timing(sum(x["elapsed_seconds"] for x in left), sum(x["elapsed_seconds"] for x in right))
    streams = report["streams"] = rivers(before, after)
    network = report["saved_networks"] = compare_srn(src_a, src_b)
    disk = report["saved"] = disk_compare(((before, src_a), (after, src_b)), coords, ap)
    if any(streams[k]["save_warnings"] for k in ("before", "after")):
        report["status"] = "incomplete"
        report["errors"].append("Check log for save or file access failures")
    elif disk["unreadable"] or any(p["save_flushed"] is False for p in (ap, bp)):
        report["status"] = "incomplete"
        report["errors"].append("Missing, unsupported or unsuccessfully saved chunks")
    elif any(p["sample_changes"] for p in phases) or any(v for k,v in disk["totals"].items() if k.startswith("changed_")):
        report["status"] = "different"
    else:
        report["status"] = "identical"
    report["terrain_status"] = report["status"]
    if report["status"] == "identical":
        river_statuses = {streams["status"], network["status"]}
        if "different" in river_statuses:
            report["status"] = "different"
        elif river_statuses != {"identical"}:
            report["status"] = "incomplete"
    if "wetland" in report and report["status"] == "identical":
        if not report["wetland"]["csv_bytes_equal"] or report["wetland"]["physical_changed_chunks"]:
            report["status"] = "different"
    if not ("wetland" in report or report["same_run"] or report["verification_overhead_possible"]
            or ap["request_telemetry"] or bp["request_telemetry"] or report["status"] == "incomplete"):
        report["formal_timing_eligible"] = True
        report["timing_scope"] = "isolated_full_chunk_phases"
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", nargs="?")
    parser.add_argument("after", nargs="?")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--wetland-spatial-audit", action="store_true",
                        help="require explicit spatial audits and post-FULL physical evidence")
    parser.add_argument("--export-saved", metavar="RUN", help="export requested FULL chunks and pre218 networks of one completed run")
    args = parser.parse_args(argv)
    if args.export_saved:
        path = (WORK / args.export_saved).resolve()
        if args.before or args.after or args.out or path.parent != WORK.resolve() or path.name != args.export_saved:
            parser.error("--export-saved expects one trial name and no comparison arguments")
        try:
            print(json.dumps(export_saved(path, args.wetland_spatial_audit), ensure_ascii=False))
            return 0
        except ERRORS as exc:
            print(json.dumps(dict(status="invalid", error=str(exc)), ensure_ascii=False))
            return 2
    if not args.before or not args.after or not args.out:
        parser.error("comparison requires BEFORE AFTER --out REPORT.json")
    paths = [(WORK / name).resolve() for name in (args.before, args.after)]
    out = args.out.resolve()
    if any(p.parent != WORK.resolve() for p in paths):
        parser.error("use run names under build/chunk-profile")
    if out.suffix != ".json" or not out.is_relative_to(ROOT) or any(out.is_relative_to(p) for p in paths):
        parser.error("use a project JSON file outside the two run directories")
    if out.exists() and (out.stat().st_nlink != 1 or read(out).get("schema") != "rpg-chunk-comparison-1"):
        parser.error("refusing to overwrite unrelated evidence")
    result = compare(*paths, require_wetland=args.wetland_spatial_audit)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, indent=2, ensure_ascii=False, allow_nan=False)+"\n", encoding="utf8")
    print(json.dumps(dict(status=result["status"], errors=result["errors"], total=result.get("total"),
                          saved=result.get("saved", {}).get("totals"), terrain=result.get("terrain_status"),
                          streams=result.get("streams", {}).get("status"),
                          srn=result.get("saved_networks", {}).get("totals"),
                          wetland=result.get("wetland"), timing_scope=result.get("timing_scope"), out=str(out)), ensure_ascii=False))
    return {"identical": 0, "different": 1}.get(result["status"], 2)


if __name__ == "__main__":
    raise SystemExit(main())
