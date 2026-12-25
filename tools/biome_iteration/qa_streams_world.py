"""Independent saved-block survey for the pre218 client and server fixtures.

Run with python -B tools/biome_iteration/qa_streams_world.py RUN [--compare RUN].
Only the binary decoders are shared with other diagnostics. No save writes.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
from hashlib import sha256
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from tools.ecology.map_saved import nbt_fields, packed_values
from tools.fps_probe.find_saved_scene import read_chunk

SITES = {"swamp": (-584, -660), "mouth": (-702, -475),
         "upstream": (-615, -535), "bend": (-707, -435)}
BED_Y = {SITES["swamp"]: 62, SITES["mouth"]: 59, SITES["upstream"]: 63,
         SITES["bend"]: 59, (-582, -633): 62}
SUSPECTS = {(-605, 67, -650), (-600, 67, -650)}
CANE = {(-596, 65, -653), (-595, 65, -652), (-594, 65, -652)}
OUTER = ((-853, -425), (-891, -505), (-631, -745), (-615, -535), (-677, -783))
DIRECTIONS = ((1, 0), (-1, 0), (0, 1), (0, -1))
AIR = {"minecraft:air", "minecraft:cave_air", "minecraft:void_air"}
SOIL = {"minecraft:" + x for x in ("dirt", "grass_block", "mud", "coarse_dirt", "rooted_dirt")}
PLANT_WATER = {"minecraft:" + x for x in ("seagrass", "tall_seagrass", "kelp", "kelp_plant")}
STREAM = "streamsreflowing:stream"
WATER = "minecraft:water"


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def adjacent(x, y, z):
    return [(x + dx, y, z + dz) for dx, dz in DIRECTIONS]


def at_seam(x, y, z):
    return x % 16 in (0, 15) or z % 16 in (0, 15)


@dataclass(frozen=True, slots=True)
class State:
    name: str
    wet: bool = False
    level: int = -1
    flow: int = -1
    half: str = ""


UNKNOWN = State("unobserved")


def decode(raw, fields):
    palettes = defaultdict(dict)
    for k, v in fields.items():
        if len(k) >= 6 and k[0] == "sections" and k[2:4] == ("block_states", "palette"):
            palettes[k[1]].setdefault(int(k[4]), {})[k[-1]] = v[3]
    for key, entries in palettes.items():
        sy = fields["sections", key, "Y"][3]
        if not 3 <= sy <= 9:
            continue
        states = []
        for i in range(len(entries)):
            item = entries[i]
            name = item["Name"]
            wet = name in (WATER, STREAM) or name in PLANT_WATER or item.get("waterlogged") == "true"
            states.append(State(name, wet, int(item["level"]) if name in (WATER, STREAM) else -1,
                                int(item["flow"]) if name == STREAM else -1, item.get("type", "")))
        data = fields.get(("sections", key, "block_states", "data"))
        yield sy, states, packed_values(raw, data, len(states), 4096, 4)


class World:
    """Only FULL chunks. Y 48..159 is decoded, inner tests keep one vertical neighbor."""

    def __init__(self, folder):
        self.folder = folder
        self.full = set()
        self.sections = {}
        self.surface = {}
        self.streams = {}
        self.water = {}
        self.soil = set()
        self.cane = set()
        self.pending_water = set()
        self.region_hashes = {}
        for path in sorted((folder / "region").glob("r.*.mca")):
            region = path.read_bytes()
            if not region:
                continue
            self.region_hashes[path.name] = sha256(region).hexdigest()
            rx, rz = map(int, path.name.split(".")[1:3])
            for index in range(1024):
                cx, cz = rx * 32 + index % 32, rz * 32 + index // 32
                raw = read_chunk(region, cx, cz)
                if raw and b"minecraft:full" in raw:
                    fields = nbt_fields(raw)
                    if fields["Status",][3] != "minecraft:full":
                        continue
                    if (cx, cz) != (fields["xPos",][3], fields["zPos",][3]):
                        raise ValueError(f"Misplaced chunk {cx},{cz}")
                    self.full.add((cx, cz))
                    for key, value in fields.items():
                        if len(key) == 3 and key[0] == "fluid_ticks" and key[-1] == "i" and value[3] in (WATER, "minecraft:flowing_water"):
                            self.pending_water.add(tuple(fields[key[:2] + (axis,)][3] for axis in "xyz"))
                    self.scan_chunk(cx, cz, decode(raw, fields))
        if not self.full:
            raise ValueError(f"No FULL chunks at {folder}")

    def scan_chunk(self, cx, cz, sections):
        for sy, states, indices in sorted(sections):
            base = sy * 16
            self.sections[cx, sy, cz] = states, bytes(indices) if len(states) <= 256 else indices
            if all(s.name in AIR for s in states):
                continue
            interesting = [s.wet or s.name in SOIL or s.name == "minecraft:sugar_cane" for s in states]
            for idx, code in enumerate(indices):
                if not interesting[code]:
                    continue
                y = base + idx // 256
                if not 49 <= y <= 158:
                    continue
                x, z = cx * 16 + idx % 16, cz * 16 + idx // 16 % 16
                s = states[code]
                if s.wet:
                    self.surface[x, z] = y
                    if s.name == STREAM:
                        self.streams[x, y, z] = (s.level, s.flow)
                    if s.name == WATER:
                        self.water[x, y, z] = s.level
                elif s.name == "minecraft:sugar_cane":
                    self.cane.add((x, y, z))
                elif idx >= 256 and states[indices[idx - 256]].name not in AIR:
                    continue
                else:
                    self.soil.add((x, y, z))

    def get(self, x, y, z):
        data = self.sections.get((x // 16, y // 16, z // 16))
        if data is None:
            return UNKNOWN
        states, indices = data
        return states[indices[(y % 16) * 256 + (z % 16) * 16 + x % 16]]

    def source_types(self):
        types = defaultdict(set)
        for pos, level in self.water.items():
            if level:
                continue
            x, y, z = pos
            neighbors = [self.get(*p) for p in adjacent(*pos)]
            if not any(s.name == WATER and s.level == 1 for s in neighbors):
                continue
            underneath = self.get(x, y - 1, z)
            if UNKNOWN in neighbors or UNKNOWN == underneath:
                kind = "unobservedNeighbor"
            elif self.get(x, y + 1, z).wet:
                kind = "underWater"
            elif underneath.name == STREAM or any(s.name == STREAM for s in neighbors):
                kind = "touchesStream"
            elif any(s.wet and not (s.name == WATER and s.level > 0) for s in neighbors):
                kind = "touchesPool"
            elif underneath.wet:
                kind = "wetSupport"
            else:
                kind = "isolated"
            types[kind].add(pos)
        return types

    def problems(self):
        found = defaultdict(set)
        for x, y, z in self.soil:
            if self.get(x, y - 1, z).name in AIR and any(
                    abs(self.surface.get((x + dx, z + dz), -100) - y) <= 3
                    for dx, dz in (*DIRECTIONS, (0, 0))):
                found["soilOverAirByWater"].add((x, y, z))
        for x, y, z in self.cane:
            if (x, y - 1, z) in self.cane:
                continue
            adjacent_ground = [self.get(*p) for p in adjacent(x, y - 1, z)]
            if UNKNOWN not in adjacent_ground and (self.get(x, y - 1, z).name in AIR or
                    not any(s.wet or s.name == "minecraft:frosted_ice" for s in adjacent_ground)):
                found["caneNoSupportOrWater"].add((x, y, z))
        for (x, z), y in self.surface.items():
            bottom = y
            while self.get(x, bottom - 1, z).wet:
                bottom -= 1
            under = self.get(x, bottom - 1, z)
            if under.name in AIR:
                found["waterOverAir"].add((x, bottom, z))
            if under.name == "minecraft:grass_block":
                found["grassBelowWater"].add((x, bottom - 1, z))
                if any((x, h, z) in self.streams for h in range(bottom, y + 1)):
                    found["grassBelowStream"].add((x, bottom - 1, z))
            if (x, y, z) in self.streams:
                for dx, dz in ((1, 0), (0, 1)):
                    tx, tz = x + dx, z + dz
                    y2 = self.surface.get((tx, tz))
                    if y2 and (tx, y2, tz) in self.streams and abs(y2 - y) >= 3:
                        if (x // 16, z // 16) != (tx // 16, tz // 16):
                            found["streamStep3AcrossSeam"].add((x, y, z))
                        else:
                            found["streamStep3Interior"].add((x, y, z))
        return found


def summary(points):
    return {"n": len(points), "onChunkEdges": sum(at_seam(*p) for p in points),
            "examples": sorted(points)[:12]}


def inspect_run(run):
    manifest = read_json(run / "input-manifest.json")
    client = (run / "launch-result.json").exists()
    if client:
        launch = read_json(run / "launch-result.json")
        receipt = read_json(run / "receipt.json")
        review = receipt["biomeVisualReview"]
        if not (launch["passed"] and launch["exit_code"] == 0 and not launch["timed_out"]
                and launch["receipt"] == receipt and receipt["status"] == "success"
                and review["status"] == "captured" and receipt["biomeVisualReviewSaveFlushed"]
                and review["artifactSha256"] == manifest["terrain_diffusion_artifact"]["sha256"]
                and review["seed"] == manifest["seed"] and review["scale"] == manifest["scale"]):
            raise ValueError(f"Incomplete client evidence at {run}")
        world = run / "saves" / receipt["world"]
        pack = manifest["files"]["config/streamsreflowing/packs/td-natural-rivers.properties"]["sha256"]
        if not any(k.endswith("StreamsReflowing-1.21.1-neoforge-3.0.0-pre218.jar") for k in manifest["files"]):
            raise ValueError("Not the expected pre218 build")
        meta = {"type": "client", "td": review["artifactSha256"], "pack": pack,
                "lighting": review["captureLighting"], "cameras": {}, "siteTicks": {}}
        for site in review["sites"]:
            key = site["id"]
            meta["siteTicks"][key] = site["reachedServerTicks"]
            meta["cameras"][key] = [site["x"], site["z"], {im["view"]: im["camera"] for im in site["images"]}]
            for im in site["images"]:
                if not (run / "screenshots" / Path(im["path"]).name).is_file():
                    raise ValueError("Missing photograph")
    else:
        world = run / "world"
        evidence = read_json(run / "validation-evidence.json")
        receipt = world / "td-streams-probe.jsonl"
        if not (evidence["success"] and evidence["processExit"] == 0
                and evidence["receiptSha256"] == digest(receipt)
                and evidence["inputManifestSha256"] == digest(run / "input-manifest.json")
                and manifest["streamsVersion"] == "3.0.0-pre218"):
            raise ValueError(f"Incomplete server evidence at {run}")
        meta = {"type": "server", "source": evidence["sourceFingerprint"],
                "pack": manifest["sha256"].get("config/streamsreflowing/packs/td-natural-rivers.properties"),
                "elapsed": evidence["elapsedSeconds"]}
        for line in receipt.read_text(encoding="utf-8").splitlines():
            event = json.loads(line)
            if event["event"] in ("native_streams_survey", "native_streams_water"):
                meta[event["event"]] = {k: v for k, v in event.items() if not isinstance(v, (list, dict))}
    meta.update(run=run.name, seed=manifest["seed"], scale=manifest["scale"])
    log = (run / "logs/latest.log").read_text(encoding="utf-8", errors="replace")
    critical = re.findall(r"AccessDeniedException|ZipException|OutOfMemoryError|Failed to save|"
                          r"Exception ticking|ERROR[^\n]*[Ss]treams[Rr]eflowing", log)
    meta["criticalLogMatches"] = critical[:10]
    meta["serverBehindMs"] = [int(t) for t in re.findall(r"Running (\d+)ms or \d+ ticks behind", log)]
    return world, meta


def survey(run):
    world, meta = inspect_run(run)
    w = World(world)
    issues = w.problems()
    sources = w.source_types()
    result = dict(meta, fullChunks=len(w.full), regionHashes=w.region_hashes, waterColumns=len(w.surface),
                  streams=len(w.streams), pendingWaterTicks=len(w.pending_water),
                  issues={k: summary(v) for k, v in issues.items()},
                  sources={k: summary(v) for k, v in sources.items()})
    result["outer"] = outer_sites(w, issues)
    return w, result


def outer_sites(w, issues):
    sites = []
    for x, z in OUTER:
        cx, cz = x // 16, z // 16
        if (cx, cz) not in w.full:
            continue
        chunks = {(cx + i, cz + j) for i in (-1, 0, 1) for j in (-1, 0, 1)}
        seen = chunks & w.full
        counts, details = {}, []
        for kind, points in issues.items():
            nearby = [(i, y, j) for i, y, j in sorted(points) if 60 <= y <= 78
                      and (i // 16, j // 16) in seen]
            if not nearby:
                continue
            center = sum((i // 16, j // 16) == (cx, cz) for i, y, j in nearby)
            counts[kind] = [center, len(nearby) - center]
            for i, y, j in nearby:
                if max(abs(i - x), abs(j - z)) > 8:
                    continue
                pos = i, y, j
                state = w.get(*pos)
                record = dict(kind=kind, at=pos)
                if kind == "waterOverAir":
                    record.update(block=state.name, level=state.level, flow=state.flow,
                                  below2=w.get(i, y - 2, j).name, pending=pos in w.pending_water,
                                  adjacentBelow=sum(w.get(*p).wet for p in adjacent(i, y - 1, j)))
                elif kind == "grassBelowStream":
                    record["direct"] = w.get(i, y + 1, j).name == STREAM
                details.append(record)
        sites.append(dict(at=[x, z], fullChunks=len(seen),
                          centerAndNeighbors=counts, withinEight=details))
    return sites


def bank_spill(w):
    """Flood-fill the two baseline fans down to one block above the stream."""
    queue = list(SUSPECTS)
    seen = set()
    while queue:
        p = queue.pop()
        if p in seen or p not in w.water:
            continue
        x, y, z = p
        if y < 65:
            continue
        seen.add(p)
        queue.extend(adjacent(*p))
        queue.extend(((x, y - 1, z), (x, y + 1, z)))
    return seen


def same_inputs(before, after):
    a, b = (read_json(run / "input-manifest.json") for run in (before, after))
    for k in ("seed", "scale", "versions", "source_world_metadata_sha256", "active_mod_jars"):
        if a[k] != b[k]:
            raise ValueError(f"Inputs differ: {k}")
    if a["streams_cache"]["source_files"] != b["streams_cache"]["source_files"]:
        raise ValueError("Initial river data differs")
    changed = {k for k in set(a["files"]) | set(b["files"]) if a["files"].get(k) != b["files"].get(k)}
    if not changed or any(not k.startswith("mods/NeoForge-terrain-diffusion-mc-") for k in changed):
        raise ValueError(f"Expected only a replacement TD jar, changed files: {sorted(changed)[:10]}")


def fixed_controls(a, b, spill):
    """Keep the strict flags, annotating stale ticks and buried solid changes separately."""
    pending = spill & b.pending_water
    stale = {p for p in pending if b.get(*p).name in AIR}
    centers = {(x, y, z) for x, z in BED_Y for y in range(59, 65)
               if a.get(x, y, z) != b.get(x, y, z)}
    buried = {(x, y, z) for x, y, z in centers if y < BED_Y[x, z]
              and all(w.get(x, y, z).name not in AIR | {UNKNOWN.name}
                      and not w.get(x, y, z).wet for w in (a, b))}
    return ({"pendingInSpill": pending, "centers": centers},
            {"waterTickAtAir": stale, "buriedSolidDifferences": buried,
             "waterTickAtNonAir": pending - stale, "otherCenterDifferences": centers - buried})


def compare(before, after):
    same_inputs(before, after)
    a, old = survey(before)
    b, new = survey(after)
    if (a.source_types()["isolated"] & SUSPECTS != SUSPECTS or
            any(a.water.get(p) != 0 for p in SUSPECTS)):
        raise ValueError("Defect not reproduced on baseline")
    for k in ("cameras", "lighting", "seed", "scale", "pack"):
        if old[k] != new[k]:
            raise ValueError(f"Capture differs: {k}")
    columns = {(x + dx, z + dz) for x, z in SITES.values()
               for dx in range(-64, 65) for dz in range(-64, 65)}
    required = {(x // 16, z // 16) for x, z in columns}
    for meta, world in ((old, a), (new, b)):
        if (meta["seed"], meta["scale"]) != (-1779240819789092559, 1) or not required <= world.full:
            raise ValueError("Missing fixed seed or FULL chunks")
        for key, pos in SITES.items():
            if (meta["siteTicks"][key] < 100 or tuple(meta["cameras"][key][:2]) != pos
                    or set(meta["cameras"][key][2]) != {"aerial", "side"}):
                raise ValueError(f"Incomplete site: {key}")
        if meta["criticalLogMatches"]:
            raise ValueError(f"Investigate log before comparison: {meta['criticalLogMatches']}")

    def local(points):
        return {p for p in points if (p[0], p[2]) in columns and 59 <= p[1] <= 79}

    spill = bank_spill(a)
    checks, notes = fixed_controls(a, b, spill)
    checks["remainingSpill"] = {p for p in spill if b.get(*p).wet}
    checks["caneRemoved"] = CANE - b.cane
    checks["swampSource"] = {p for p in [(-540, 67, -636)] if b.water.get(p) != 0}
    checks["poolWaterLost"] = {(x, 67, z) for x in range(-542, -537) for z in range(-638, -633)
                               if a.get(x, 67, z).wet and not b.get(x, 67, z).wet}
    protected = local(a.streams) | local(b.streams)
    checks["changedStream"] = {p for p in protected if a.streams.get(p) != b.streams.get(p)}
    checks["streamBecameDry"] = {p for p in local(a.streams) if not b.get(*p).wet}
    changes = Counter(f"{a.get(*p).name} -> {b.get(*p).name}" for p in checks["changedStream"])
    checks["newIsolated"] = local(b.source_types()["isolated"] - a.source_types()["isolated"])
    checks["newFlow"] = local(p for p, level in b.water.items() if level and not a.water.get(p))
    old_issues, new_issues = a.problems(), b.problems()
    for k, positions in new_issues.items():
        checks[f"new_{k}"] = local(positions - old_issues[k])
    # Exact differences include substitutions with waterlogged slabs. Report
    # those separately so a material change is never mistaken for a dry gap.
    media_changes = {k: v for k, v in checks.items() if k in ("changedStream", "newFlow")}
    hard = {k: v for k, v in checks.items() if k not in media_changes and v}
    return dict(verdict="FAIL" if hard else "REVIEW" if any(media_changes.values()) else "PASS",
                scopeColumns=len(columns), scopeChunks=len(required), streamChecks=len(protected),
                waterAtTargets=[dict(at=p, level=b.water.get(p), below=b.get(p[0], p[1] - 1, p[2]).name)
                                for p in sorted(SUSPECTS)],
                observations={k: summary(v) for k, v in notes.items()},
                streamReplacements=changes,
                criticalChecks=list(hard),
                originalSpill=summary(spill), failures={k: summary(v) for k, v in checks.items() if v},
                before=old, after=new)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--compare", type=Path)
    args = parser.parse_args()
    result = compare(args.run, args.compare) if args.compare else survey(args.run)[1]
    print(json.dumps(result, indent=2))
    if result.get("verdict") in ("FAIL", "REVIEW"):
        sys.exit(1)
