"""같은 곳에 만든 두 시험 월드를 3D 블록으로 비교합니다. 게임을 실행하지 않습니다."""
from __future__ import annotations

import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path[:0] = [str(ROOT / "tools"), str(ROOT)]
from biome_review import contract, simulation
from build_evidence import input_fingerprint, source_fingerprint
from tools.realism.preview import block_view, climate as weather, forest as trees, profile_blocks, relief as terrain, wide

OUT = ROOT / simulation.BASE
PREVIEW = HERE / "preview"
STAGES = ("blocks", "forest", "relief")
# Final pre-climate run. Its seed, surface, policy sources and comparison inputs
# are checked by forest.climate_reference before any trees are reused.
REFERENCE = Path("reviews/76bf7e9f6a6c3039b822/review.json")
REGIONAL = Path("regional-climate")
CLASSIFIER = (simulation.PACKAGE / "pipeline/EcologyClassifier.java").as_posix()
N = 144


def encoded(obj):
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False, allow_nan=False, sort_keys=True)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def subset(obj, keys):
    return {k: obj[k] for k in keys.split() if k in obj}


def render_html(blocks, forest, relief, climate=None):
    """Embed only visible data. All validation inputs remain in the local record."""
    doc = (PREVIEW / "viewer.html").read_text(encoding="utf-8")
    js = (PREVIEW / "viewer.js").read_text(encoding="utf-8")
    if doc.count("__SCENE_DATA__") != 1 or doc.count("__RENDERER__") != 1 or "</script" in js.lower():
        raise ValueError("Invalid viewer template")
    surface = {}
    land = {}
    for name, site in blocks["sites"].items():
        view = subset(site, "x z x0 z0 mask")
        for phase in ("old", "new"):
            view[phase] = subset(site[phase], "ground material half groundSnow top snow leaves logs forestCounts")
        surface[name] = view
        land[name] = subset(relief["sites"][name], "covered rawY groundY")
    ranges = wide.overview()
    if climate is not None:
        validate_climate(climate, relief, ranges)
    payload = dict(climate=climate, wide=ranges, blocks=dict(subset(blocks, "size seed palette"), sites=surface),
                   forest=subset(forest, "palette sites"), relief=dict(seaY=relief["seaY"], sites=land))
    return doc.replace("__RENDERER__", js).replace("__SCENE_DATA__", encoded(payload).replace("<", "\\u003c"))


def write_once(path, data):
    if path.exists():
        if path.read_bytes() != data:
            raise ValueError(f"이미 저장한 비교 자료가 바뀌었습니다. {path}")
        return
    path.parent.mkdir(exist_ok=True, parents=True)
    with path.open("xb") as stream:
        stream.write(data)


def stage_key(name, files, blocks=None):
    """A change to the viewer must not invoke javac, the game or the model."""
    script = PREVIEW / (name + ".py")
    if name == "blocks":
        paths = [script, OUT / "independent.json", OUT / "canopy.json",
                 HERE / "evidence/scan.py", HERE / "evidence/independent.py", HERE / "evidence/lake_extent.py",
                 ROOT / "tools/ecology/compare_saved_vegetation.py", ROOT / "tools/biome_iteration/measure.py"]
        # The original dual-world extraction is strict about the closed worlds.
        # For repeats, hash just the regions actually read, not the entire worlds.
        for ref in (blocks or {}).get("inputs", {}).values():
            base = ROOT / "build/chunk-profile" / ref["run"]
            save = base / "saves/chunk-profile"
            paths.extend([base / "receipt.json", save / "level.dat"])
            paths.extend(save / "region" / f for f in ref["regions"])
    elif name == "climate":
        paths = (*weather.inputs(), files["relief"])
    elif name == "forest":
        stream = io.BytesIO()
        model_inputs = trees.prepare(stream, blocks)
        paths = [script, *trees.rules_files(), HERE / "evidence/lake_extent.py",
                 *(ROOT / p for p in simulation.ALLOWED), files["blocks"]]
        if "climate" in files:
            ref = OUT / REFERENCE
            identity = json.loads(ref.read_bytes())
            paths.extend((ref, OUT / REGIONAL / ("sources-" + identity["sourceFingerprint"][:10] + ".zip"),
                          *(Path(identity["files"][k]["path"]) for k in ("baseline", "forest", "blocks"))))
        return digest(stream.getvalue() + encoded(model_inputs).encode() + input_fingerprint(ROOT, tuple(paths)).encode())
    else:
        paths = [script, PREVIEW / "reliefReplay.java", terrain.KERNEL, terrain.STRATA, terrain.SIGHTS,
                 terrain.WORLD / "HeightConverter.java", terrain.WORLD / "OceanDepthProfile.java"]
        for source in (terrain.SURVEY, terrain.FILL):
            paths.extend((source / "plan.json", source / "run.json"))
        if files[name].is_file():
            sites = json.loads(files[name].read_bytes())["sites"]
            for site in sites.values():
                paths.extend(ROOT / site[k] for k in ("inputFile", "baselineFile") if site[k])
    return input_fingerprint(ROOT, tuple(paths))


