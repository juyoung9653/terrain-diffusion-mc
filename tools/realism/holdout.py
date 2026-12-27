"""Fix comparison windows from one completed profile-1 coarse survey, before profile 3 runs."""
import argparse
from dataclasses import dataclass
import hashlib
import json
import math
from pathlib import Path
import re
import struct


SIDE = 128
STRIDE = 256  # WorldPipeline coarse cell width, in native model pixels
SIZE = 384
SEPARATION = 16  # coarse cells
FILE = "continent-1.f32"
# Fixed prototypes (mean elevation, mean minus fifth percentile), in metres.
# Give each required class a first pick before looking for a second site.
SLOTS = (
    ("mountain_high_1", "high", 2500, 740),
    ("mountain_low_1", "low", 900, 420),
    ("plain_1", "plain", 230, 55),
    ("mountain_high_2", "high", 3100, 900),
    ("mountain_low_2", "low", 1250, 560),
    ("plain_2", "plain", 450, 80),
    ("coast", "coast", 25, 100),
    ("ocean", "ocean", -2200, 400),
)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_grid(source, seed, origin):
    folder = source.parent if source.name == FILE else source
    plan_bytes = (folder / "plan.json").read_bytes()
    run_bytes = (folder / "run.json").read_bytes()
    plan, run = json.loads(plan_bytes), json.loads(run_bytes)
    if not -(1 << 63) <= seed < 1 << 63 or str(plan["seed"]) != str(seed):
        raise ValueError("시드가 일치하지 않거나 64비트 정수가 아닙니다.")
    if plan["profiles"] != [1] or type(plan["profiles"][0]) is not int or plan["terrain"] != []:
        raise ValueError("프로필 1의 광역 지도만 조사한 자료가 필요합니다.")
    x, z = origin
    cells = plan["coarse"]
    if (len(cells) != 1 or cells[0]["name"] != "continent"
            or any(type(cells[0][k]) is not int or cells[0][k] != v
                   for k, v in (("x", x), ("z", z), ("size", SIDE)))
            or any(abs(edge * STRIDE) > 30_000_000 for edge in (x, z, x + SIDE, z + SIDE))):
        raise ValueError("광역 지도의 시작 좌표 또는 128×128 격자를 확인하세요.")
    log = run["summary"].splitlines()
    if ("coarse continent 1" not in log or not re.search(r"^backend \S+ native meters=30\.0 halo=\d+$", log[-1])
            or set(run["results"]) != {FILE}):
        raise ValueError("완료 기록에서 프로필 1 전용 지도와 30m 해상도를 확인할 수 없습니다.")
    raw = (folder / FILE).read_bytes()
    if len(raw) != 4 * 4 * SIDE * SIDE or sha(raw) != run["results"][FILE]:
        raise ValueError("광역 지도의 크기나 파일 해시가 완료 기록과 다릅니다.")
    n = SIDE * SIDE
    # RangeSurvey writes four big-endian planes. Climate is never a selection input.
    means = struct.unpack_from(f">{n}f", raw)
    p5 = struct.unpack_from(f">{n}f", raw, n * 4)
    if not all(map(math.isfinite, means)) or not all(map(math.isfinite, p5)):
        raise ValueError("해발고도 자료에 유효하지 않은 수가 있습니다.")
    return means, p5, dict(planSha256=sha(plan_bytes), runSha256=sha(run_bytes), gridSha256=sha(raw))


@dataclass(frozen=True)
class Cell:
    x: int
    z: int
    height: float
    p5: float
    neighbors: int

    @property
    def relief(self):
        return self.height - self.p5

    def kind(self):
        if self.relief < 0:
            return None
        if self.neighbors == 8 and self.p5 > 30:
            if self.height >= 1600 and self.relief >= 520:
                return "high"
            if 500 <= self.height < 1600 and self.relief >= 280:
                return "low"
            if 90 <= self.height <= 600 and 20 <= self.relief <= 100:
                return "plain"
        if 2 <= self.neighbors <= 6 and 0 < self.height <= 125 and self.p5 <= 0:
            return "coast"
        if self.neighbors == 0 and self.height <= -1000:
            return "ocean"
        return None


def choose(means, p5, origin):
    candidates = {kind: [] for _, kind, _, _ in SLOTS}
    for row in range(1, SIDE - 1):
        for col in range(1, SIDE - 1):
            i = row * SIDE + col
            land = sum(means[i + dr * SIDE + dc] > 0
                       for dr in (-1, 0, 1) for dc in (-1, 0, 1) if dr or dc)
            cell = Cell(origin[0] + col, origin[1] + row, means[i], p5[i], land)
            kind = cell.kind()
            if kind:
                candidates[kind].append(cell)

    picked, windows, decisions = [], [], []
    for name, kind, h, gap in SLOTS:
        options = [c for c in candidates[kind] if all(
            (c.x - prev.x) ** 2 + (c.z - prev.z) ** 2 >= SEPARATION ** 2 for prev in picked)]
        decision = dict(name=name, kind=kind, targetMean=h, targetRelief=gap,
                        eligible=len(candidates[kind]), separated=len(options))
        decisions.append(decision)
        if not options:
            decision["reason"] = "거리 조건을 만족하는 후보 없음" if candidates[kind] else "높이·주변 육지 조건에 맞는 후보 없음"
            continue
        cell = min(options, key=lambda c: (abs(c.height - h) + 2 * abs(c.relief - gap), c.z, c.x))
        picked.append(cell)
        decision.update(coarseX=cell.x, coarseZ=cell.z, mean=cell.height, p5=cell.p5,
                        relief=cell.relief, landNeighbors=cell.neighbors)
        # Even-size native window centred on the selected coarse cell, including negative coordinates.
        offset = (STRIDE - SIZE) // 2
        windows.append(dict(name=name, x=cell.x * STRIDE + offset, z=cell.z * STRIDE + offset, size=SIZE))
    kinds = [cell.kind() for cell in picked]
    enough = ("high" in kinds and "low" in kinds and kinds.count("high") + kinds.count("low") >= 3
              and kinds.count("plain") == 2)
    return windows, dict(coreReady=enough, minDistanceCells=SEPARATION,
                         missing=[d["name"] for d in decisions if "reason" in d], slots=decisions)


def freeze(source, seed, origin, output):
    means, p5, evidence = read_grid(source, seed, origin)
    terrain, selection = choose(means, p5, origin)
    selection.update(version=1, sourceProfile=1, origin=list(origin), side=SIDE, stride=STRIDE, **evidence)
    plan = dict(seed=str(seed), profiles=[1, 3], coarse=[], terrain=terrain, seams=True, selection=selection)
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("x", encoding="utf8") as stream:
        json.dump(plan, stream, indent=2, ensure_ascii=False, allow_nan=False)
        stream.write("\n")
    return plan


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Survey folder or its continent-1.f32")
    parser.add_argument("--seed", required=True, type=int)
    parser.add_argument("--origin", nargs=2, type=int, default=(-64, -64), metavar=("X", "Z"))
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        plan = freeze(args.source, args.seed, args.origin, args.output)
    except (OSError, ValueError, KeyError, TypeError) as exc:
        parser.error(str(exc))
    print(f"비교 구역 {len(plan['terrain'])}곳을 기록했습니다.")
    for slot in plan["selection"]["slots"]:
        if "reason" in slot:
            print(slot["name"], slot["reason"])
    if not plan["selection"]["coreReady"]:
        print("산지와 평지 대조구가 부족합니다. 이번 결과만으로 두 종류를 비교하기 어렵습니다.")


if __name__ == "__main__":
    main()
