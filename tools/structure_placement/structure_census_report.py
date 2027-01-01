"""Compare two completed client structure censuses. Run with --help for inputs."""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass, field
import json
from pathlib import Path


OVERWORLD = "minecraft:overworld"
DIMENSIONS = {OVERWORLD: "오버월드", "minecraft:the_nether": "네더", "minecraft:the_end": "엔드",
              "aether:the_aether": "에테르", "deeperdarker:otherside": "아더사이드"}


# Only the final visit explains the site. Speculative work and repeated visits
# have their own counters and must never add sites to a failure denominator.
LABEL = {
    "success": "생성", "viable": "조립 통과", "speculative_only": "사전 검사만",
    "start_only": "방문 기록 없는 생성", "lost": "성공 반환 뒤 생성 누락",
    "member_not_selected": "같은 묶음에서 미선택", "alternate_origin": "다른 위치 선택",
    "policy_density": "밀도 제한", "policy_placement": "배치 규칙 제외",
    "policy_not_raw_origin": "기준 위치 아님", "policy_unsupported_set": "미지원 묶음",
    "policy_unaudited_member": "사전 검사 미지원", "policy_missing_context": "배치 정보 누락",
    "policy_no_attempt": "시도 기록 없음", "policy_reproduction_mismatch": "사전 검사와 다른 조립",
    "preflight_error": "사전 검사 오류", "preflight_unobserved": "사전 검사 기록 누락",
    "error": "오류", "deferred": "처리 보류", "native_invalid": "원래 생성 규칙 거부·세부 사유 미상",
    "biome_rejected": "바이옴 불일치", "collision_component": "조각 충돌",
    "collision_saved": "저장된 구조물과 충돌", "collision_session_or_replay": "현재 구조물과 충돌 또는 재실행 차이",
    "size_component": "조각 크기 제한", "size_footprint": "건축 면적 제한", "size_terrain_blend": "지형 정리 범위 제한",
    "terrain:sample budget": "지형 검사 면적 제한", "terrain:incompatible foundation levels": "기초 높이 불일치",
    "terrain:cut/fill budget": "깎기·메우기 한도", "terrain:water or empty support": "물 또는 빈 바닥",
    "terrain:cut budget": "깎기 한도", "terrain:fill budget": "메우기 한도",
    "terrain:missing tower support": "계절 탑 기초 확인 불가",
    "terrain:non-natural support": "자연 지반 아님", "terrain:foundation earthwork coverage": "기초 공사 면적 제한",
    "terrain:slope": "경사 제한", "terrain_unspecified": "지형 조건·세부 사유 미상",
    "competitor_overlap": "경쟁·건축 범위 겹침", "competitor_distance": "경쟁·최소 거리",
    "competitor_influence": "경쟁·영향 범위 겹침", "conservative_overlap": "예상 범위·겹침",
    "conservative_distance": "예상 범위·최소 거리", "conservative_influence": "예상 범위·영향권",
    "selected": "선택", "conservative": "예상 범위 사용",
}
SITE_LABELS = {
    "ice base outside support": "얼음탑 기초 높이 불일치",
    "river pier outside water": "강가 잔교 수심 불일치",
    "sample budget": "해저 검사 면적 제한", "missing height sample": "높이 정보 누락",
    "shallow floor": "수심 부족", "no water column": "물 없음",
    "water surface away from sea level": "수면 높이 불일치",
}


def label(reason):
    for prefix, name in SITE_LABELS.items():
        if reason.startswith("terrain_site:" + prefix):
            return name
    return LABEL.get(reason, reason)


def classify(reason):
    if reason in ("success", "start_only"):
        return reason
    if reason in ("alternate_origin", "member_not_selected"):
        return "unselected"
    if reason in ("policy_density", "policy_placement", "policy_not_raw_origin"):
        return "policy"
    if reason.startswith("competitor_"):
        return "competition"
    if reason.startswith("conservative_"):
        return "conservative"
    if reason == "biome_rejected":
        return "biome"
    if reason == "native_invalid":
        return "native"
    if reason in ("collision_saved", "collision_session_or_replay"):
        return "conflict"
    if reason in ("lost", "policy_reproduction_mismatch", "collision_component") or reason.startswith(
            ("terrain:", "terrain_", "size_")):
        return "rejected"
    return "unknown"


def read(path):
    return json.loads(path.read_bytes())