def run_stage(name, path):
    command = [sys.executable, "-X", "utf8", "-B", str(PREVIEW / (name + ".py"))]
    if name == "forest" and path.parent == OUT / REGIONAL:
        command.extend(["--compare-climate", str(OUT / REFERENCE)])
    elif name == "climate":
        command.extend(["--relief", str(OUT / "relief.json")])
    # Publish a complete stage only after a successful process and JSON parse.
    with tempfile.TemporaryDirectory(dir=OUT, prefix="preview-") as temp:
        result = Path(temp) / path.name
        p = subprocess.run([*command, "--output", str(result)], cwd=ROOT, stdout=subprocess.PIPE)
        if p.returncode:
            sys.stderr.buffer.write(p.stdout)
            raise SystemExit(p.returncode)
        json.loads(result.read_bytes())
        result.replace(path)


def inputs(refresh, regional=False):
    files = {name: OUT / (name + ".json") for name in STAGES}
    if regional:
        (OUT / REGIONAL).mkdir(parents=True, exist_ok=True)
        files["forest"] = OUT / REGIONAL / "forest.json"
        files["climate"] = OUT / REGIONAL / "climate.json"
    memo = OUT / "preview-cache.json"
    prior = json.loads(memo.read_bytes()) if memo.is_file() else {}
    def compute(chain):
        # Forest replay consumes the verified blocks. The local climate reads
        # corrected terrain only. Each lane publishes to its own paths.
        results = {}
        for name in chain:
            path = files[name]
            mark = time.perf_counter()
            row = prior.get(name, {})
            raw = path.read_bytes() if path.is_file() else None
            cached = name not in refresh and raw and row.get("output") == digest(raw)
            blocks = results["blocks"][0] if name == "forest" else None
            key = None
            if cached:
                value = json.loads(raw)
                key = stage_key(name, files, value if name == "blocks" else blocks)
                cached = row["inputs"] == key
            if not cached:
                if name in ("forest", "climate") and key is None:
                    key = stage_key(name, files, blocks)
                run_stage(name, path)
                raw = path.read_bytes()
                value = json.loads(raw)
                final = stage_key(name, files, value if name == "blocks" else blocks)
                if name in ("forest", "climate") and key != final:
                    raise ValueError(f"{name} 계산 중 입력이 바뀌었습니다.")
                key = final
            results[name] = value, dict(inputs=key, output=digest(raw)), bool(cached), time.perf_counter()-mark
        return results

    if regional and (os.cpu_count() or 1) >= 4:
        with ThreadPoolExecutor(max_workers=2) as workers:
            vegetation = workers.submit(compute, ("blocks", "forest"))
            landscape = workers.submit(compute, ("relief", "climate"))
            results = {**vegetation.result(), **landscape.result()}
    else:
        results = compute(tuple(files))
    data, stamps = {}, {}
    for name, (value, stamp, reused, duration) in results.items():
        data[name], stamps[name] = value, stamp
        print(name, "재사용" if reused else "새로 계산", f"{duration:.2f}초", flush=True)
    if stamps != prior:
        with tempfile.TemporaryDirectory(dir=OUT, prefix="preview-") as temp:
            staged = Path(temp) / memo.name
            staged.write_text(encoded(stamps), encoding="utf-8")
            staged.replace(memo)
    return files, data, stamps


def validate_climate(climate, relief, ranges):
    if (climate["schema"] != 1 or climate["seed"] != relief["seed"]
            or climate["fields"] != 5 or not isinstance(climate["inputSha256"], str)):
        raise ValueError("기후와 지형의 입력이 다릅니다.")
    for group, sites in (("wide", ranges), ("relief", relief["sites"])):
        if sites.keys() != climate[group].keys():
            raise ValueError("기후와 지형을 계산한 장소가 다릅니다.")
        for name, scene in sites.items():
            cols = climate[group][name]
            size = scene["size"] if group == "wide" else N
            if (cols["size"] != size or cols["x0"] != scene["x0"] or cols["z0"] != scene["z0"]
                    or any(len(base64.b64decode(cols[k], validate=True)) != size*size*fields
                           for k, fields in (("before", 5), ("after", 5), ("legacyTemperature", 1)))):
                raise ValueError(f"{group}/{name} 기온 자료의 크기나 위치가 다릅니다.")


