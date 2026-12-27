"""Compare identically located native elevation windows. Heights are pre-decoration.
Requires NumPy. Only reads verified completed surveys, not Minecraft saves."""
import argparse
import json
from pathlib import Path
import numpy as np
from lab import sha


def tiles(a, side):
    h, w = a.shape
    r, c = h // side, w // side
    if min(r, c) == 0:
        return np.empty((0, side * side))
    return a[:r * side, :c * side].reshape(r, side, c, side).transpose(0, 2, 1, 3).reshape(-1, side * side)


def read_survey(folder):
    plan = json.loads((folder / "plan.json").read_text(encoding="utf8"))
    result = json.loads((folder / "run.json").read_text(encoding="utf8"))
    arrays = {}
    for site in plan["terrain"]:
        n = site["size"]
        for profile in plan["profiles"]:
            path = folder / f"{site['name']}-{profile}.f32"
            if result["results"][path.name] != sha(path):
                raise ValueError("Changed height file " + path.name)
            a = np.fromfile(path, dtype=">f4").astype(np.float64).reshape(n, n)
            if not np.isfinite(a).all():
                raise ValueError("Invalid height")
            arrays[site["name"], profile] = a
    return plan, result, arrays


def summarize(h, spacing=30):
    land = h > 0
    a = h[1:-1, 1:-1]
    mask = a > 0
    n = int(mask.sum())
    out = dict(land=float(land.mean()), maxMeters=float(h.max()), minMeters=float(h.min()))
    if not n:
        return out
    gradient = np.hypot(*np.gradient(h))[1:-1, 1:-1] / spacing
    neighbors = [h[1 + dz:h.shape[0] - 1 + dz, 1 + dx:h.shape[1] - 1 + dx]
                 for dz in (-1, 0, 1) for dx in (-1, 0, 1) if dx or dz]
    # Sinks and isolated spikes, excluding the image edges. No drainage fill.
    sink = np.minimum.reduce(neighbors) - a
    spire = a - np.maximum.reduce(neighbors)
    out.update(medianHeight=float(np.median(h[land])),
               below5pct=float((gradient[mask] < .05).mean()),
               steep=float((gradient[mask] > 1).mean()),
               nearVertical=float((gradient[mask] > 2).mean()),
               slopeP95=float(np.percentile(gradient[mask], 95)),
               pits=int((sink[mask] > spacing).sum()),
               needles=int((spire[mask] > spacing).sum()),
               landSamples=n)
    for side in (64, 96, 192):
        a = tiles(h, side)
        a = a[(a > 0).mean(axis=1) >= .7]
        if len(a):
            height = np.maximum(a, 0) // spacing
            lo, hi = np.percentile(height, [5, 95], axis=1)
            out[f"relief{side}"] = dict(count=len(a), medianSpan=float(np.median(np.ptp(height, axis=1))),
                                         medianP90Range=float(np.median(hi - lo)),
                                         meanP90Range=float(np.mean(hi - lo)))
    return out


def _range_twentieths(meters):
    """Exact linear 95th minus 5th percentile for whole blocks, in twentieths."""
    blocks = np.sort(np.floor(meters / 30))
    # Both interpolation ranks have denominator 20. Preserve exact ties across models.
    def percentile(numerator):
        i, r = divmod((len(blocks) - 1) * numerator, 20)
        return (20 - r) * int(blocks[i]) + (r * int(blocks[i + 1]) if r else 0)

    return percentile(19) - percentile(1)


def paired_relief(before, after):
    """Profile 1 vs 3 on the same land cells, weighting each qualifying tile equally."""
    if before.shape != after.shape:
        raise ValueError("Matched surveys require the same grid")
    side = 96
    land = (before > 0) & (after > 0)
    masks = tiles(land, side)
    left, right = tiles(before, side), tiles(after, side)
    keep = np.flatnonzero(masks.sum(axis=1) * 10 >= 7 * side * side)
    cells = sum(int(masks[i].sum()) for i in keep)
    spans = [(_range_twentieths(left[i, masks[i]]), _range_twentieths(right[i, masks[i]])) for i in keep]
    n = len(spans)
    a, b = sum(x for x, _ in spans), sum(y for _, y in spans)
    return dict(tileSize=side, totalTiles=len(masks), count=n, commonLandCells=cells,
                commonLandFraction=cells / (n * side * side) if n else None,
                siteCommonLandFraction=float(land.mean()) if land.size else None,
                beforeMeanP90Range=a / (20 * n) if n else None,
                afterMeanP90Range=b / (20 * n) if n else None,
                delta=(b - a) / (20 * n) if n else None, ratio=b / a if a else None,
                increased=sum(y > x for x, y in spans), unchanged=sum(y == x for x, y in spans),
                decreased=sum(y < x for x, y in spans))


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("folder", type=Path)
    ap.add_argument("--output", type=Path)
    args = ap.parse_args()
    plan, info, arrays = read_survey(args.folder)
    if "native meters=30.0" not in info["summary"]:
        raise ValueError("Expected 30m resolution")
    rows = []
    for (name, profile), h in arrays.items():
        v = summarize(h)
        rows.append(dict(name=name, profile=profile, **v))
        print("%-11s %d land %3.0f%%  max %4.0f  96 span %4.1f robust %4.1f  slope95 %.2f  >2 %.2f%%  pits %d tips %d" %
              (name, profile, 100 * v["land"], v["maxMeters"], v.get("relief96",{}).get("medianSpan",0),
               v.get("relief96",{}).get("meanP90Range",0), v.get("slopeP95",0), 100*v.get("nearVertical",0),
               v.get("pits",0), v.get("needles",0)))
    if args.output:
        summary = dict(plan=plan, input=sha(args.folder / "run.json"), rows=rows)
        if {1, 3}.issubset(plan["profiles"]):
            summary["paired"] = [dict(name=name, **paired_relief(arrays[name, 1], arrays[name, 3]))
                                 for name, profile in arrays if profile == 1]
        with args.output.open("x", encoding="utf8") as f:
            json.dump(summary, f, indent=2)


if __name__ == "__main__":
    main()
