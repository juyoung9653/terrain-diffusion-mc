"""Combine only paired, verified photographs, preserving both original player galleries."""
import argparse
from pathlib import Path
import json
import base64
import array
import re
import subprocess
import sys

import run as compare
from biome_review import bundle, contract, gallery, player

HERE = Path(__file__).resolve().parent


def collect(name, folder, profile, criteria, pairs):
    fixture = compare.fixture(name, profile)
    target = folder / f"bundle-p{profile}" / "bundle.json"
    if not target.exists():
        bundle.build(fixture, target.parent)
    contract.validate_bundle(target, compare.ROOT)
    rows = compare.read(target)["images"]
    ordered = gallery.paired_views(rows)
    by_id = {r["id"]: r for r in rows}
    ordered_rows = [by_id[key] for key in ordered]
    captions = []
    for row, pair in zip(ordered_rows, pairs, strict=True):
        match, = (f for f in pair["photos"] if f["profile"] == profile)
        compare.require(row["siteId"] == pair["id"] and row["view"] == pair["view"]
                        and Path(row["path"]).resolve() == Path(match["path"]).resolve()
                        and compare.sha(Path(row["path"])) == match["sha256"], "Different source photograph")
        label = criteria["labels"][row["siteId"]]
        prefix = "기존 지형" if profile == 1 else "새 지형"
        captions.append(f"{prefix} · {label} · X {row['x']}   Z {row['z']}")
    selection = folder / f"photos-p{profile}" / "photos.json"
    if not selection.exists():
        player.present(target, selection.parent, ordered, captions)
    record = compare.read(selection)
    compare.require(record["imageIds"] == ordered and record["captions"] == captions
                    and contract.checked_file(record["bundle"], compare.ROOT) == target,
                    "Different gallery or views")
    page = contract.checked_file(record["gallery"], compare.ROOT)
    photos = re.findall(r'src="data:image/jpeg;base64,([a-zA-Z0-9/+=]+)"', page.read_text(encoding="utf8"))
    compare.require(len(photos) == len(pairs), "Missing full-resolution previews")
    return photos


def sections(site):
    a, b = site["before"]["y"], site["after"]["y"]
    distances = site["distance"]
    count = 0
    for left, right, d in zip(a, b, distances, strict=True):
        if left is None or right is None or d > site["targetDistance"] + .01:
            break
        count += 1
    if count < 2 or distances[count-1] < site["targetDistance"] - 2:
        raise ValueError("Missing saved blocks from camera to target")
    return [a[:count], b[:count]], round(distances[count-1])


def terrain(ranges, name, sight, evidence):
    """Pack native height to nearest metre for orbiting. No textures from game captures."""
    plan = compare.read(ranges / "candidate/plan.json")
    run = ranges / "candidate/run.json"
    compare.require(compare.sha(run) == evidence["modelRunSha256"] and str(plan["seed"]) == evidence["seed"],
                    "Different model and transect inputs")
    hashes = compare.read(run)["results"]
    window, = (w for w in plan["terrain"] if w["name"] == name)
    size = window["size"]
    planes, maxes, lows = [], [], []
    for p in compare.PROFILES:
        path = run.parent / f"{name}-{p}.f32"
        compare.require(compare.sha(path) == hashes[path.name], "Changed native model")
        values = array.array("f", path.read_bytes())
        if sys.byteorder == "little":
            values.byteswap()
        compare.require(len(values) == size * size, "Terrain grid differs")
        z = array.array("h", (round(v) for v in values))
        maxes.append(max(z))
        lows.append(min(z))
        if sys.byteorder != "little":
            z.byteswap()
        planes.append(base64.b64encode(z).decode("ascii"))
    return dict(n=size, planes=planes, peaks=maxes, low=max(0, min(lows)),
                camera=[sight["x"]-window["x"], sight["z"]-window["z"]],
                target=[sight["target"][0]-.5-window["x"], sight["target"][2]-.5-window["z"]])


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("name")
    ap.add_argument("--criteria", type=Path, required=True)
    ap.add_argument("--sections", type=Path, required=True)
    args = ap.parse_args()
    name = compare.client.launch.safe_name(args.name)
    subprocess.run([sys.executable, "-X", "utf8", "-B", str(HERE / "run.py"), "verify", name],
                   cwd=compare.ROOT, check=True)
    folder = compare.WORK / name
    evidence = compare.read(folder / "pairs.json")
    lines = compare.read(args.sections)
    frozen = compare.read(folder / "inputs.json")
    shots = {site["id"]: site for site in frozen["sites"]}
    compare.require(frozen["sites"] == compare.read(args.criteria.parent / "sights.json")
                    and str(evidence["inputs"]["seed"]) == lines["seed"]
                    and evidence["inputs"]["scale"] == lines["scale"], "Photos and sections differ")
    criteria = compare.read(args.criteria)
    pairs = evidence["pairs"]
    views = {p: collect(name, folder, p, criteria, pairs) for p in compare.PROFILES}
    locations = []
    for index in range(0, len(pairs), 2):
        current = pairs[index:index+2]
        key = current[0]["id"]
        compare.require([p["view"] for p in current] == ["aerial", "side"] and current[1]["id"] == key,
                        "Expected aerial then oblique per site")
        section, distance = sections(lines["sites"][key])
        cards = [dict(camera=p["camera"], fov=p["fov"],
                      images=[views[profile][index+i] for profile in compare.PROFILES])
                 for i, p in enumerate(current)]
        model = terrain(args.criteria.parent, lines["sites"][key]["window"], shots[key], lines)
        locations.append(dict(terrain=model, label=criteria["labels"][key], views=cards, section=section,
                              distance=distance, hint=criteria["judgment"][index//2]))
    metadata = dict(sites=locations, seed=str(evidence["inputs"]["seed"]), scale=evidence["inputs"]["scale"],
                    note="두 월드에 저장된 블록에서 사선 카메라와 목표 지점을 잇는 직선을 따라 지표와 수면 높이(Y)를 읽었습니다. 나무와 잎은 제외했습니다. 자연석으로 지은 건물 일부가 포함될 수 있습니다. 높이차는 이 단면만의 결과입니다. 3D 모형은 강과 지표 장식을 놓기 전의 모델 높이를 표시합니다.")
    payload = json.dumps(metadata, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    html = (HERE / "photos.html").read_text(encoding="utf8").replace("__MEASUREMENTS__", payload.replace("<", r"\u003c"))
    out = folder / "comparison.html"
    if out.exists():
        compare.require(out.read_text(encoding="utf8") == html, "Different comparison already exists")
    else:
        with out.open("x", encoding="utf8", newline="\n") as f:
            f.write(html)
    print(out, len(pairs), "views,", out.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