def validate_scene(blocks, forest, relief, climate=None):
    """Reject incomplete geometry even for a non-release experiment."""
    if (blocks["size"] != N or forest["size"] != N or not blocks["seed"] == forest["seed"] == relief["seed"]
            or set(blocks["sites"]) != simulation.SITES or set(relief["sites"]) != simulation.SITES
            or set(forest["sites"]) != {"winter", "basin"}):
        raise ValueError("장소 또는 시드가 서로 다릅니다.")
    if climate is not None:
        if (forest.get("kind") != "regional-climate-forest-comparison"
                or forest["reference"]["reviewSha256"] != digest((OUT / REFERENCE).read_bytes())):
            raise ValueError("숲을 비교한 기준이 다릅니다.")
    for k, site in blocks["sites"].items():
        r = relief["sites"][k]
        if (r["covered"] != N*N or r["width"] != N or r["height"] != N
                or (r["x0"], r["z0"]) != (site["x0"], site["z0"]) or len(site["mask"]) != N*N
                or any(len(r[f]) != N*N or None in r[f] for f in ("rawY", "groundY"))):
            raise ValueError(f"{k} 지형이 비었거나 좌표가 다릅니다.")
        for phase in ("old", "new"):
            record = site[phase]
            if (any(len(record[f]) != N*N for f in ("ground", "material", "half", "groundSnow", "top", "snow"))
                    or min(record["material"]) < 0 or max(record["material"]) >= len(blocks["palette"])):
                raise ValueError(f"{k} 표면을 읽을 수 없습니다.")
        for view, palette in ([(site[phase], blocks["palette"]) for phase in ("old", "new")] +
                              [(v, forest["palette"]) for v in forest["sites"].get(k, {}).values()]):
            for field in ("leaves", "logs"):
                points = view[field]
                if (len(points) % 3 or any(i < 0 or i >= N*N for i in points[::3])
                        or any(i < 0 or i >= len(palette) for i in points[2::3])):
                    raise ValueError(f"{k} 나무 블록을 읽을 수 없습니다.")


def candidate():
    from build_evidence import production_files, sha256
    previous = json.loads((OUT / "vegetation-base.json").read_bytes())["files"]
    current = {p.relative_to(ROOT).as_posix(): sha256(p) for p in production_files(ROOT)}
    changed = {k for k in previous.keys() | current.keys() if previous.get(k) != current.get(k)}
    return simulation.fingerprint(current), changed


def reuse_draft(review, source, tools, stamps):
    """Reuse the exact HTML only. This quick path is never used to approve or release it."""
    row = json.loads(review.read_bytes())
    if (row.get("kind") != "simulation-review" or row.get("sourceFingerprint") != source
            or row.get("toolsFingerprint") != tools or row.get("coverageGaps") != []):
        raise ValueError("기존 모형의 검토 기록이 바뀌었습니다.")
    files = row["files"]
    for name in ("blocks", "forest", "relief", "html", "independent", "baseline", "canopy"):
        path = contract.checked_file(files[name], ROOT)
        if name in STAGES and (files[name]["sha256"] != stamps[name]["output"]
                               or path != review.parent / f"{name}.json"):
            raise ValueError(f"{name} 자료가 화면과 다릅니다.")
        if name == "html" and path != review.with_suffix(".html"):
            raise ValueError("검토 화면의 경로가 다릅니다.")


def experiment_record(source, tools, extra, stamps, html):
    # An experiment never acts as an approved player review or a launcher receipt.
    return dict(kind="regional-climate-preview", schema=1, sourceFingerprint=source,
                toolsFingerprint=tools, inputs=stamps, reference=extra, htmlSha256=contract.digest(html))


