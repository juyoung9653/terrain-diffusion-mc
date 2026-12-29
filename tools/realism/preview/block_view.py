"""Standalone paired 3D view of saved blocks. No model, game or web server."""
from __future__ import annotations

import argparse
import json
from pathlib import Path


HERE = Path(__file__).resolve().parent


def cliff_layers(ground, half, size):
    """Exposed voxels below each ground block, top down, once per column.

    Water and snow can be hidden. A low neighbour's bottom slab exposes
    half a voxel at its own Y. The outer sample cut is never a cliff.
    """
    tops = [y + 1 - slab for y, slab in zip(ground, half)]
    for i, y in enumerate(ground):
        low = y
        if i % size:
            low = min(low, tops[i - 1])
        if i % size < size - 1:
            low = min(low, tops[i + 1])
        if i >= size:
            low = min(low, tops[i - size])
        if i + size < len(ground):
            low = min(low, tops[i + size])
        for height in range(y - 1, low - 1, -1):
            yield i, height


def check_pair(profiles, revisions):
    if (not isinstance(profiles, list) or not isinstance(revisions, list)
            or any(type(v) is not int for v in profiles + revisions)
            or not ((profiles in ([3, 4], [4, 5], [5, 6]) and revisions == [0, 0])
                    or (profiles == [6, 6] and revisions in ([0, 1], [1, 2])))):
        raise ValueError("이웃한 설정 3~6을 낮은 쪽부터 또는 설정 6의 기존 월드와 생태 개선안을 순서대로 지정하세요.")


