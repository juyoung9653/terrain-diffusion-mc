"""Measure actual water-surface steps in the block census from RiverScreenshotAudit."""
import argparse
from collections import Counter
import csv
import json
import math
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from biome_iteration.measure import AIR, SavedWorld


def columns(path):
    result = {}
    with path.open(encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            point = int(row["x"]), int(row["z"])
            if point in result:
                raise ValueError(f"duplicate column at {point}")
            result[point] = row
    if not result:
        raise ValueError(f"empty census: {path}")
    return result


def measure(blocks, plans=None, world=None):
    # A roof, tree or waterlogged slab above the fluid can conceal it from the surface.
    surface = {p: int(r["waterY"]) for p, r in blocks.items() if int(r["waterY"]) > int(r["groundY"])}
    drops = Counter()
    isolated = []
    samples = []
    planned_drops = 0
    for (x, z), y in sorted(surface.items()):
        adjacent = [(x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)]
        if all(p in surface for p in adjacent) and all(surface[p] < y for p in adjacent):
            isolated.append([x, y, z])
        # Count each physical face once, independent of how the native CSV was ordered.
        for other in ((x + 1, z), (x, z + 1)):
            if other not in surface:
                continue
            neighbour_y = surface[other]
            drop = abs(y - neighbour_y)
            drops[drop] += 1
            if drop < 2:
                continue
            both_planned = None
            if plans is not None and (x, z) in plans and other in plans:
                both_planned = all(plans[p]["inChannel"].lower() == "true" for p in ((x, z), other))
                planned_drops += both_planned
            if len(samples) < 32:
                samples.append({"a": [x, y, z], "b": [other[0], neighbour_y, other[1]], "bothInNativeChannel": both_planned})
    result = {"sampledColumns": len(blocks), "openWaterColumns": len(surface),
              "wetFaceHeightDifferences": dict(sorted(drops.items())),
              "facesDroppingAtLeastTwoBlocks": sum(n for drop, n in drops.items() if drop >= 2),
              "isolatedHigherColumns": len(isolated), "isolatedExamples": isolated[:32], "dropExamples": samples}
    if plans is not None:
        result.update(plannedWetColumns=sum(p in plans for p in surface), bothInChannelDropFaces=planned_drops)
    if world is not None:
        mismatches, gaps = [], []
        for (x, z), y in sorted(surface.items()):
            top = world.state(x, y, z)
            if top is None or not top[1]:
                mismatches.append([x, y, z])
                continue
            for below in range(y - 1, int(blocks[x, z]["groundY"]), -1):
                state = world.state(x, below, z)
                if state is not None and state[1]:
                    continue
                if state is None or state[0] in AIR:
                    gaps.append([x, below, z])
                break
        if world.missing_chunks or world.non_full_chunks or not world.stable():
            raise ValueError("saved-block audit requires complete and unchanged FULL chunks")
        result.update(savedTopMismatches=len(mismatches), mismatchExamples=mismatches[:32],
                      waterDirectlyOverAir=len(gaps), airGapExamples=gaps[:32], regionSha256=world.hashes)
    return result


def directed_faces(heights, flows):
    """Compare exposed wet neighbors once, using the sign of both native flow projections."""
    deltas = Counter()
    unresolved = 0
    for (x, z), y in sorted(heights.items()):
        for axis, neighbor in enumerate(((x + 1, z), (x, z + 1))):
            if neighbor not in heights:
                continue
            first, second = flows[x, z][axis], flows[neighbor][axis]
            if first * second <= 0 or min(abs(first), abs(second)) < 1e-6:
                unresolved += 1
                continue
            downstream_delta = heights[neighbor] - y if first > 0 else y - heights[neighbor]
            deltas[downstream_delta] += 1
    return {"downstreamMinusUpstreamBlockY": dict(sorted(deltas.items())),
            "directedWetFaces": sum(deltas.values()), "unresolvedWetFaces": unresolved}


def native_transect(folder):
    path = folder / "td-hydrology-observations.json"
    observations = json.loads(path.read_text(encoding="utf-8-sig"))
    settled_phases = {"after_native_water_settlement", "after_canonical_settlement_and_regression"}
    if observations.get("phase") not in settled_phases or not observations.get("sections"):
        raise ValueError("a post-settlement native transect is required")
    saved = SavedWorld(folder)
    flows, heights = {}, {}
    for row in observations["sections"]:
        plan = row["finalPlan"]
        if not plan["inChannel"]:
            continue
        x, z = row["x"], row["z"]
        vector = (float(plan["fluidFlowDirX"]), float(plan["fluidFlowDirZ"]))
        if not all(map(math.isfinite, vector)) or flows.get((x, z), vector) != vector:
            raise ValueError(f"invalid or contradictory native flow at {x},{z}")
        flows[x, z] = vector
        sections = saved._chunk(x // 16, z // 16)
        if not sections:
            raise ValueError(f"missing saved FULL channel column at {x},{z}")
        for y in range(max(sections) * 16 + 15, min(sections) * 16 - 1, -1):
            state = saved.state(x, y, z)
            if state is None or state[0] in AIR:
                continue
            if state[0] in {"minecraft:water", "minecraft:flowing_water", "streamsreflowing:stream"}:
                heights[x, z] = y
            break
    if saved.missing_chunks or saved.non_full_chunks or not saved.stable():
        raise ValueError("native transect needs complete unchanged FULL chunks")
    return {"heightPhase": "saved exposed water blocks after settlement", "nativePhase": observations["phase"],
            "directionSource": "final native plan",
            "nativeChannelColumns": len(flows), "exposedWaterColumns": len(heights),
            "coveredOrDryChannelColumns": len(flows) - len(heights),
            **directed_faces(heights, flows), "regionSha256": saved.hashes}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("blocks", nargs="?", type=Path, help="RiverScreenshotAudit *-blocks.csv")
    parser.add_argument("--plans", type=Path, help="native *-plans.csv for coordinate-based correlation")
    parser.add_argument("--world", type=Path, help="corresponding saved FULL chunks for under-water air checks")
    parser.add_argument("--native-transect", type=Path, help="saved probe world with post-settlement native flow directions")
    args = parser.parse_args()
    if args.native_transect:
        if args.blocks or args.plans or args.world:
            parser.error("--native-transect takes its directions and blocks from the same saved world")
        result = native_transect(args.native_transect)
    else:
        if not args.blocks:
            parser.error("supply a block census or --native-transect")
        result = measure(columns(args.blocks), columns(args.plans) if args.plans else None,
                         SavedWorld(args.world) if args.world else None)
    print(json.dumps(result, indent=2))
