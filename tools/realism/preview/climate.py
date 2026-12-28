"""Attach independent-climate diagnostics to archived 30 m relief and range views.

Each before/after plane is Base64 over interleaved unsigned bytes in X-fast order,
with fields [temperature, moisture, snow, substrate, tree cover].
Temperature is round(2 * Celsius) + 128, moisture is round(127.5 * moisture).
Snow and tree cover span 0..255. The fourth byte is the modelled surface
(0 mixed soil, 16 gravel, 32 sand, 64 moraine, 128 ice, 192 firn, 255 rock). legacyTemperature
is the former half-degree temperature alone, evaluated on the same after heights.
No game, saved block, model or new terrain generation is involved.
"""
import argparse
import base64
import io
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.realism.preview import relief, wide

PIPELINE = ("FastNoiseLite BroadEcologyClimate RealisticTerrain RegionalStrata BiomeClassifier EcologyClassifier "
            "ShoreContext ShoreClassifier WetlandEcology WetlandTerrain MacroBiomeContext ElevationDetail "
            "TerralithBiomeClassifier").split()
ECOLOGY = ("CliffProfile", "Hillslope", "GlacialSurface", "FeatureEcologyMath")
FIELDS = 5


def sources():
    return (*(relief.PIPELINE / (k + ".java") for k in PIPELINE),
            *(relief.WORLD / "ecology" / (k + ".java") for k in ECOLOGY),
            HERE / "ClimateWindow.java", HERE / "climate.java")


def inputs():
    """Include the caller's actual relief JSON alongside this list in the stage key."""
    survey, fill = relief.SURVEY, relief.FILL
    return (*sources(), Path(__file__).resolve(), HERE / "relief.py", relief.SIGHTS,
            relief.WORLD / "ecology/WeatheredSurface.java", relief.WORLD / "ecology/EcoSurfaceFeature.java",
            *wide.inputs(), *(survey / f"continent-{p}.f32" for p in (1, 3)),
            fill / "plan.json", fill / "run.json",
            *(folder / f"{name}-input.f32" for folder, names in
              ((survey, ("ice", "sierra")), (fill, ("coast", "basin"))) for name in names),
            *(fill / f"{name}-3.f32" for name in ("coast", "basin")))


def check_y(values, y):
    # Match simulation.ground_y, including the non-linear submerged floor.
    metres = np.floor(values).clip(-32768, 32767).astype(np.int32)
    expected = 62 + metres // 30
    ocean = metres < 0
    expected[ocean] = 61 + np.trunc(np.sqrt(10.) - np.sqrt(10 - metres[ocean]))
    if not np.array_equal(expected.ravel(), y):
        raise ValueError("Climate heights and preview block heights differ")


def prepare(data):
    plan, run, halo, meta = relief.capture(relief.SURVEY)
    fill, other, border, extra = relief.capture(relief.FILL)
    surveys = {relief.relative(relief.SURVEY): meta, relief.relative(relief.FILL): extra}
    if (meta["planSha256"] != wide.PLAN or meta["surveySha256"] != wide.RUN
            or data["surveys"] != surveys or run["models"] != other["models"]
            or border != halo or data["halo"] != halo or data["seed"] != str(relief.SEED)
            or data["profile"] != 3 or data["scale"] != 1 or data["metresPerBlock"] != 30
            or data["seaY"] != 62 or data["seaLevel"] != 63 or data["kind"] != "native-relief-replay"
            or data["settings"] != dict(zip(relief.SETTINGS, relief.DEFAULT))
            or data["kernelSha256"] != run["sources"]["RealisticTerrain.java"]
            or any(run["sources"][name] != other["sources"][name] for name in
                   ("RealisticTerrain.java", "MountainRelief.java", "WorldPipeline.java"))):
        raise ValueError("Mismatched climate survey, model, seed or resolution")
    coarse, = plan["coarse"]
    stream = io.BytesIO()
    stream.write(struct.pack(">q3i", relief.SEED, coarse["x"], coarse["z"], coarse["size"]))
    for profile in (1, 3):
        name = f"continent-{profile}.f32"
        stream.write(wide._read(name, run["results"][name]))
    jobs = []
    windows = [(folder, results, row) for folder, results, rows in (
        (relief.SURVEY, run["results"], plan["terrain"]),
        (relief.FILL, other["results"], fill["terrain"])) for row in rows]
    cameras = {s["id"]: s for s in json.loads(relief.SIGHTS.read_bytes())}
    if cameras.keys() != data["sites"].keys():
        raise ValueError("Different climate camera set")
    n = relief.WIDTH
    for label, camera in cameras.items():
        site = data["sites"][label]
        expected, job = relief.prepare(camera, windows, halo)
        if (not job or expected["covered"] != n*n or any(expected[k] != site[k]
                for k in expected.keys() - {"rawY", "metres", "groundY", "baselineY"})):
            raise ValueError(f"Unknown or shifted climate window: {label}")
        size = n + 2*halo
        raw = np.frombuffer(job, ">f4", 3*size*size, 16).reshape(3, size, size)[:, halo:-halo, halo:-halo]
        after = np.asarray(site["metres"], dtype=">f4")
        if (after.shape != (n*n,) or not np.isfinite(raw).all() or not np.isfinite(after).all()
                or after.tobytes() != job[-4*n*n:]):
            raise ValueError(f"Missing or altered model surface: {label}")
        check_y(raw[0], site["rawY"])
        check_y(after, site["groundY"])
        x, z = site["x0"], site["z0"]
        jobs.append(("relief", label, x, z, n))
        stream.write(struct.pack(">3i?", x, z, n, True))
        stream.write(raw.tobytes())
        stream.write(after.tobytes())
    by_name = {w["name"]: w for w in plan["terrain"]}
    for label, key in wide.WINDOWS.items():
        w = by_name[key]
        x, z, n = w["x"], w["z"], w["size"]
        jobs.append(("wide", label, x, z, n))
        stream.write(struct.pack(">3i?", x, z, n, False))
        for profile in (1, 3):
            name = f"{key}-{profile}.f32"
            stream.write(wide._read(name, run["results"][name]))
    return jobs, stream.getvalue()


def generate(relief_payload):
    jobs, payload = prepare(relief_payload)
    java = relief.java_bin()
    with tempfile.TemporaryDirectory(prefix="td-climate-") as work:
        subprocess.run([java / "javac", "--release", "21", "-encoding", "UTF-8", "-proc:none",
                        "-cp", work, "-d", work, *sources()], check=True)
        raw = subprocess.check_output([java / "java", "-Xmx384m", "-cp", work,
            "com.github.xandergos.terraindiffusionmc.world.ecology.ClimatePreview", str(len(jobs))],
            input=payload)
    result = dict(schema=1, seed=relief_payload["seed"], fields=FIELDS, relief={}, wide={},
                  inputSha256=relief.sha(payload))
    rows = io.BytesIO(raw)
    for group, label, x, z, n in jobs:
        site = result[group][label] = dict(x0=x, z0=z, size=n)
        for field in ("before", "after", "legacyTemperature"):
            count = n*n*(1 if field == "legacyTemperature" else FIELDS)
            values = rows.read(count)
            if len(values) != count:
                raise ValueError("Short climate output")
            site[field] = base64.b64encode(values).decode("ascii")
    if rows.read(1):
        raise ValueError("Trailing climate output")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--relief", type=Path, default=relief.OUTPUT)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = generate(json.loads(args.relief.read_bytes()))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8") as out:
        json.dump(result, out, separators=(",", ":"))