def scene(blocks):
    """Keep display data only, never local save paths or unrelated run metadata."""
    if (not isinstance(blocks, dict) or not isinstance(blocks.get("sites"), dict)
            or not str(blocks.get("seed")).removeprefix("-").isdigit()):
        raise ValueError("저장 자료의 시드와 장소를 확인하세요.")
    palette = blocks.get("palette")
    if not isinstance(palette, list) or not palette or not all(isinstance(v, str) and v for v in palette):
        raise ValueError("블록 이름 목록을 확인하세요.")
    result = dict(seed=str(blocks["seed"]), scale=blocks.get("scale", 1), palette=palette,
                  profiles=blocks.get("profiles"), sites={})
    if result["profiles"] is not None or "habitatRevisions" in blocks:
        revisions = blocks.get("habitatRevisions", [0, 0])
        check_pair(result["profiles"], revisions)
        if revisions in ([0, 1], [1, 2]):
            result["habitatRevisions"] = revisions
    for key, src in blocks["sites"].items():
        if not isinstance(key, str) or not isinstance(src, dict):
            raise ValueError("비교할 장소를 확인하세요.")
        n = src.get("size", blocks.get("size"))
        if type(n) is not int or not 2 <= n <= 144 or not key or not key.replace("-", "").replace("_", "").isalnum():
            raise ValueError(f"범위 또는 장소 이름을 확인하세요. {key}")
        site = dict(size=n, x0=src.get("x0"), z0=src.get("z0"), label=src.get("label"))
        if any(type(site[k]) is not int or not -30_000_000 <= site[k] <= 30_000_000-n for k in ("x0", "z0")):
            raise ValueError(f"기준 좌표를 확인하세요. {key}")
        for axis in ("x", "z"):
            start = site[axis+"0"]
            if axis in src and (type(src[axis]) is not int or not start <= src[axis] < start+n):
                raise ValueError(f"관찰 지점이 비교 범위를 벗어납니다. {key}")
        for side in ("old", "new"):
            view = src.get(side)
            if not isinstance(view, dict):
                raise ValueError(f"{key} {side} 월드 자료가 없습니다.")
            out = site[side] = {}
            for field, lo, hi in (("ground", -4000, 4000), ("material", 0, len(palette)-1),
                                  ("half", 0, 1), ("groundSnow", 0, 8)):
                values = view.get(field)
                if values is None and field in ("half", "groundSnow"):
                    values = [0] * (n * n)
                if (not isinstance(values, list) or len(values) != n * n or
                        any(type(v) is not int or not lo <= v <= hi for v in values)):
                    raise ValueError(f"{key} {side} {field} 지표 자료가 맞지 않습니다.")
                out[field] = values
            if "cliffBlocks" in view:
                values = view["cliffBlocks"]
                if (not isinstance(values, list) or len(values) % 4
                        or any(type(v) is not int for v in values)):
                    raise ValueError(f"{key} {side} cliffBlocks 옆면 자료를 확인하세요.")
                p = 0
                for i, y in cliff_layers(out["ground"], out["half"], n):
                    if (p >= len(values) or values[p] != i or values[p+1] != y
                            or not 0 <= values[p+2] < len(palette) or values[p+3] not in (0, 1)):
                        raise ValueError(f"{key} {side} cliffBlocks 옆면 높이와 재료를 확인하세요.")
                    p += 4
                if p != len(values):
                    raise ValueError(f"{key} {side} cliffBlocks 옆면 범위를 벗어났습니다.")
                out["cliffBlocks"] = values
            for field in ("leaves", "logs", "plants", "water", "waterBlocks", "snowBlocks"):
                values = view.get(field, [])
                stride = 4 if field == "snowBlocks" else 3
                if (not isinstance(values, list) or len(values) % stride or
                        any(type(v) is not int for v in values) or
                        any(not 0 <= values[i] < n*n or not -4000 <= values[i+1] <= 4000 or
                            not 0 <= values[i+2] < len(palette) or
                            (stride == 4 and not 1 <= values[i+3] <= 8)
                            for i in range(0, len(values), stride))):
                    raise ValueError(f"{key} {side} {field} 블록 위치나 종류를 확인하세요.")
                out[field] = values
            # The separate water voxels can arrive in any section order.
            isolated = out["waterBlocks"]
            if isolated:
                triples = sorted(zip(isolated[::3], isolated[1::3], isolated[2::3]))
                if any(y <= out["ground"][i] for i, y, _ in triples):
                    raise ValueError(f"{key} {side} 지면과 분리된 물의 높이를 확인하세요.")
                out["waterBlocks"] = [value for row in triples for value in row]
        if ("cliffBlocks" in site["old"]) != ("cliffBlocks" in site["new"]):
            raise ValueError(f"{key} 양쪽에 같은 방식으로 추출한 절벽 자료가 필요합니다.")
        result["sites"][key] = site
    if not result["sites"]:
        raise ValueError("비교할 장소가 없습니다.")
    return result


