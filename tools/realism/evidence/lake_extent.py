"""Read-only comparison of completed captures against the same two native-height basins.

Run after the game exits, for example:
  python -X utf8 -B tools/realism/evidence/lake_extent.py --run build/chunk-profile/ranges-a-p3 --output build/realism/completion/old-lakes.json

The footprint is fixed from v9 input heights. Only FULL Anvil chunks contribute block
observations. Flow levels are static snapshots, not a simulation of outflow.
"""
from __future__ import annotations

import argparse
from collections import Counter, deque
import gzip
import hashlib
import json
from pathlib import Path
import struct
import sys
import zlib

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.biome_iteration.measure import AIR, WATER, SavedWorld
from tools.realism.evidence.scan import provenance

BASE = ROOT / "build/chunk-profile/ranges-a-p3"
PLAN = ROOT / "build/realism/completion/lakes.json"
TARGETS = {(-7180, -2820): (187, 24767), (1654, 228): (100, 4871)}
HEADER = struct.Struct(">iiq10i")
SIDE = 256
HEIGHT = struct.Struct(">h")
CARDINAL = ((-1, 0), (1, 0), (0, -1), (0, 1))
EIGHT = CARDINAL + ((-1, -1), (1, -1), (-1, 1), (1, 1))
ICE = {"minecraft:ice", "minecraft:packed_ice", "minecraft:blue_ice", "minecraft:frosted_ice"}
LIQUID = ("source", "flowing", "unknownLevel", "aquatic")
WET = LIQUID + ("ice",)
UNKNOWN = ("missingChunk", "incompleteChunk", "missingSection")
KINDS = WET + ("waterlogged", "other") + UNKNOWN
EXAMPLES = 12


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def fingerprint(points):
    return digest(b"".join(struct.pack(">ii", x, z) for x, z in sorted(points)))


def closed(run):
    # Check the launcher exit and save barrier before opening level.dat or Anvil files.
    files = {}
    for name in ("launch-result.json", "receipt.json", "input-manifest.json"):
        files[name] = (run / name).read_bytes()
    launch, receipt, manifest = (json.loads(raw) for raw in files.values())
    require(launch["passed"] is True and launch["exit_code"] == 0 and launch["timed_out"] is False
            and launch["receipt"] == receipt and receipt["status"] == "success"
            and receipt["biomeVisualReviewSaveFlushed"] is True and manifest["complete"] is True,
            f"Incomplete capture or mismatched launch receipt: {run}")
    expected = (run / "saves/chunk-profile").resolve()
    require(expected.is_relative_to(run), "World outside the completed run")
    # Java holds an exclusive lock while playing. On Windows even reading it fails then.
    if (expected / "session.lock").exists():
        (expected / "session.lock").read_bytes()
    world, environment, _ = provenance(run)
    require(world.resolve() == expected and environment["riverVersion"] in (9, 10),
            f"Expected a completed v9 or v10 capture in {run}")
    environment["captureSha256"] = {name: digest(raw) for name, raw in files.items()}
    environment["levelSha256"] = digest((world / "level.dat").read_bytes())
    return world, environment