def probe_summary(run, source):
    """Shortlist only. The extractor verifies the selected pair against the actual saves."""
    phases = []
    commands = []
    for prefix, phase in (("fresh-", "fresh"), ("", "restart")):
        stamp = json.loads((run / (prefix + "validation-evidence.json")).read_bytes())
        if (stamp["sourceFingerprint"] != source or stamp["success"] is not True
                or stamp["processExit"] != 0 or stamp["probeStatus"] != "success"):
            return None
        data = json.loads((run / "world" / f"surface-{phase}.json").read_bytes())
        if (data["success"] is not True or data["phase"] != phase or data["naturalProfile"] not in profile_blocks.DEFAULT_PAIR
                or data.get("geologyPoints") != list(profile_blocks.SITES.values())):
            return None
        phases.append(data)
        # Different witness lists can request the same tiles. Keep a newer
        # single-sided run from hiding the last usable pair.
        commands.append([arg for arg in stamp["command"] if not arg.startswith("-PtdSurfaceDir=")])
    fresh, restart = phases
    manifest = json.loads((run / "input-manifest.json").read_bytes())
    if any(row.get("habitatRevision", 0) != 0 for row in (manifest, fresh, restart)):
        return None  # Habitat trials need an explicit pair of profile 6 runs.
    if not all(fresh[k] == restart[k] == manifest[k] for k in ("naturalProfile", "seed", "scale")):
        return None
    # The profile changes the preset hash. Keep every other mod, model and setting.
    del manifest["naturalProfile"], manifest["sha256"][profile_blocks.PRESET]
    manifest.pop("habitatRevision", None)
    key = encoded([manifest, commands, fresh["order"], restart["order"]])
    return restart["naturalProfile"], key, datetime.fromisoformat(stamp["finished"]).timestamp()


def latest_pair():
    """Use the current profile and its immediate predecessor, never an unrelated experiment."""
    source = source_fingerprint(ROOT)
    previous, current = profile_blocks.DEFAULT_PAIR
    runs = {previous: {}, current: {}}
    for path in (ROOT / "build/structure-density").glob("*/fresh-validation-evidence.json"):
        try:
            candidate = probe_summary(path.parent, source)
        except (OSError, ValueError, KeyError, TypeError):
            continue  # An unfinished or unrelated diagnostic is not a candidate.
        if candidate:
            profile, key, finished = candidate
            row = (finished, path.parent)
            runs[profile][key] = max(row, runs[profile].get(key, row))
    common = runs[previous].keys() & runs[current].keys()
    if not common:
        raise ValueError("현재 코드로 같은 곳을 조사한 설정 5와 6의 새 월드·재시작 검사 결과가 없습니다.")
    key = max(common, key=lambda k: (runs[current][k], runs[previous][k]))
    return runs[previous][key][1], runs[current][key][1]


def compare_blocks(pair):
    before, after = pair or latest_pair()
    blocks = profile_blocks.collect(before, after)
    page = block_view.render_html(blocks).encode("utf-8")
    record = dict(kind="profile-block-preview", schema=1, sourceFingerprint=blocks["sourceFingerprint"],
                  profiles=blocks["profiles"], seed=blocks["seed"], scale=blocks["scale"],
                  inputs=blocks["inputs"], htmlSha256=digest(page))
    if "habitatRevisions" in blocks:
        record["habitatRevisions"] = blocks["habitatRevisions"]
    raw = encoded(record).encode("utf-8")
    folder = OUT / "reviews" / digest(raw)[:20]
    html = folder / "review.html"
    write_once(html, page)
    write_once(folder / "experiment.json", raw)
    old, new = blocks["profiles"]
    if "habitatRevisions" in blocks:
        print(f"설정 6 기존 {before.name} → 설정 6 생태 개선안 {after.name} · 저장한 블록 비교 실험")
    else:
        print(f"설정 {old} {before.name} → 설정 {new} {after.name} · 저장한 블록 비교 실험")
    print("3D 블록 화면", html.relative_to(ROOT))
    return 0