def inventory(path):
    jars = defaultdict(set)
    for jar, kind, name, _ in read(path):
        if kind == "worldgen/structure":
            jars[name].add(Path(jar).name)
    if not jars:
        raise ValueError("설치 목록에 구조물 정의가 없습니다")
    return jars


def require(ok, message):
    if not ok:
        raise ValueError(message)


COUNTS = ("visits", "successes", "attempts", "retries", "preflightVisits", "preflightAttempts", "preflightRetries")
REASONS = (("visits", "visitReasons", "생성기 방문"), ("attempts", "attemptReasons", "실제 조립"),
           ("preflightAttempts", "preflightAttemptReasons", "사전 조립"))


def validate_event(row, key):
    for name in COUNTS:
        require(type(row[name]) is int and row[name] >= 0, f"{key} {name} 횟수 오류")
    for count, field_name, _ in REASONS:
        values = row[field_name].values()
        require(all(type(n) is int and n > 0 for n in values) and sum(values) == row[count],
                f"{key} {field_name} 합계 오류")
    for visits, attempts, retries in (("visits", "attempts", "retries"),
                                      ("preflightVisits", "preflightAttempts", "preflightRetries")):
        first = row[attempts] - row[retries]
        require(0 <= first <= row[visits] and (first or not row[attempts]), f"{key} {retries} 오류")
    final = row["finalReason"]
    require(row["speculativeOnly"] is (not row["visits"]) and
            (final in row["visitReasons"] if row["visits"] else final == "speculative_only") and
            row["successes"] == row["visitReasons"].get("success", 0) and
            bool(row["successes"]) == (final == "success"), f"{key} 최종 방문 결과 오류")


@dataclass
class Census:
    name: str
    seed: int
    scale: int
    bounds: list
    coverage: dict
    dimension: str = OVERWORLD
    stats: dict = field(default_factory=lambda: defaultdict(Counter))
    sites: dict = field(default_factory=dict)
    reasons: Counter = field(default_factory=Counter)
    outcomes: dict = field(default_factory=lambda: defaultdict(Counter))

    def record(self, key, row, full):
        name = key[0]
        counts = self.stats[name]
        if row:
            counts.update({k: row[k] for k in COUNTS})
            for _, field_name, stage in REASONS:
                for reason, n in row[field_name].items():
                    self.reasons[name, stage, reason] += n
            if not row["visits"]:
                counts["speculative"] += 1
            else:
                counts["visited"] += 1
                for field_name, stage in (("selectionReason", "묶음 선택 기록"), ("preflightReason", "방문 시 사전 판정")):
                    if row.get(field_name):
                        self.reasons[name, stage, row[field_name]] += 1
        if not row.get("visits") and not full:
            return
        if full:
            counts["full"] += 1
            reason = "success" if row.get("visits") else "start_only"
            if row.get("visits") and not row["successes"]:
                counts["unexpected"] += 1
        else:
            reason = "lost" if row["successes"] else row["finalReason"]
            # The raw reason only names the rival's reservation type. Either
            # side can have an estimated footprint instead of a built plan.
            if row.get("conservative") and reason.startswith("competitor_"):
                reason = reason.replace("competitor_", "conservative_", 1)
        group = classify(reason)
        counts[group] += 1
        self.outcomes[name][label(reason)] += 1
        self.reasons[name, "최종 위치", reason] += 1
        self.sites[key] = (reason, row)


def load_fixture(path):
    receipt = read(path / "receipt.json")
    launch = read(path / "launch-result.json")
    manifest = read(path / "input-manifest.json")
    require(launch["passed"] is True and launch["exit_code"] == 0 and launch["timed_out"] is False and launch["receipt"] == receipt
            and launch["source_world_metadata_unchanged"] is True and receipt["status"] == "success"
            and manifest["complete"] is True, f"{path.name} 실행 성공 확인 실패")
    return manifest, receipt


def load_run(path):
    manifest, receipt = load_fixture(path)
    return load_census(path, manifest, receipt["structureCensus"], OVERWORLD)


def load_other(path):
    manifest, receipt = load_fixture(path)
    probes = receipt["otherStructureCensuses"]
    require(probes and OVERWORLD not in probes, f"{path.name} 조사 대상 차원 확인 실패")
    return {dim: load_census(path, manifest, probe, dim) for dim, probe in sorted(probes.items())}


