"""Numerical surface-flow overlay from native ColumnPlan receipts. Optional entity traces use real recorded displacement."""

import argparse
import csv
import html
import json
import math
from pathlib import Path

ROLES = ("source", "junction", "outlet", "flow")


def read(path):
    result = {}
    if path.suffix.lower() == ".json":
        native = json.loads(path.read_text(encoding="utf-8-sig"))
        for boat in native["unoccupiedBoats"]:
            for row in boat["samples"]:
                plan = row["nativePlan"]
                if row["actualFluidSample"] and plan["inChannel"]:
                    point = math.floor(row["x"]), math.floor(row["z"])
                    result[point] = ("boat",float(plan["fluidFlowDirX"]),float(plan["fluidFlowDirZ"]))
    elif path.suffix.lower() == ".csv":
        with path.open(encoding="utf-8-sig", newline="") as stream:
            for r in csv.DictReader(stream):
                if r.get("inChannel", "true").lower() != "true":
                    continue
                x, z = int(r["x"]), int(r["z"])
                result[x, z] = (
                    r.get("role", "channel"),
                    float(r["fluidFlowDirX"]),
                    float(r["fluidFlowDirZ"]),
                )
    else:
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            r = json.loads(line)
            if (
                r.get("event") != "streams_topology_audit"
                or r.get("status") != "passed"
            ):
                continue
            for role in ROLES:
                f = r.get(role, "").split(",")
                if len(f) < 10 or f[4] != "true" or f[6] != "true":
                    continue
                result[int(f[0]), int(f[1])] = (role, float(f[7]), float(f[8]))
    if not result or not all(math.isfinite(v) for r in result.values() for v in r[1:]):
        raise ValueError(
            "requires a native water-direction sample with finite components"
        )
    return result


def boat_observations(path,points):
    source=json.loads(path.read_text(encoding="utf-8-sig"))
    output=[]
    for boat in source["unoccupiedBoats"]:
        track={"spawnX":boat["x"],"spawnZ":boat["z"],"status":boat["status"],
               "elapsedEntityTicks":boat.get("elapsedEntityTicks",0),"intervals":[]}
        for a,b in zip(boat["samples"],boat["samples"][1:]):
            dx,dz=b["x"]-a["x"],b["z"]-a["z"]
            ticks=b["entityTick"]-a["entityTick"]
            row=observation(points,a["x"],a["z"],dx,dz,ticks)
            row.update(startEntityTick=a["entityTick"],endEntityTick=b["entityTick"],
                        occupied=a["passengers"]>0,horizontalCollision=a["horizontalCollision"])
            if a["actualFluidSample"]:
                fx,fz=a["fluidX"],a["fluidZ"]
                denominator=math.hypot(dx,dz)*math.hypot(fx,fz)
                row.update(measuredFluidX=fx,measuredFluidZ=fz,
                           physicalDirectionCosine=(dx*fx+dz*fz)/denominator if denominator else None)
            track["intervals"].append(row)
        output.append(track)
    return output


def observation(points, x, z, dx=None, dz=None, elapsed=1):
    if not all(math.isfinite(v) for v in (x, z)):
        raise ValueError("invalid entity position")
    if dx is not None and (elapsed <= 0 or not all(math.isfinite(v) for v in (dx, dz))):
        raise ValueError("invalid entity trace")
    c = (math.floor(x), math.floor(z))
    result = {"x": x, "z": z, "block": c}
    if c not in points:
        return {**result, "status": "not_sampled"}
    role, fx, fz = points[c]
    result.update(status="sampled", role=role, fluidDirX=fx, fluidDirZ=fz)
    if dx is not None:
        distance = math.hypot(dx, dz)
        magnitude = math.hypot(fx, fz)
        result["entityBlocksPerTick"] = distance / elapsed
        result["directionCosine"] = (
            (dx * fx + dz * fz) / (distance * magnitude)
            if distance * magnitude
            else None
        )
    return result


