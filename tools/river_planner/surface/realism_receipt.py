"""Shared checks for newly generated infinite profile-3/4/5/6 surface-river worlds."""
from collections import Counter
import json

# A dedicated ID prevents the built-in independent pack overriding the probe's
# selected biome profile and dimension when the server resolves its level type.
PROBE_ID = 'terrain-diffusion-mc:td_surface_probe'
PROBE_PRESET = ('world/datapacks/td-probe-world-preset/data/terrain-diffusion-mc/'
                'worldgen/world_preset/td_surface_probe.json')

MINERALS = tuple("terrain-diffusion-mc:" + name for name in ("rock_salt", "native_sulfur", "gypsum"))
REALISM_KEYS = ("stillWaterInRiverChunks", "geologyPoints", "geologySites", "geology", "lakeFound",
                "lakePlan", "lakeOpenDirections", "lakeInitial", "lakeFinal", "findCommand", "findResult")


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def probe_preset(run, profile, scale):
    lines = (run / 'server.properties').read_text(encoding='utf-8').splitlines()
    # Minecraft escapes the colon when it rewrites server.properties.
    types = [line.split('=', 1)[1].replace(r'\:', ':') for line in lines if line.startswith('level-type=')]
    require(types == [PROBE_ID], '독립형 시험 서버 전용 월드 유형이 필요합니다.')
    settings = json.loads((run / PROBE_PRESET).read_bytes())
    overworld = settings['dimensions']['minecraft:overworld']
    require(overworld['type'] == f'terrain-diffusion-mc:terrain_diffusion_scale_{scale}'
            and overworld['generator']['biome_source']['biome_profile'] == profile,
            '시험 월드의 배율이나 독립형 설정이 요청과 다릅니다.')
    return settings


def validate(data):
    """Both phases must independently contain the measured blocks, even when counts are zero."""
    require((data["version"], data["naturalProfile"]) in ((10, 3), (11, 4), (11, 5), (12, 6)) and data["tickingTicks"] >= 100,
            "설정 3에는 강 버전 10, 설정 4와 5에는 강 버전 11, 설정 6에는 강 버전 12로 100틱을 검사한 자료가 필요합니다.")
    require(data["stillWaterInRiverChunks"] >= 0, "호수와 강을 분리한 수치가 없습니다.")
    sites = {tuple(pair) for pair in data["geologySites"]}
    required = {tuple(pair) for pair in data["sites"]}
    required.update((x >> 4, z >> 4) for x, z in data["geologyPoints"])
    rows = data["geology"]
    require(sites and required <= sites and len(rows) == len(sites) == len(data["geologySites"])
            and sites == {(r["cx"],r["cz"]) for r in rows}, "지하 조사 청크가 빠졌습니다.")
    if data['naturalProfile'] >= 4:
        survey = data['surfaceCensus']
        require(survey['columns'] == len(sites) * 256 and survey['blocks'] and survey['unsupported'] == 0
                and 0 <= survey['plants'] <= sum(survey['blocks'].values()), '지표·식물 검사 실패')
    ores, minerals = Counter(), Counter()
    for row in rows:
        low, high = row["minY"], row["maxY"]
        require(low <= high and row["scanned"] == 256 * (high-low+1), "지하 조사 범위가 다릅니다.")
        require(set(row["minerals"]) == set(MINERALS) and not set(row["ores"]).intersection(MINERALS),
                "동굴 광물과 광석 집계가 섞였습니다.")
        counts = row["minerals"] | row["ores"]
        require(all(type(v) is int and v >= 0 for v in counts.values()) and sum(counts.values()) <= row["scanned"]
                and set(row["witnesses"]) == {k for k,v in counts.items() if v > 0}, "광물 표본 좌표 누락")
        for x, y, z in row["witnesses"].values():
            require((x >> 4, z >> 4) == (row["cx"], row["cz"]) and low <= y <= high, "표본이 지하 조사 범위 밖입니다.")
        ores.update(row["ores"])
        minerals.update(row["minerals"])
    result = dict(lake=None, geologyChunks=len(sites), scanned=sum(row["scanned"] for row in rows),
                  ores=dict(ores), minerals=dict(minerals))
    if data["lakeFound"] is False:
        require("lakePlan" not in data and "lakeFinal" not in data, "호수 조사 상태가 모순됩니다.")
        return result
    require(data["lakeFound"] is True and data["lakeInitial"] == data["lakeFinal"], "100틱 뒤 호수 상태가 달라졌습니다.")
    lake, measured = data["lakePlan"], data["lakeFinal"]
    x, y, z = lake["x"], lake["waterY"], lake["z"]
    wet, banks = measured["water"], measured["banks"]
    require(wet and banks and len(banks) + data["lakeOpenDirections"] == 4 and 0 <= data["lakeOpenDirections"] < 4
            and len({(s["x"],s["z"]) for s in wet}) == len(wet)
            and any(s["x"] == x and s["z"] == z for s in wet), "호수 중심 또는 둑 검사가 빠졌습니다.")
    for key in ("leaks", "missingSources", "openBeds", "currentMarkers", "unexpectedTops"):
        require(measured[key] == 0, "호수 검사 실패 " + key)
    for s in wet:
        depth = y - s["bed"]
        require(s["water"] == y and depth > 0 and len(s["column"]) == depth+3
                and s["material"] == s["column"][2] and s["cap"] == s["column"][-1]
                and s["sourceBlocks"] == depth - int(s["cap"].endswith("ice"))
                and (s["x"] >> 4, s["z"] >> 4) in sites, "호수 수심 또는 바닥 자료 불일치")
    checked = 0
    for s in banks:
        require(1 <= len(s["materials"]) == y-s["low"]+1 <= 3
                and abs(s["x"]-s["outerX"]) + abs(s["z"]-s["outerZ"]) == 1
                and (s["x"] >> 4,s["z"] >> 4) in sites and (s["outerX"] >> 4,s["outerZ"] >> 4) in sites,
                "호수 둑 안팎의 자료가 다릅니다.")
        checked += len(s["materials"])
    require(measured["checkedBankBlocks"] == checked, "둑 검사 수 불일치")
    hit = data["findResult"]
    require(data["findCommand"] == "td-find lake 64" and hit["kind"] == "lake" and hit["evidence"] == "blocks"
            and (hit["x"],hit["y"],hit["z"],hit["distance"]) == (x,y,z,0), "검색 결과가 실제 호수와 다릅니다.")
    return dict(result, lake=[x,z], waterY=y, wetColumns=len(wet), bankDirections=len(banks),
                bankBlocks=checked, leaks=measured["leaks"], sources=sum(s["sourceBlocks"] for s in wet),
                flowingOutside=sum(s["outerFlowing"] for s in banks), find=hit)