def load_census(path, manifest, probe, dimension):
    filename = "structure-census.json"
    if dimension != OVERWORLD:
        filename = f"structure-census-{dimension.replace(':', '-').replace('/', '-')}.json"
        require(probe["file"] == filename == Path(filename).name, f"{dimension} 조사 파일명 오류")
    data = read(path / filename)
    require(data.get("dimension", OVERWORLD) == dimension, f"{filename} 차원 불일치")
    bounds = data["bounds"]
    x0, z0, x1, z1 = bounds
    width = x1 - x0 + 1
    require(all(type(c) is int for c in bounds) and 1 <= width <= 128 and width == z1-z0+1
            and probe["bounds"] == bounds and probe["ownersChecked"] == data["ownersChecked"] == width**2
            and probe["saveFlushed"] is True and data["saveFlushed"] is True
            and isinstance(data["events"], list) and (data["events"] or dimension != OVERWORLD),
            f"{path.name} 범위·조사·저장 기록 오류")
    coverage = data["coverage"]
    require(coverage["status"] == "ok" and type(coverage["seed"]) is int and coverage["seed"] == manifest["seed"]
            and coverage["structures"], f"{path.name} 시드 또는 등록부 오류")
    census = Census(path.name, coverage["seed"], manifest["scale"], bounds, coverage["structures"], dimension)

    def indexed(rows):
        result = {}
        for row in rows:
            key = name, x, z = row["id"], row["x"], row["z"]
            require(key not in result and name in census.coverage and type(x) is int and type(z) is int
                    and x0 <= x <= x1 and z0 <= z <= z1, f"{path.name} 중복 또는 범위·등록부 밖 {key}")
            result[key] = row
        return result

    starts = indexed(data["startsFull"])
    for key, row in indexed(data["events"]).items():
        validate_event(row, key)
        census.record(key, row, starts.pop(key, None) is not None)
    for key in starts:
        census.record(key, {}, True)
    return census


def ratio(a, b):
    return a / b if b else None


def metrics(c):
    failed = sum(c[k] for k in ("biome", "native", "rejected", "competition", "conservative", "conflict"))
    candidates = c["success"] + failed
    eligible = c["success"] + c["rejected"]
    return (c["full"], candidates, failed, ratio(failed, candidates),
            eligible, c["rejected"], ratio(c["rejected"], eligible))


def verdict(run, name):
    c = run.stats[name]
    info = run.coverage.get(name)
    if info is None:
        return "실행 등록부에 없음"
    if c["visited"] or c["full"]:
        return " · ".join(f"{r} {n}" for r, n in run.outcomes[name].most_common())
    if run.dimension != OVERWORLD:
        if run.dimension not in info["dimensions"]:
            return "이 차원의 배치 대상 아님"
        return "사전 검사만 진행" if c["speculative"] else "조사 범위에 방문 기록 없음"
    if not info["possibleStructureSets"]:
        if info["dimensions"]:
            return "다른 차원만 대상"
        if not info["registeredSets"]:
            return "등록된 구조물 묶음 없음"
        return "이 월드에서 배치 묶음 비활성"
    if not info["effectiveOverlap"]:
        return "허용 바이옴과 월드 바이옴이 겹치지 않음"
    return "사전 검사만 진행" if c["speculative"] else "조사 범위에 방문 기록 없음"


def paired(before, after):
    return [v for pair in zip(before, after, strict=True) for v in pair]


def headings(names):
    return [f"{k} {phase}" for k in names for phase in ("전", "후")]


METRICS = ("전체 생성", "후보", "미생성", "실패율", "조건부 후보", "조건부 실패", "조건부 실패율")
DETAIL = {
    "visited": "방문 위치", "unselected": "미선택·다른 위치", "policy": "밀도·배치 제외", "unknown": "미지원·확인 필요",
    "biome": "바이옴", "native": "원래 규칙 거부", "competition": "구조물 경쟁", "conservative": "예상 범위 경쟁",
    "conflict": "기존 구조물·재실행", "start_only": "방문 없는 생성", "unexpected": "거부 후 생성",
    "speculative": "사전 검사만", "visits": "생성기 방문 횟수", "attempts": "실제 조립 횟수", "retries": "실제 재시도",
    "preflightVisits": "사전 검사 횟수", "preflightAttempts": "사전 조립 횟수", "preflightRetries": "사전 재시도",
}


def sum_counts(runs):
    total = Counter()
    for run in runs:
        for row in run.stats.values():
            total.update(row)
    return total