def main(argv=None, *, prog=None):
    parser = argparse.ArgumentParser(prog=prog, description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--pair", nargs=2, type=Path, metavar=("BEFORE", "AFTER"),
                      help="설정 3~6 중 이웃한 두 설정 또는 설정 6의 기존 월드와 생태 개선안 폴더를 순서대로 지정합니다.")
    mode.add_argument("--climate", action="store_true", help="기존 기후·숲 실험을 실행합니다.")
    parser.add_argument("--refresh", choices=(*STAGES, "climate"), action="append", default=[],
                        help="기후·숲 실험에서 지정한 단계를 다시 계산합니다. 여러 번 쓸 수 있습니다.")
    args = parser.parse_args(argv)
    if args.pair and args.refresh:
        parser.error("--refresh는 기후·숲 실험에서만 쓸 수 있습니다.")
    if not args.climate and not args.refresh:
        try:
            return compare_blocks(args.pair)
        except (OSError, ValueError, KeyError, TypeError) as exc:
            reason = str(exc)
            if not isinstance(exc, ValueError) or reason.partition(":")[0].isascii():
                reason = "저장된 시험 자료를 읽을 수 없거나 현재 코드와 다릅니다."
            parser.exit(2, f"{reason}\n검사를 마친 두 시험 폴더를 --pair 기존폴더 비교폴더로 지정하세요.\n")
    start = time.perf_counter()
    required = [OUT / name for name in ("vegetation-base.json", "canopy.json", "independent.json")]
    required.extend(folder / name for folder in (terrain.SURVEY, terrain.FILL) for name in ("plan.json", "run.json"))
    missing = [p.relative_to(ROOT).as_posix() for p in required if not p.is_file()]
    if missing:
        parser.error("저장된 비교 자료가 필요합니다. tools/realism/README.md를 확인하세요. " + ", ".join(missing))
    source, changed = candidate()
    tools = input_fingerprint(ROOT, simulation.TOOLS)
    regional = CLASSIFIER in changed
    if regional and not (OUT / REFERENCE).is_file():
        parser.error("기존 기후와 비교할 숲 자료가 필요합니다. " + str(OUT / REFERENCE))
    files, data, stamps = inputs(args.refresh, regional=regional)
    extra = input_fingerprint(ROOT, (*wide.inputs(), OUT / "vegetation-base.json"))
    fingerprint = digest(encoded([source, tools, stamps, extra]).encode())[:20]
    folder = OUT / "reviews" / fingerprint
    review, html = folder / "review.json", folder / "review.html"
    experiment = folder / "experiment.json"
    meets_goal = regional or trees.matches_winter_goal(data["forest"]["sites"])
    eligible = bool(changed) and changed <= simulation.ALLOWED and meets_goal
    if not meets_goal:
        print("경고. 겨울 숲 증가와 강풍 지대·분지 보존 조건을 모두 충족하지 못했습니다.")
    reuse = not args.refresh and (review.is_file() if eligible else regional and experiment.is_file())
    if reuse:
        if regional:
            previous = json.loads(experiment.read_bytes())
            if previous != experiment_record(source, tools, extra, stamps, html):
                raise ValueError("기존 기후 실험의 입력이나 화면이 바뀌었습니다.")
        else:
            reuse_draft(review, source, tools, stamps)
        print("같은 입력으로 만든 모형을 다시 사용합니다.")
    else:
        validate_scene(**data)
        page = render_html(**data)
        if regional:
            page = page.replace("오프라인 모형", "지역 기후 실험")
        elif not eligible:
            print("저장한 지면과 기후를 고정한 실험입니다. 다른 변경 사항이 새 월드에 미치는 영향은 포함하지 않습니다.")
            label = "고정 입력 실험" if meets_goal else "실험 · 숲 보정 목표 미달"
            page = page.replace("오프라인 모형", label)
        write_once(html, page.encode("utf-8"))
    if eligible and not reuse:
        # Keep the inspected inputs immutable when a later experiment refreshes the working copies.
        snapshot = {name: folder / path.name for name, path in files.items()}
        for name, path in files.items():
            raw = path.read_bytes()
            if digest(raw) != stamps[name]["output"]:
                raise ValueError("시뮬레이션 중 입력이 바뀌었습니다.")
            write_once(snapshot[name], raw)
        manifest = simulation.prepare(review, html=html, **snapshot)
        if manifest["sourceFingerprint"] != source or manifest["toolsFingerprint"] != tools:
            raise ValueError("검토 중 소스가 바뀌었습니다.")
        write_once(review, (json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode())
    elif not reuse and (source != source_fingerprint(ROOT) or tools != input_fingerprint(ROOT, simulation.TOOLS)):
        raise ValueError("실험 중 소스가 바뀌었습니다.")
    if regional:
        if not reuse:
            write_once(experiment, encoded(experiment_record(source, tools, extra, stamps, html)).encode())
        print("기존 지형에 적용한 지역 기후 모형 · 새 월드 실측과 별도")
    if eligible:
        print("검토 자료", review.relative_to(ROOT), "· 모형 생성과 플레이어 승인은 별도입니다.")
    for name, pair in data["forest"]["sites"].items():
        n = sum(data["blocks"]["sites"][name]["mask"])
        a, b = (pair[k]["stats"]["maskCanopy"] for k in ("before", "after"))
        print(name, f"잎이 덮은 칸 {a:,} → {b:,} / {n:,}")
    print(f"지형 {sum(v['covered'] for v in data['relief']['sites'].values()):,}칸")
    print("산맥 3곳 · 512 × 512칸씩 · 기존 설정과 현실 설정")
    print("모형", html.relative_to(ROOT))
    print(f"전체 {time.perf_counter()-start:.2f}초")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
