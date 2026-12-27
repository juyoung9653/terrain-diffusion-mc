"""Select offline decoration checks against a manually recorded technical baseline."""
import argparse
import hashlib
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path[:0] = [str(ROOT), str(ROOT / "tools")]
from biome_review.presets import CAVE_IDS, is_digest
from build_evidence import production_files, sha256
from tools.realism.nature import run

KIND = "vegetation-iteration-only-v1"
PREFIX = "common/" + run.PACKAGE + "/world/ecology/"
TREE = ("NatureTest", "CanopyPolicyTest")
GAME = {PREFIX + name + ".java" for name in ("EcoTreesFeature", "ForestLayers", "EcoGroundcoverFeature")}
CHECKS = {PREFIX + name + ".java": tests for name, tests in {
    "EcoTreesFeature": TREE, "ForestLayers": TREE, "CanopyPolicy": TREE,
    "EcoGroundcoverFeature": ("PlantHabitatTest", "UnderstoryTest", "NatureTest"),
    "Understory": ("UnderstoryTest",),
    "PlantHabitat": ("PlantHabitatTest", "NativePlantHabitatTest"),
    "NativePlantHabitat": ("NativePlantHabitatTest",),
}.items()}


def fingerprint(files):
    # Same serialization as build_evidence.source_fingerprint, with one disk pass.
    return hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()


def record(path, report, files):
    raw = report.read_bytes()
    data = json.loads(raw)
    rows, terrain, census = data["caves"], data["terrain"], data["census"]
    stamp = fingerprint(files)
    artifact = data["current"]["artifactSha256"]
    if (data["schema"] != 1 or not files or data["current"]["sourceFingerprint"] != stamp or not is_digest(artifact)
            or census["fullChunks"] <= 0 or census["outsidePalette"] != {}
            or terrain["matchedTiles"] <= 0 or terrain["changedHeight"] != 0 or terrain["changedRunoffTiles"] != 0
            or len(rows) != len(CAVE_IDS) or {r["biome"] for r in rows} != CAVE_IDS
            or any(any(type(r[k]) is not int for k in ("x", "y", "z", "surfaceY"))
                   or r["surfaceY"] - r["y"] < 16 or r["block"] not in
                   ("minecraft:air", "minecraft:cave_air", "minecraft:water") for r in rows)):
        raise ValueError("기준 보고서의 소스 또는 지하·지형·바이옴 검사가 일치하지 않습니다.")
    with path.open("x", encoding="utf-8") as stream:
        json.dump(dict(kind=KIND, sourceFingerprint=stamp, files=files, artifactSha256=artifact,
                       reportSha256=hashlib.sha256(raw).hexdigest()), stream, sort_keys=True, indent=2)
    print("기술 비교 기준 저장", path)


def compare(base, files, plan=False):
    old = base["files"]
    if not old or base["kind"] != KIND or base["sourceFingerprint"] != fingerprint(old):
        raise ValueError("비교 기준이 손상되었거나 형식이 다릅니다.")
    changed = {k for k in old.keys() | files.keys() if old.get(k) != files.get(k)}
    if not changed:
        print("기준과 같아 재검사를 건너뜁니다.")
        return 0
    print(*sorted(changed), sep="\n")
    if old.keys() != files.keys() or not changed <= CHECKS.keys():
        print("식생 전용 변경 범위를 벗어나 전체 통합 검사가 필요합니다.")
        return 2
    selected = sorted({test for path in changed for test in CHECKS[path]})
    game = sorted(changed & GAME)
    if game:
        print("게임 의존 파일 컴파일", *(Path(k).name for k in game))
    print("선택한 검사", *selected, flush=True)
    if not plan:
        try:
            run.main(selected, game, base.get("artifactSha256"))
        except RuntimeError as exc:
            print(exc, file=sys.stderr)
            return 3
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--record", type=Path, metavar="INDEPENDENT_JSON")
    mode.add_argument("--plan", action="store_true")
    args = parser.parse_args()
    print("반복 확인 전용입니다. 현재 월드 실측·사진 승인·출시 검증에 쓸 수 없습니다.")
    files = {p.relative_to(ROOT).as_posix(): sha256(p) for p in production_files(ROOT)}
    try:
        if args.record:
            record(args.baseline, args.record, files)
            return 0
        return compare(json.loads(args.baseline.read_bytes()), files, args.plan)
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    sys.exit(main())