def make_report(before, after, jars, output, before_other=None, after_other=None):
    from openpyxl import Workbook
    from openpyxl.cell import WriteOnlyCell
    from openpyxl.styles import Alignment, Font, PatternFill
    from openpyxl.utils import get_column_letter

    runs = (before, after)
    require(bool(before_other) == bool(after_other), "다른 차원 조사 폴더는 전후 모두 필요합니다")
    pairs = {OVERWORLD: runs}
    if before_other:
        expected = {dim for r in runs for info in r.coverage.values() for dim in info["dimensions"]} - {OVERWORLD}
        require(before_other.keys() == after_other.keys() and expected <= before_other.keys(), "조사 대상 차원 불일치")
        pairs.update({d: (before_other[d], after_other[d]) for d in before_other})
    names = set(jars)
    targets = {}
    for dimension, pair in pairs.items():
        targets[dimension] = set()
        for run in pair:
            require((run.seed, run.scale, run.bounds, run.dimension) ==
                    (before.seed, before.scale, before.bounds, dimension), "조사의 시드·배율·청크 범위 또는 차원이 다릅니다")
            names.update(run.coverage)
            targets[dimension].update(n for n, info in run.coverage.items() if dimension in info["dimensions"])
            targets[dimension].update(n for n, c in run.stats.items() if c)
    names = sorted(names)
    book = Workbook(write_only=True)
    header_font = Font(bold=True, color="FFFFFF")
    fill = PatternFill("solid", fgColor="184C64")
    wrap = Alignment(vertical="center", wrap_text=True)

    def table(title, headers, rows, widths, *, freeze="B2", filters=True, rates=False):
        sheet = book.create_sheet(title)
        sheet.freeze_panes = freeze
        sheet.row_dimensions[1].height = 33
        header = []
        for i, value in enumerate(headers, 1):
            sheet.column_dimensions[get_column_letter(i)].width = widths.get(i, 15)
            cell = WriteOnlyCell(sheet, value)
            cell.font, cell.fill, cell.alignment = header_font, fill, wrap
            header.append(cell)
        sheet.append(header)
        count = 1
        for count, row in enumerate(rows, 2):
            line = []
            for value in row:
                if (rates and isinstance(value, float)) or (isinstance(value, str) and value.startswith("=")):
                    cell = WriteOnlyCell(sheet, value)
                    if isinstance(value, float):
                        cell.number_format = "0.00%"
                    else:
                        cell.data_type = "s"
                    value = cell
                line.append(value)
            sheet.append(line)
        if filters:
            sheet.auto_filter.ref = f"A1:{get_column_letter(len(headers))}{count}"

    def grouped(title, headers, rows, widths, *, rates=False, sites=False):
        if not before_other:
            table(title, headers, rows(before, after, names), widths, rates=rates, freeze="D2" if sites else "B2")
            return
        table(title, ["차원", *headers],
              ([DIMENSIONS.get(d, d), *row] for d, (b, a) in pairs.items()
               for row in rows(b, a, names if d == OVERWORLD else sorted(targets[d]))),
              {1: 16, **{k+1: v for k, v in widths.items()}}, rates=rates, freeze="E2" if sites else "C2")

    totals = [sum_counts([r]) for r in runs]
    summary = [
        ["시드", str(before.seed), str(after.seed)],
        ["배율", before.scale, after.scale],
        ["시작 청크 X·Z", *(str(r.bounds[:2]) for r in runs)],
        ["끝 청크 X·Z", *(str(r.bounds[2:]) for r in runs), "끝 청크까지 포함합니다."],
        ["설치 파일의 구조물 종류", len(jars), len(jars), "중복 정의는 한 종류로 셉니다."],
        ["실행 등록부 종류", *(len(r.coverage) for r in runs)],
        ["비교한 종류", len(names), len(names), "설치 파일과 두 실행 등록부의 합집합입니다."],
        ["생성 0건인 종류", *(sum(not r.stats[n]["full"] for n in names) for r in runs)],
        *[[name, a, b] for name, a, b in zip(METRICS, *map(metrics, totals), strict=True)],
        *[[title, *(c[key] for c in totals)] for key, title in DETAIL.items()],
        ["조사 폴더", before.name, after.name],
        ["생성 기준", None, None, "청크 완성 뒤 유효한 구조물 시작점을 셉니다. 건물 전체의 블록 상태는 확인하지 않습니다."],
        ["후보 기준", None, None, "구조물별로 방문한 청크를 한 번 셉니다. 미선택·밀도·배치 제외와 미지원·확인 필요는 뺍니다."],
        ["실패율", None, None, "후보 중 생성되지 않은 비율입니다. 바이옴 불일치와 정상적인 거리 경쟁도 포함합니다. 분모가 없으면 빈칸입니다."],
        ["조건부 실패율", None, None, "생성 및 조각·크기·지형·재현·생성 누락 판정 중 실패한 비율입니다. 원래 규칙의 불명확한 거부와 경쟁은 뺍니다."],
        ["경쟁", None, None, "예상 범위 경쟁은 한쪽 이상이 예상 크기를 쓴 경우입니다. 경쟁 상대의 실제 생성을 뜻하지 않습니다. 간격 단위는 블록입니다."],
        ["미선택", None, None, "다른 구조물이나 위치를 골라도 해당 위치에 직접 확인한 거부 사유가 있으면 그 사유로 셉니다."],
        ["재시도", None, None, "조립 횟수에는 재시도가 포함됩니다. 사전 검사는 주변 후보를 살피는 과정으로, 실제 조립과 구분합니다."],
        ["원인 해석", None, None, "최종 방문 사유는 마지막 판정입니다. 위치별 조립 사유는 중간 시도도 포함한 횟수이며 순서는 알 수 없습니다."],
        ["기록 차이", None, None, "방문이 없는 생성은 전체 생성에만 포함합니다. 방문이 있으면 청크 완성 시점의 결과를 우선합니다."],
        ["바이옴", None, None, "등록 정보의 바이옴과 배치 묶음은 오버월드 기준입니다. 다른 차원의 바이옴 일치 여부는 실제 판정 기록만 씁니다."],
    ]
    if before_other:
        summary.insert(1, ["차원별 보기", None, None, "오버월드 표에는 모든 종류를 담았습니다. 차원별 요약의 각 차원은 해당 배치 대상만, 전체는 모든 종류를 한 번씩 셉니다."])
    table("요약", ["오버월드 조사 항목", "개선 전", "개선 후", "읽는 법"], summary,
          {1: 31, 2: 27, 3: 27, 4: 136}, filters=False, rates=True)
    if before_other:
        summary_rows = []
        for d in [None, *pairs]:
            ids = names if d is None else targets[d]
            for i, phase in enumerate(("전", "후")):
                selected = [pair[i] for pair in pairs.values()] if d is None else [pairs[d][i]]
                c = sum_counts(selected)
                zero = sum(not any(run.stats[n]["full"] for run in selected) for n in ids)
                summary_rows.append([DIMENSIONS.get(d, d or "전체 차원"), phase, len(ids), zero, *metrics(c),
                                     *(c[k] for k in DETAIL), selected[0].name if d else None, d])
        table("차원별 요약", ["차원", "시점", "비교 종류", "생성 0건 종류", *METRICS, *DETAIL.values(), "조사 폴더", "차원 이름"],
              summary_rows, {1: 17, 30: 36, 31: 32}, rates=True, freeze="C2")
    grouped("구조물별 비교", ["구조물", *headings(METRICS), "개선 후 결과와 남은 문제", "개선 전 결과"],
            lambda b, a, ids: ([n, *paired(metrics(b.stats[n]), metrics(a.stats[n])), verdict(a, n), verdict(b, n)] for n in ids),
            {1: 54, 16: 110, 17: 110}, rates=True)
    grouped("방문과 재시도", ["구조물", *headings(DETAIL.values())],
            lambda b, a, ids: ([n, *[r.stats[n][k] for k in DETAIL for r in (b, a)]] for n in ids), {1: 54})
    phases = (("전", before), ("후", after))
    grouped("생성 0건", ["구조물", "시점", "조사 결과", "방문 위치", "사전 검사만", "대상 차원", "허용 바이옴 수"],
            lambda b, a, ids: ([n, p, verdict(r, n), r.stats[n]["visited"], r.stats[n]["speculative"],
                                ", ".join(r.coverage[n]["dimensions"]) if n in r.coverage else None,
                                len(r.coverage[n]["effectiveOverlap"]) if r.dimension == OVERWORLD and n in r.coverage else None]
                               for n in ids for p, r in (("전", b), ("후", a)) if not r.stats[n]["full"]), {1: 54, 3: 106, 6: 48})

    def stages(b, a, ids):
        by_stage = []
        for r in (b, a):
            counts = Counter()
            for (_, stage, reason), n in r.reasons.items():
                counts[stage, label(reason)] += n
            by_stage.append(counts)
        for key in sorted(by_stage[0].keys() | by_stage[1].keys()):
            yield [*key, *(c[key] for c in by_stage)]

    grouped("사유별 합계", ["단계", "사유", "개선 전", "개선 후"], stages, {1: 26, 2: 50})
    grouped("사유별 횟수", ["구조물", "단계", "사유", "개선 전", "개선 후", "사유 코드"],
            lambda b, a, ids: ([n, stage, label(reason), *(r.reasons[n, stage, reason] for r in (b, a)), reason]
                               for n, stage, reason in sorted(b.reasons.keys() | a.reasons.keys())), {1: 54, 2: 22, 3: 42, 6: 72})
    table("등록 정보", ["구조물", "시점", "등록", "원래 겹치는 바이옴 수", "적용 후 겹치는 바이옴 수",
                     "배치 묶음", "등록된 묶음", "대상 차원", "설치 파일"],
          ([n, p, "등록" if info else "미등록", len(info["originalOverlap"]) if info else None,
            len(info["effectiveOverlap"]) if info else None,
            *[", ".join(info[k]) if info else None for k in ("possibleStructureSets", "registeredSets", "dimensions")],
            ", ".join(sorted(jars.get(n, ())))]
           for n in names for p, r in phases for info in [r.coverage.get(n)]),
          {1: 54, 6: 56, 7: 56, 8: 46, 9: 77})
    grouped("후보 위치", ["구조물", "청크 X", "청크 Z", "개선 전", "개선 후", *headings(["방문", "실제 조립", "실제 재시도",
                        "사전 조립", "사전 재시도", "최종 방문 사유", "묶음 선택 사유", "선택한 구조물과 청크",
                        "경쟁 상대와 청크", "실제 조립 사유 전체", "사전 조립 사유 전체", "필요 거리", "계획 간격"])],
            lambda b, a, ids: ([*key, *[label(r.sites.get(key, ("",))[0]) for r in (b, a)],
                                *paired(*(site_details(r.sites.get(key, ("", {}))[1]) for r in (b, a)))]
                               for key in sorted(b.sites.keys() | a.sites.keys())),
            {1: 54, 4: 40, 5: 40, **dict.fromkeys(range(16, 28), 55)}, sites=True)
    book.save(output)
    result = dict(structures=len(names), before=totals[0], after=totals[1])
    if before_other:
        result["other"] = {d: [sum_counts([r]) for r in pairs[d]] for d in before_other}
    return result