def renderer():
    """Reuse the standard viewer without loading unrelated climate/forest experiments."""
    shared = (HERE / "viewer.js").read_text(encoding="utf-8")
    script = (HERE / "block_view.js").read_text(encoding="utf-8")

    def section(start, end=None):
        a = shared.index(start)
        return shared[a:] if end is None else shared[a:shared.index(end, a)]

    parts = {
        "palette": section("const paletteCache=", "function treeLayer("),
        "webgl": section("const canvas=$('scene');", " const occupied=new Set("),
        "finish": section(" if(offset>bytes.length)", "// The view box"),
        "camera": section("function show()", "function draw()"),
        "draw": section("function drawSoon()", "function available("),
        "zoom": section("function scale(", "setup();"),
        "picking": section("function pickedColumn(", " if(!gl){") + section(" if(!state.projection)", "function probe("),
        "input": section("canvas.oncontextmenu=", "new ResizeObserver("),
    }
    # Keep the standard mesh for software rendering as well as WebGL. Verify
    # anchors so an upstream layout change cannot silently drop the fallback.
    for name, old, new in (
            ("webgl", "new ArrayBuffer(gl?(", "new ArrayBuffer(("),
            # Each saved layer can expose four faces. Allow for extra
            # boundaries where water, ice and snow meet the ground.
            ("webgl", "+128)*60:0);", "+(v.cliffs?v.r.cliffBlocks.length+4*NN+4*v.r.water.length:0)+128)*60);"),
            ("webgl", "if(!gl)return;\n  const r=col", "const r=col"),
            ("webgl", "side(x,z,y,cut,d,col,brightness,.84);",
             "if(!border&&v.cliffs)cliffSide(i,x,z,cut,d,brightness);\n"
             "   else side(x,z,y,cut,d,col,brightness,.84);"),
            ("picking", "if(view.h[i]>=y+st*next-epsilon){",
             "if(view.h[i]>=y+st*next-epsilon && pickLayer(view,i,y+st*near,y+st*next)){"),
            ("camera", "state.cover[i]", "state.frameCover[i]"),
            ("zoom", "Math.min(5,zoom*f)", "Math.min(24,zoom*f)"),
            ("finish", "if(gl){indexCount=", "if(!gl)softMesh={coord,bytes,offset};\n if(gl){indexCount="),
            ("input", "move:!gl||", "move:"),
            ("input", "drag={x:e.clientX", "drag={pivot:rotationPivot(e),x:e.clientX"),
            ("input", "drag.tilt+dy*.006))}", "drag.tilt+dy*.006));holdPivot()}")):
        if parts[name].count(old) != 1:
            raise ValueError(f"공용 3D 표시 코드를 확인하세요. {name}")
        parts[name] = parts[name].replace(old, new)
    for key, fragment in parts.items():
        marker = "// @shared " + key
        if script.count(marker) != 1:
            raise ValueError(f"화면 조립 위치를 확인하세요. {key}")
        script = script.replace(marker, fragment)
    if "</script" in script.lower() or "// @shared " in script:
        raise ValueError("잘못된 화면 스크립트입니다.")
    return script


def render_html(blocks: dict) -> str:
    data = scene(blocks)
    template = (HERE / "viewer.html").read_text(encoding="utf-8")
    if any(template.count(token) != 1 for token in ("__RENDERER__", "__SCENE_DATA__")):
        raise ValueError("기존 3D 화면 양식을 확인하세요.")
    template = template.replace("지역 기후와 지형 비교", "마인크래프트 블록 비교")
    template = template.replace('<p id="about"></p>', '<p id="about"></p>'
                                '<div id="cliffViews" class="buttons" role="group" aria-label="관찰 지점" hidden></div>')
    template = template.replace('<label class="control" id="maskBox">',
                                '<label class="control" id="waterBox"><input type="checkbox" checked id="water">물과 얼음</label>'
                                '<label class="control" id="maskBox" hidden>')
    template = template[:template.index('<div class="tally"><span id="key0"')] + template[template.index('<div id="delta">'):]
    template = template.replace("</style>", """
    #delta{font-size:23px;letter-spacing:-.6px}
    #stamp{font-size:15px}
    #before[aria-pressed=true]{background:#335b85;border-color:#335b85}
    #climateTip{overflow-wrap:anywhere}
    #cliffViews{flex-wrap:wrap;gap:5px}
    #cliffViews button{font-size:13px;padding:6px 9px}
    #angle{background:#ffffffe0;border-radius:4px;padding:3px 7px}
    @media(max-width:600px){#stamp{font-size:12px}#how{font-size:12px!important}}
    </style>""")
    payload = json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
    return template.replace("__RENDERER__", renderer()).replace("__SCENE_DATA__", payload.replace("<", "\\u003c"))


def build(blocks_path: Path, output: Path) -> Path:
    blocks_path, output = Path(blocks_path), Path(output)
    if output.suffix.lower() != ".html" or output.resolve() == blocks_path.resolve():
        raise ValueError("새 HTML 파일 경로를 지정하세요.")
    page = render_html(json.loads(blocks_path.read_text(encoding="utf-8-sig")))
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("x", encoding="utf-8", newline="\n") as f:
        f.write(page)
    return output


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--blocks", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    print(build(args.blocks, args.output))