class Heights:
    def __init__(self, world, seed, version, resolution):
        self.folder = world / "data/terrain_diffusion_surface_rivers"
        marker = (self.folder / "infinite.bin.gz").read_bytes()
        self.marker_hash = digest(marker)
        self.header = HEADER.unpack(gzip.decompress(marker))
        magic, v, s, scale, underground, res, profile, side, step, core, halo, x, z = self.header
        require((magic, v, s, scale, res, profile, side, step, core, halo, x, z) ==
                (0x54445349, version, int(seed), 1, resolution, 3, SIDE, 32, 512, 1024, 0, 0)
                and underground in (1, 2), "River marker does not match the capture and lake survey")
        self.tiles = {}
        self.hashes = {}

    def at(self, x, z):
        tx, tz = x // SIDE, z // SIDE
        key = tx, tz
        if key not in self.tiles:
            name = f"{tx//32}_{tz//32}/{tx}_{tz}/input.bin.gz"
            path = self.folder / name
            if not path.is_file():
                self.tiles[key] = None
                self.hashes[name] = None
            else:
                compressed = path.read_bytes()
                raw = gzip.decompress(compressed)
                require(len(raw) == HEADER.size + 2*SIDE*SIDE + 4*(SIDE//32)**2 and
                        HEADER.unpack_from(raw) == self.header[:-2] + key, f"Invalid terrain input: {path}")
                self.tiles[key] = raw
                self.hashes[name] = digest(compressed)
        raw = self.tiles[key]
        if raw is None:
            return None
        return HEIGHT.unpack_from(raw, HEADER.size + 2*((z % SIDE)*SIDE + x % SIDE))[0]

    def stable(self):
        for name, value in self.hashes.items():
            path = self.folder / name
            if (digest(path.read_bytes()) if path.is_file() else None) != value:
                return False
        return digest((self.folder / "infinite.bin.gz").read_bytes()) == self.marker_hash


def footprint(lake, metres, resolution):
    """Traverse precisely the strict sublevel component, including diagonal connections."""
    start = lake["x"], lake["z"]
    stage = lake["stageMeters"]
    require(stage > 0 and lake["waterY"] == 62 + stage // resolution, "Unexpected surface projection")
    pending = deque([start])
    basin, edge = {}, {}
    while pending:
        point = pending.popleft()
        if point in basin or point in edge:
            continue
        x, z = point
        h = metres(x, z)
        require(h is not None, f"Reference height missing at {point}")
        if h >= stage:
            edge[point] = h
            continue
        basin[point] = h
        require(len(basin) <= lake["area"], f"Connected catchment exceeds planned area at {start}")
        pending.extend((x+dx, z+dz) for dx, dz in EIGHT)
    require(len(basin) == lake["area"] and start in basin and basin[start] == min(basin.values())
            and stage-basin[start] == lake["depthMeters"], f"Lake extent or low point differs at {start}")
    require(sum(stage-h for h in basin.values()) * resolution**2 == lake["storage"],
            f"Native storage differs at {start}")
    require(metres(lake["spillX"], lake["spillZ"]) == lake["sillMeters"], f"Spill height differs at {start}")
    return basin, edge


def classify(world, x, y, z):
    saved = world.state(x, y, z)
    if saved is None:
        key = x >> 4, z >> 4
        kind = ("missingChunk" if key in world.missing_chunks else
                "incompleteChunk" if key in world.non_full_chunks else "missingSection")
        return kind, None, None
    name, wet = saved
    if name == "minecraft:water":
        level = world.fluid_level(x, y, z)
        if level is None:
            return "unknownLevel", name, None
        value = int(level)
        require(0 <= value <= 15, f"Invalid saved water level at {x} {y} {z}")
        return ("source" if value == 0 else "flowing"), name, value
    if name in ICE:
        return "ice", name, None
    if name in WATER or name == "minecraft:bubble_column":
        return "aquatic", name, None
    return ("waterlogged" if wet else "other"), name, None


def depth_summary(counts):
    count = sum(counts.values())
    total = sum(k*v for k, v in counts.items())
    def quantile(q):
        seen = 0
        for depth in sorted(counts):
            seen += counts[depth]
            if seen*100 >= count*q:
                return depth
        return None
    return dict(columns=count, blocks=total, minimum=min(counts, default=None), median=quantile(50),
                p95=quantile(95), maximum=max(counts, default=None),
                mean=round(total/count, 3) if count else None,
                histogram={str(k): counts[k] for k in sorted(counts)})


def example(examples, key, point):
    if len(examples.setdefault(key, [])) < EXAMPLES:
        examples[key].append(point)


def measured(world, lake, basin):
    y = lake["waterY"]
    surface = Counter(dict.fromkeys(KINDS, 0))
    levels, materials, beds, depths, water_depths, volume = (Counter() for _ in range(6))
    examples = {}
    edges = Shore(world, lake, basin)
    above, incomplete_depths, air_below = 0, 0, 0
    deepest = centre = None
    chunks = {(x >> 4, z >> 4) for x, z in basin}
    for x, z in sorted(basin, key=lambda point: (point[1], point[0])):
        kind, name, level = classify(world, x, y, z)
        surface[kind] += 1
        if name is not None:
            materials[name] += 1
        if level is not None:
            levels[level] += 1
        if kind != "source":
            example(examples, kind, [x, y, z, name, level])
        point = dict(x=x, z=z, surface=kind, material=name, level=level)
        if (x, z) == (lake["x"], lake["z"]):
            centre = point
        if kind in UNKNOWN:
            continue
        if classify(world, x, y+1, z)[0] in WET:
            above += 1
            example(examples, "waterAboveStage", [x, y+1, z])
        if kind not in WET:
            continue
        # Depth starts at the common design elevation; do not count ponds under a dry surface.
        depth = liquid = 0
        while kind in WET:
            volume[kind] += 1
            liquid += int(kind in LIQUID)
            edges.face(x, y-depth, z, kind, level)
            depth += 1
            require(depth <= 4096, "Invalid unbounded water column")
            kind, name, level = classify(world, x, y-depth, z)
        if kind in UNKNOWN:
            incomplete_depths += 1
            example(examples, "unknownBed", [x, y-depth, z])
            continue
        depths[depth] += 1
        water_depths[liquid] += 1
        beds[name] += 1
        point.update(depth=depth, liquidDepth=liquid, bedY=y-depth, bed=name)
        if name in AIR:
            air_below += 1
            example(examples, "airBelow", [x, y-depth, z])
        if deepest is None or depth > deepest["depth"]:
            deepest = point
    known = len(basin) - sum(surface[k] for k in UNKNOWN)
    require(sum(surface.values()) == len(basin) and sum(depths.values()) + incomplete_depths ==
            sum(surface[k] for k in WET), "Column accounting mismatch")
    return dict(area=len(basin), readColumns=known, unmeasured=len(basin)-known,
                fullChunks=len(chunks-world.missing_chunks-set(world.non_full_chunks)),
                missingChunks=sorted(chunks & world.missing_chunks),
                incompleteChunks=[[cx, cz, world.non_full_chunks[cx, cz]]
                                  for cx, cz in sorted(chunks & set(world.non_full_chunks))],
                surface=dict(surface), savedWaterLevels=dict(levels), surfaceMaterials=dict(materials),
                liquidColumns=sum(surface[k] for k in LIQUID), wetOrIceColumns=sum(surface[k] for k in WET),
                wetAboveStage=above, deepest=deepest, lowPoint=centre, depthWithIce=depth_summary(depths),
                liquidDepth=depth_summary(water_depths), unknownDepth=incomplete_depths, wetVolumeByKind=dict(volume),
                firstNonWaterBelow=dict(beds), airBelow=air_below, shore=edges.summary(), examples=examples)

class Shore:
    """Inspect outward block faces, never count diagonal contact as a fluid path."""
    def __init__(self, world, lake, basin):
        self.world = world
        self.lake = lake
        self.neighbours = {}
        self.outside = {}
        for x, z in sorted(basin):
            adjacent = []
            for dx, dz in CARDINAL:
                p = x+dx, z+dz
                if p not in basin:
                    adjacent.append(p)
                    if p not in self.outside:
                        self.outside[p] = classify(world, p[0], lake["waterY"], p[1])
            if adjacent:
                self.neighbours[x, z] = adjacent
        self.faces = Counter()
        self.flowing = set()
        self.candidates = set()
        self.examples = {}
        self.air = set()
        self.source_to_flow = 0

    def face(self, x, y, z, inner, level):
        if inner == "ice":
            return
        for xx, zz in self.neighbours.get((x,z), ()):
            outer, block, value = (self.outside[xx,zz] if y == self.lake["waterY"]
                                   else classify(self.world, xx, y, zz))
            key = xx, y, zz
            if block in AIR:
                self.air.add(key)
                outer = "air"
                example(self.examples, "air", [x,y,z,xx,zz])
            self.faces[outer] += 1
            if outer != "flowing":
                continue
            self.flowing.add(key)
            # A literal source or a thicker flowing layer inside meets a thinner
            # or falling level outside. This does not prove a leak or flow direction.
            candidate = (inner == "source" or (inner == "flowing" and level < 8 and value > level))
            if candidate:
                self.candidates.add(key)
                self.source_to_flow += int(inner == "source")
            example(self.examples, "possibleOutward" if candidate else "otherFlow", dict(
                inside=[x,y,z], outside=[xx,y,zz], insideLevel=level, outsideLevel=value,
                falling=value >= 8, spillDistance=round(((xx-self.lake["spillX"])**2+
                                                          (zz-self.lake["spillZ"])**2)**.5, 2)))

    def summary(self):
        outside = Counter(s[0] for s in self.outside.values())
        spill_x, spill_z, y = self.lake["spillX"], self.lake["spillZ"], self.lake["waterY"]
        kind, material, level = classify(self.world, spill_x, y, spill_z)
        return dict(basinBoundaryColumns=len(self.neighbours), adjacentColumns=len(self.outside),
                    adjacentAtStage=dict(outside), pairedSideFaces=sum(self.faces.values()),
                    sideFacesByOutside=dict(self.faces), outsideFlowingBlocks=len(self.flowing),
                    possibleOutwardBlocks=len(self.candidates), sourceToFlowingFaces=self.source_to_flow,
                    outsideAirBlocks=len(self.air), spillAtStage=dict(x=spill_x, y=y, z=spill_z,
                    type=kind, material=material, level=level), examples=self.examples)


def inspect(run, reference=BASE, plan=PLAN):
    run, reference, plan = run.resolve(), reference.resolve(), plan.resolve()
    world, env = closed(run)
    base, old = (world, env) if run == reference else closed(reference)
    raw = plan.read_bytes()
    survey = json.loads(raw)
    require(str(survey["seed"]) == env["seed"] == old["seed"] and
            survey["sourceVersion"] == old["riverVersion"] == 9 and survey["scale"] == 1
            and survey["resolution"] == 30, "Expected the same v9 survey seed and native resolution")
    source = Heights(base, old["seed"], 9, survey["resolution"])
    current = source if world == base else Heights(world, env["seed"], env["riverVersion"], survey["resolution"])
    require(current.header[2:] == source.header[2:], "Different terrain input settings")
    reader = SavedWorld(world, read_fluid_levels=True)
    result = []
    for target, expected in TARGETS.items():
        matches = [item for item in survey["lakes"] if (item["x"],item["z"]) == target]
        require(len(matches) == 1 and (matches[0]["waterY"], matches[0]["area"]) == expected,
                f"Missing, duplicated or unexpected lake at {target}")
        lake = matches[0]
        basin, edge = footprint(lake, source.at, survey["resolution"])
        comparison = Counter(matching=0, missing=0, changed=0)
        for (x,z), metres in (basin | edge).items():
            actual = current.at(x,z)
            comparison["missing" if actual is None else "matching" if actual == metres else "changed"] += 1
        blocks = measured(reader,lake,basin)
        result.append(dict(plan=lake, footprintSha256=fingerprint(basin), nativeBoundary=len(edge),
                           nativeInputComparison=dict(comparison), blocks=blocks))
    require(reader.stable() and current.stable() and source.stable() and raw==plan.read_bytes()
            and closed(run)[1] == env and (run == reference or closed(reference)[1]==old),
            "Inputs changed during measurement")
    return dict(schema=1, capture=env, reference=old, surveySha256=digest(raw), lakes=result,
                regionSha256=reader.hashes, referenceTiles=source.hashes, currentTiles=current.hashes,
                referenceMarkerSha256=source.marker_hash, currentMarkerSha256=current.marker_hash,
                notes=[
                    "기준 분지는 버전 9의 저점에서 수면 높이보다 낮은 칸을 대각선까지 연결한 범위입니다.",
                    "수원은 저장된 물 블록의 level이 0인 경우만 셉니다. 수초와 물에 잠긴 고체는 따로 셉니다.",
                    "깊이는 기준 수면부터 아래로 이어진 물과 얼음의 블록 수입니다. 확인하지 못한 바닥은 제외합니다.",
                    "분지 밖 흐름 후보는 옆면에 닿은 물의 높이 차로 찾습니다. 유입과 유출, 누수를 확정할 수 없습니다.",
                    "측정하지 못한 청크와 구역은 마른 땅으로 세지 않습니다."
                ])


def main():
    parser = argparse.ArgumentParser(description="Measure two fixed lake footprints in a completed photo capture.")
    parser.add_argument("--run",type=Path,required=True)
    parser.add_argument("--reference-run",type=Path,default=BASE)
    parser.add_argument("--lakes",type=Path,default=PLAN)
    parser.add_argument("--output","--out",type=Path,required=True)
    args = parser.parse_args()
    path = args.output.resolve()
    if path.suffix.lower() != ".json" or path.exists() or not path.parent.is_dir() or any(
            path.is_relative_to(run.resolve()) for run in (args.run,args.reference_run)):
        parser.error("Choose a new JSON file in an existing directory outside both runs")
    try:
        report = inspect(args.run,args.reference_run,args.lakes)
        raw = json.dumps(report,ensure_ascii=False,indent=2,allow_nan=False)+"\n"
        with path.open("x",encoding="utf8") as stream:
            stream.write(raw)
        for item in report["lakes"]:
            p, b = item["plan"], item["blocks"]
            print((p["x"],p["z"]), f"FULL={b['readColumns']}/{b['area']}", b["surface"],
                  "maxDepth=",b["depthWithIce"]["maximum"],"possibleOutward=",b["shore"]["possibleOutwardBlocks"])
    except (ValueError,KeyError,TypeError,IndexError,OSError,EOFError,struct.error,zlib.error) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