def site_details(row):
    rival = row.get("competitor", {})
    return [*(row.get(k) for k in ("visits", "attempts", "retries", "preflightAttempts", "preflightRetries",
                                  "finalReason", "selectionReason")),
            f"{row['selectedId']} ({row['selectedX']}, {row['selectedZ']})" if "selectedId" in row else None,
            f"{rival['id'] or rival['set']} ({rival['x']}, {rival['z']})" if rival else None,
            *[" · ".join(f"{label(k)} {n}" for k, n in row.get(field_name, {}).items())
              for field_name in ("attemptReasons", "preflightAttemptReasons")],
            rival.get("requiredGapBlocks"),
            rival.get("distanceBlocks")]


def main():
    parser = argparse.ArgumentParser(description="같은 시드·범위에서 완료한 두 구조물 조사 결과를 엑셀로 비교합니다.")
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--before-other", type=Path, help="개선 전 다른 차원 조사 폴더")
    parser.add_argument("--after-other", type=Path, help="개선 후 다른 차원 조사 폴더")
    parser.add_argument("--inventory", type=Path, required=True, help="설치 파일·종류·이름·정의 목록 JSON")
    parser.add_argument("--output", type=Path, required=True, help="엑셀 결과 파일 (.xlsx)")
    args = parser.parse_args()
    try:
        require(args.output.suffix.lower() == ".xlsx", "출력은 .xlsx 파일이어야 합니다")
        require(args.before.resolve() != args.after.resolve(), "서로 다른 두 조사 폴더가 필요합니다")
        require(bool(args.before_other) == bool(args.after_other), "다른 차원 조사 폴더는 전후 모두 필요합니다")
        if args.before_other:
            require(args.before_other.resolve() != args.after_other.resolve(), "다른 차원의 전후 조사 폴더가 같습니다")
        result = make_report(load_run(args.before), load_run(args.after), inventory(args.inventory), args.output,
                             load_other(args.before_other) if args.before_other else None,
                             load_other(args.after_other) if args.after_other else None)
    except (KeyError, TypeError, ValueError, OSError) as exc:
        parser.error(str(exc))
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()