def svg(points, output):
    xs = [x for x, z in points]
    zs = [z for x, z in points]
    min_x, min_z = min(xs), min(zs)
    factor = min(600 / max(1, max(xs) - min_x), 340 / max(1, max(zs) - min_z))
    out = [
        '<svg xmlns="http://www.w3.org/2000/svg" width="860" height="460" viewBox="0 0 860 460">',
        '<defs><marker id="tip" markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto"><path fill="#087a96" d="M0,0 L6,3 L0,6 Z"/></marker></defs>',
        '<rect width="860" height="460" fill="white"/>',
        '<g font-family="sans-serif" font-size="13" fill="#13252a"><text x="18" y="24">Streams native surface direction (+X right, +Z down)</text>',
    ]
    displayed = set()
    compact = len(points) > 9
    for i, ((x, z), (role, fx, fz)) in enumerate(sorted(points.items())):
        px = 44 + (x - min_x) * factor
        pz = 58 + (z - min_z) * factor
        bucket = int(px // 26), int(pz // 26)
        if compact and bucket in displayed:
            continue
        displayed.add(bucket)
        length = math.hypot(fx, fz)
        lx = px + 22 * fx / (length or 1)
        lz = pz + 22 * fz / (length or 1)
        out.extend(
            [
                f"<g><title>{html.escape(role)} ({x}, {z}), direction {fx:+.4f}, {fz:+.4f}</title>",
                f'<circle cx="{px:.2f}" cy="{pz:.2f}" r="3" fill="#111"/>',
                f'<path d="M{px:.2f} {pz:.2f} L{lx:.2f} {lz:.2f}" stroke="#087a96" stroke-width="2" marker-end="url(#tip)"/></g>',
            ]
        )
        if not compact:
            out.extend(
                [
                    f'<text x="{px + 3:.2f}" y="{pz - 7:.2f}">{i + 1}</text>',
                    f'<text x="659" y="{64 + i * 40}">{i + 1}. {html.escape(role)} ({x}, {z})</text>',
                    f'<text x="673" y="{80 + i * 40}">dx {fx:+.3f}, dz {fz:+.3f}</text>',
                ]
            )
    if compact:
        out.append(
            f'<text x="18" y="445">{len(displayed)} arrows from {len(points)} native samples. Hover a direction for coordinates.</text>'
        )
    output.write_text("\n".join(out + ["</g></svg>"]), encoding="utf8")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("native", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--restart", type=Path)
    p.add_argument("--entity-position", nargs=2, type=float)
    p.add_argument(
        "--entity-trace",
        type=Path,
        help="CSV with entity,tick,x,z in the same world; never interpolate across unmeasured columns",
    )
    p.add_argument("--svg", type=Path)
    a = p.parse_args()
    points = read(a.native)
    result = {"source": str(a.native), "nativeSamples": len(points)}
    if a.native.suffix.lower()==".json":
        result["observedBoatTracks"]=boat_observations(a.native,points)
    if a.restart:
        check = read(a.restart)
        result["restartSource"] = str(a.restart)
        result["changed"] = [
            p
            for p in sorted(points.keys() | check.keys())
            if points.get(p) != check.get(p)
        ]
    if a.entity_position:
        result["query"] = observation(points, *a.entity_position)
    if a.entity_trace:
        previous = {}
        observations = []
        with a.entity_trace.open(encoding="utf-8-sig", newline="") as stream:
            for r in csv.DictReader(stream):
                entity, tick, x, z = (
                    r["entity"],
                    int(r["tick"]),
                    float(r["x"]),
                    float(r["z"]),
                )
                if entity in previous:
                    old, ox, oz = previous[entity]
                    observations.append(
                        {
                            "entity": entity,
                            "startTick": old,
                            "endTick": tick,
                            **observation(points, ox, oz, x - ox, z - oz, tick - old),
                        }
                    )
                previous[entity] = tick, x, z
        result["entityObservations"] = observations
    result["vectors"] = [
        {"x": x, "z": z, "role": role, "fluidDirX": fx, "fluidDirZ": fz}
        for (x, z), (role, fx, fz) in sorted(points.items())
    ]
    if a.svg:
        svg(points, a.svg)
    a.output.write_text(json.dumps(result, indent=2), encoding="utf8")
    print(
        "native samples",
        len(points),
        "restart differences",
        len(result.get("changed", [])),
    )


if __name__ == "__main__":
    main()
