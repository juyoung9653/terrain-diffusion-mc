"""Research-only permanent-water auxiliary target. Fetch small public windows, or train on local NPZ inputs.

Requires numpy. Fetch also requires rasterio. Each input has two aligned 2-D arrays, occurrence (0..100
or 255) and elevation (metres). Use one entire catchment as the holdout. No model in Minecraft is replaced.
"""

import argparse
import functools
import io
import json
import math
from pathlib import Path
import urllib.parse
import urllib.request

import numpy as np

JRC = "https://s3.waw4-1.cloudferro.com/swift/v1/global-surface-water/"
SITES = {"rhine": (7.802, 48.563), "rhone": (4.819, 45.731), "loire": (1.900, 47.896)}
SOURCES = {
    "occurrence": "EC JRC/Google Global Surface Water v1.5, 1984–2024. Pekel et al. (2016), doi:10.1038/nature20584",
    "license": "https://global-surface-water.appspot.com/download",
    "dem": "Mapzen Terrain Tiles, https://registry.opendata.aws/terrain-tiles/",
    "demAttribution": "https://github.com/tilezen/joerd/blob/master/docs/attribution.md",
}


def occurrence_url():
    prefix = "download2024/Aggregated/"
    for _ in range(7):
        query = urllib.parse.urlencode(
            {"prefix": prefix, "delimiter": "/", "limit": 1000}
        )
        with urllib.request.urlopen(JRC + "?" + query, timeout=30) as stream:
            entries = stream.read(160000).decode().splitlines()
        file = next(
            (
                p
                for p in entries
                if p.lower().endswith(".tif")
                and "0e_50n" in p.lower()
                and "occurrence" in p.lower()
            ),
            None,
        )
        if file:
            return JRC + urllib.parse.quote(file, safe="/")
        children = [p for p in entries if p.endswith("/") and p != prefix]
        prefix = next(
            (
                p
                for p in children
                if "occurrence" in p.lower() and "change" not in p.lower()
            ),
            children[0] if len(children) == 1 else None,
        )
        if prefix is None:
            raise ValueError(f"JRC occurrence product unavailable in {entries[:12]}")
    raise ValueError("unrecognized JRC directory layout")


