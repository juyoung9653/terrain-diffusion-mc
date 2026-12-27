"""Verified historical RangeSurvey windows, profile 1 and profile 3 at 30 m per block."""
import base64
import hashlib
import json
import math
from pathlib import Path

import numpy as np


SURVEY = Path(__file__).resolve().parents[3] / "build/realism/completion/candidate"
WINDOWS = {"winter": "sierra", "peaks": "ice", "coast": "coast"}
SIZE = 512
PLAN = "fce7dfb7b262dccdad72eb4a2c476442038d4b12a242a6761388bf943aa0521c"
RUN = "fdae65a1dee4efcfeab723348a8f24b67442339e7c46a00cfc76988481c60395"


def inputs():
    """Paths to include in the review fingerprint, including the pinned manifest reader."""
    return (Path(__file__).resolve(), SURVEY / "plan.json", SURVEY / "run.json",
            *(SURVEY / f"{name}-{profile}.f32" for name in WINDOWS.values() for profile in (1, 3)))


def _read(name, expected):
    data = (SURVEY / name).read_bytes()
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"Changed historical survey file: {name}")
    return data


def _plane(name, results):
    values = np.frombuffer(_read(name, results[name]), dtype=">f4")
    if values.size != SIZE * SIZE or not np.isfinite(values).all():
        raise ValueError(f"Invalid 512x512 survey: {name}")
    # Vectorized simulation.ground_y. Truncate negative bathymetry toward zero,
    # preserve the seabed, and keep the original X-fast, Z-slow sample order.
    meters = np.floor(values).clip(-32768, 32767).astype(np.int32)
    y = (62 + meters // 30).astype("<i2")
    ocean = meters < 0
    y[ocean] = 61 + np.trunc(math.sqrt(10) - np.sqrt(10 - meters[ocean]))
    return base64.b64encode(y).decode("ascii")


def overview():
    plan = json.loads(_read("plan.json", PLAN))
    results = json.loads(_read("run.json", RUN))["results"]
    windows = {row["name"]: row for row in plan["terrain"]}
    if (plan["seed"] != "8984794872968810960" or not {1, 3}.issubset(plan["profiles"])
            or any(windows[key]["size"] != SIZE for key in WINDOWS.values())):
        raise ValueError("Unexpected seed, profile or native window size")
    return {
        label: dict(x0=windows[key]["x"], z0=windows[key]["z"], size=SIZE,
                    before=_plane(f"{key}-1.f32", results), after=_plane(f"{key}-3.f32", results))
        for label, key in WINDOWS.items()
    }
