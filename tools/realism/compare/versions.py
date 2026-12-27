"""Build an offline comparison of the three matched 'prior' terrain surfaces."""
import argparse
import array
import base64
import hashlib
import json
import math
from pathlib import Path
import re
import sys


HERE = Path(__file__).resolve().parent
RANGES = HERE.parents[2] / "build/realism/ranges"
SEED = "8984794872968810960"
WINDOW = dict(name="prior", x=2600, z=224, size=384)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def read_pair(folder):
    plan = json.loads((folder / "plan.json").read_bytes())
    raw_receipt = (folder / "run.json").read_bytes()
    run = json.loads(raw_receipt)
    windows = [s for s in plan["terrain"] if s["name"] == "prior"]
    if str(plan["seed"]) != SEED or windows != [WINDOW] or plan["profiles"] != [1, 3]:
        raise ValueError(f"시드나 구역이 일치하지 않습니다. {folder}")
    required = {"pipeline_data.json", "world_pipeline_config.json", "coarse_model.onnx",
                "base_model.onnx", "decoder_model_fp16.onnx"}
    if set(run["models"]) != required or any(not re.fullmatch("[0-9a-f]{64}", v) for v in run["models"].values()):
        raise ValueError(f"모델 기록이 불완전합니다. {folder}")
    summary = run["summary"].splitlines()
    if (not re.fullmatch(r"backend CUDA native meters=30\.0 halo=\d+", summary[-1])
            or [line.split()[2] for line in summary if line.startswith("native prior ")] != ["1", "3"]):
        raise ValueError(f"모델 실행 기록과 해상도를 확인하세요. {folder}")
    grids = []
    for profile in plan["profiles"]:
        name = f"prior-{profile}.f32"
        data = (folder / name).read_bytes()
        if len(data) != 4 * WINDOW["size"] ** 2 or digest(data) != run["results"][name]:
            raise ValueError(f"저장된 높이 자료가 바뀌었습니다. {folder / name}")
        grids.append(data)
    return run["models"], digest(raw_receipt), grids


def layer(data):
    elevations = array.array("f", data)
    if sys.byteorder == "little":
        elevations.byteswap()
    if not all(map(math.isfinite, elevations)) or min(elevations) < 0:
        raise ValueError("지표 높이를 확인하세요.")
    # A decimetre display grid keeps the offline page small. Statistics and
    # the location of the high point always use the unrounded model samples.
    packed = array.array("H", (round(v * 10) for v in elevations))
    if sys.byteorder != "little":
        packed.byteswap()
    peak = max(elevations)
    return dict(low=min(elevations), peak=peak, peakIndex=elevations.index(peak),
                sha256=digest(data), height=base64.b64encode(packed).decode("ascii"))


def build(ranges, output):
    models, old_run, (base, prior) = read_pair(ranges / "before")
    current_models, new_run, (control, revised) = read_pair(ranges / "candidate")
    if models != current_models or base != control:
        raise ValueError("두 조사에서 모델 또는 기존 지형의 높이가 달라 비교할 수 없습니다.")
    data = dict(seed=SEED, **WINDOW, spacing=30, models=models, runs=[old_run, new_run],
                layers=list(map(layer, (base, prior, revised))))
    page = (HERE / "versions.html").read_text(encoding="utf8")
    if page.count("__SURFACES__") != 1:
        raise ValueError("잘못된 화면 양식입니다.")
    text = page.replace("__SURFACES__", json.dumps(data, separators=(",", ":"), allow_nan=False))
    with output.open("x", encoding="utf8", newline="\n") as out:
        out.write(text)
    for name, grid in zip(("기존 지형", "지난 시안", "이번 시안"), data["layers"]):
        print(f"{name} 최고점 {grid['peak']:,.1f}m · 높이 차이 {grid['peak'] - grid['low']:,.1f}m")
    print(output, output.stat().st_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ranges", type=Path, default=RANGES)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    build(args.ranges, args.output or args.ranges / "versions.html")