def fetch(folder):
    import rasterio
    from rasterio.enums import Resampling
    from rasterio.io import MemoryFile
    from rasterio.windows import from_bounds

    folder.mkdir(exist_ok=True, parents=True)
    url = occurrence_url()
    notes = dict(SOURCES, occurrenceRaster=url, sites={}, demTiles={})

    # Let Python's HTTPS client do bounded range reads. This works with the OS trust store on Windows.
    def byte_range(start, end):
        with urllib.request.urlopen(
            urllib.request.Request(url, headers={"Range": f"bytes={start}-{end}"}),
            timeout=35,
        ) as r:
            if r.status != 206:
                raise ValueError("server does not support ranged reads")
            return r.read(end - start + 1), int(
                r.headers["Content-Range"].split("/")[-1]
            )

    _, size = byte_range(0, 0)
    page_size = 32768

    @functools.lru_cache(maxsize=192)
    def page(index):
        start = index * page_size
        return byte_range(start, min(size - 1, start + page_size - 1))[0]

    class Remote(io.RawIOBase):
        def __init__(self):
            self.position = 0

        def readable(self):
            return True

        def seekable(self):
            return True

        def tell(self):
            return self.position

        def seek(self, offset, whence=0):
            self.position = offset + (
                0 if whence == 0 else self.position if whence == 1 else size
            )
            return self.position

        def read(self, n=-1):
            if n < 0 or n > 4 * 1024 * 1024:
                raise ValueError("unexpected unbounded TIFF read")
            end = min(size, self.position + n)
            parts = []
            while self.position < end:
                index, offset = divmod(self.position, page_size)
                count = min(end - self.position, page_size - offset)
                part = page(index)[offset : offset + count]
                if len(part) != count:
                    raise ValueError("truncated range read")
                parts.append(part)
                self.position += count
            return b"".join(parts)

    def opener(path, mode="rb"):
        if str(path).replace("\\", "/").split("/")[-1] != "occurrence.tif":
            raise FileNotFoundError(path)
        return Remote()

    with (
        rasterio.Env(GDAL_DISABLE_READDIR_ON_OPEN="EMPTY_DIR"),
        rasterio.open("occurrence.tif", opener=opener) as occ,
    ):
        if occ.crs.to_epsg() != 4326:
            raise ValueError("expected geographic JRC raster")
        for name, (lon, lat) in SITES.items():
            # Rectangular cells are approximately square on the ground at this latitude.
            side = 80
            half_y = 0.018
            half_x = half_y / math.cos(math.radians(lat))
            bounds = (lon - half_x, lat - half_y, lon + half_x, lat + half_y)
            window = from_bounds(*bounds, transform=occ.transform)
            labels = occ.read(
                1,
                window=window,
                out_shape=(side, side),
                resampling=Resampling.nearest,
                masked=True,
            )
            labels = np.ma.filled(labels, 255).astype(np.uint8)
            xs = lon - half_x + (np.arange(side) + 0.5) * (2 * half_x / side)
            ys = lat + half_y - (np.arange(side) + 0.5) * (2 * half_y / side)
            lon_grid, lat_grid = np.meshgrid(xs, ys)
            scale = 256 * 2**12
            px = np.floor((lon_grid + 180) / 360 * scale).astype(int)
            py = np.floor(
                (1 - np.arcsinh(np.tan(np.deg2rad(lat_grid))) / math.pi) * 0.5 * scale
            ).astype(int)
            elev = np.full(labels.shape, np.nan)
            for tx, ty in sorted(set(zip((px // 256).ravel(), (py // 256).ravel()))):
                tile = f"https://s3.amazonaws.com/elevation-tiles-prod/terrarium/12/{tx}/{ty}.png"
                with urllib.request.urlopen(tile, timeout=25) as response:
                    payload = response.read(1048576)
                with MemoryFile(payload) as mem, mem.open() as dem:
                    rgb = dem.read([1, 2, 3]).astype(float)
                hit = (px // 256 == tx) & (py // 256 == ty)
                r, g, b = rgb[:, py[hit] % 256, px[hit] % 256]
                elev[hit] = r * 256 + g + b / 256 - 32768
                notes["demTiles"][f"{tx}/{ty}"] = tile
            if not np.isfinite(elev).all():
                raise ValueError("incomplete elevation")
            np.savez_compressed(
                folder / (name + ".npz"), occurrence=labels, elevation=elev
            )
            notes["sites"][name] = {
                "lonLat": [lon, lat],
                "bounds": bounds,
                "width": side,
                "height": side,
                "unknown": int((labels == 255).sum()),
                "permanent": int(((labels >= 50) & (labels <= 100)).sum()),
            }
    (folder / "sources.json").write_text(json.dumps(notes, indent=2), encoding="utf8")


def smooth_labels(occ):
    valid = occ != 255
    if ((occ[valid] < 0) | (occ[valid] > 100)).any():
        raise ValueError("invalid occurrence")
    binary = (occ >= 50) & valid
    kernel = np.exp(-(np.arange(-2, 3, dtype=float) ** 2) / 2)

    def blur(a):
        a = a.astype(float)
        for axis in (0, 1):
            pad = [(0, 0), (0, 0)]
            pad[axis] = (2, 2)
            a = np.apply_along_axis(
                lambda v: np.convolve(v, kernel, mode="valid"),
                axis,
                np.pad(a, pad, mode="constant"),
            )
        return a

    count = blur(valid)
    return np.divide(
        blur(binary), count, out=np.zeros_like(count), where=count > 0
    ), valid


def predictors(dem):
    from numpy.lib.stride_tricks import sliding_window_view

    if dem.ndim != 2 or min(dem.shape) < 15:
        raise ValueError("small or malformed DEM")
    dz, dx = np.gradient(dem)
    features = [np.hypot(dx, dz), np.abs(dx) + np.abs(dz)]
    for r in (2, 5):
        windows = sliding_window_view(
            np.pad(dem, r, mode="edge"), (2 * r + 1, 2 * r + 1)
        )
        features.extend(
            (
                windows.mean(axis=(-1, -2)) - dem,
                dem - windows.min(axis=(-1, -2)),
                windows.max(axis=(-1, -2)) - dem,
            )
        )
    return np.stack(features, axis=-1)


def components(mask):
    pending = set(zip(*np.where(mask)))
    groups = []
    while pending:
        seed = pending.pop()
        group = 1
        stack = [seed]
        while stack:
            z, x = stack.pop()
            for n in ((z - 1, x), (z + 1, x), (z, x - 1), (z, x + 1)):
                if n in pending:
                    pending.remove(n)
                    stack.append(n)
                    group += 1
        groups.append(group)
    return {"components": len(groups), "largest": max(groups, default=0)}


def prepare(folder, output):
    if output.resolve().is_relative_to(folder.resolve()):
        raise ValueError("write the archive outside the input directory")
    training = {}
    for path in sorted(folder.glob("*.npz")):
        with np.load(path, allow_pickle=False) as raw:
            occ = raw["occurrence"]
            dem = raw["elevation"]
        if occ.shape != dem.shape:
            raise ValueError(f"unaligned DEM in {path}")
        soft, valid = smooth_labels(occ)
        training[path.stem + "_valid"] = valid
        training[path.stem + "_permanent"] = (occ >= 50) & valid
        training[path.stem + "_target"] = np.where(valid, soft, np.nan).astype(
            np.float32
        )
        training[path.stem + "_elevation"] = dem
    if not training:
        raise ValueError("no local source windows")
    np.savez_compressed(output, **training)


def train(folder, holdout, predictions=None):
    datasets = {}
    for path in sorted(folder.glob("*.npz")):
        with np.load(path, allow_pickle=False) as data:
            occ = data["occurrence"]
            dem = data["elevation"].astype(float)
        if occ.shape != dem.shape or not np.isfinite(dem).all():
            raise ValueError(f"unaligned DEM in {path}")
        target, valid = smooth_labels(occ)
        data = predictors(dem)
        datasets[path.stem] = (data, target, valid, occ)
    if holdout not in datasets or len(datasets) < 2:
        raise ValueError("separate training and holdout areas required")
    train_data = [value for name, value in datasets.items() if name != holdout]
    x = np.concatenate([v[0][v[2]] for v in train_data])
    y = np.concatenate([v[1][v[2]] for v in train_data])
    mean = x.mean(axis=0)
    scale = np.maximum(x.std(axis=0), 1.0e-5)
    x = (x - mean) / scale
    prevalence = float(y.mean())
    if not 0 < prevalence < 1:
        raise ValueError("training set lacks a water/land contrast")
    # Balanced, regularized logistic regression with soft water targets. Threshold is frozen before evaluation.
    weights = np.zeros(x.shape[1])
    intercept = 0.0
    for _ in range(180):
        p = 1 / (1 + np.exp(-np.clip(x @ weights + intercept, -40, 40)))
        err = (1 - y) * p / (2 * (1 - prevalence)) - y * (1 - p) / (2 * prevalence)
        weights -= 0.12 * ((x.T @ err) / len(y) + 0.01 * weights)
        intercept -= 0.12 * err.mean()
    h, _, valid, occ = datasets[holdout]
    pred = 1 / (
        1 + np.exp(-np.clip(((h - mean) / scale) @ weights + intercept, -40, 40))
    )
    actual = (occ >= 50) & valid
    detected = (pred >= 0.5) & valid
    if predictions:
        if predictions.resolve().is_relative_to(folder.resolve()):
            raise ValueError("write predictions outside the input directory")
        np.savez_compressed(
            predictions, probability=pred.astype(np.float32), valid=valid, actual=actual
        )
    tp = int((actual & detected).sum())
    fp = int((~actual & detected).sum())
    fn = int((actual & ~detected).sum())
    seasonal = (occ > 0) & (occ < 50)
    return {
        "trainAreas": [n for n in datasets if n != holdout],
        "holdout": holdout,
        "trainCells": len(y),
        "holdoutValid": int(valid.sum()),
        "holdoutUnknown": int((~valid).sum()),
        "tp": tp,
        "fp": fp,
        "fn": fn,
        "IoU": tp / max(1, tp + fp + fn),
        "f1": 2 * tp / max(1, 2 * tp + fp + fn),
        "missedPermanentCells": fn,
        "seasonalCells": int(seasonal.sum()),
        "seasonalFalsePositive": int((detected & seasonal).sum()),
        "truePermanentConnectivity": components(actual),
        "predictedConnectivity": components(detected),
        "baselineAllWetIoU": float(actual.sum() / max(1, valid.sum())),
        "threshold": 0.5,
        "mean": mean.tolist(),
        "scale": scale.tolist(),
        "weights": weights.tolist(),
        "intercept": float(intercept),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("fetch", "prepare", "train"))
    parser.add_argument("folder", type=Path)
    parser.add_argument("--holdout", default="loire")
    parser.add_argument("--output", type=Path)
    parser.add_argument(
        "--predictions",
        type=Path,
        help="write the held-out probability grid and observed labels",
    )
    args = parser.parse_args()
    if args.operation == "fetch":
        fetch(args.folder)
    elif args.operation == "prepare":
        if not args.output:
            parser.error("prepare requires an output .npz")
        prepare(args.folder, args.output)
    else:
        result = json.dumps(
            train(args.folder, args.holdout, args.predictions), indent=2
        )
        if args.output:
            args.output.write_text(result, encoding="utf8")
        else:
            print(result)


if __name__ == "__main__":
    main()
