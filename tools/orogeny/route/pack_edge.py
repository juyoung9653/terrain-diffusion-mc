"""Check each displayed reach before packaging the offline riverbank comparison."""
from pathlib import Path
import argparse
import hashlib
import json

HERE = Path(__file__).resolve().parent
SHARED = HERE.parent / "viewer"
OUT = HERE.parents[2] / "build/edge-sim"


def read(path):
    return path.read_text(encoding="utf-8")


def check(scene):
    g = scene["ground"]
    w, h = scene["width"], scene["depth"]
    n = w*h
    variants = scene["variants"]
    ref = variants["F"]
    selected = set()
    for i, bed in enumerate(ref["bed"]):
        if ref["source"][i] is None and bed != g[i]:
            for j in (i-1, i+1, i-w, i+w):
                if (0 <= j < n and abs(j % w - i % w) <= 1 and ref["source"][j] is not None):
                    selected.add(j)
    for key, v in variants.items():
        for field in ("bed", "source", "flow", "flowLevel", "wall", "wallBase", "selected", "lowered", "refillSource"):
            assert len(v[field]) == n, (scene["id"], key, field)
        assert {i for i, flag in enumerate(v["selected"]) if flag} == selected
        assert all(y is None for y in v["wall"])
        count = dict(wetBanks=0, restoredSources=0, reachedOldLevel=0, loweredColumns=0, fullBedCut=0,
                     bankCuts=0, bankFill=0, sourceBlocks=0, settledBankGap2=0)
        gaps = 0
        for i, y in enumerate(v["source"]):
            bed, flow, level = v["bed"][i], v["flow"][i], v["flowLevel"][i]
            if flow is not None:
                assert flow > bed and 1 <= level <= 8
            if key in "UGH":
                assert bed == (g[i] if y is None else ref["bed"][i] - (key=="H" and i in selected))
                expect = ref["source"][i]
                if expect is not None and key in "GH" and i in selected:
                    expect -= 1
                assert y == expect
            if y is None:
                count["bankCuts"] += max(0,g[i]-bed)
                count["bankFill"] += max(0,bed-g[i])
                count["wetBanks"] += flow is not None
                continue
            assert y > bed
            count["fullBedCut"] += max(0,g[i]-bed)
            count["sourceBlocks"] += y-bed
            j = i+(ref["center"][i%w]-v["center"][i%w])*w
            old = ref["source"][j]
            assert (y < old) == v["lowered"][i]
            count["loweredColumns"] += v["lowered"][i]
            top = flow if flow is not None else y
            gaps += abs(top-g[i])
            if y < old and top >= old:
                count["reachedOldLevel"] += 1
            if v["refillSource"][i]:
                assert y < old and top >= old
                count["restoredSources"] += 1
            for j in (i-1, i+1, i-w, i+w):
                if 0 <= j < n and abs(i%w-j%w)<=1 and v["source"][j] is None:
                    count["settledBankGap2"] += abs(v["bed"][j]-top)>=2
        count["settledGapMean"] = gaps / sum(y is not None for y in v["source"])
        for k, value in count.items():
            assert v["metrics"][k] == value, (scene["id"],key,k,value,v["metrics"][k])


def pack(directory, best, first):
    raw = (directory / "scenes.json").read_bytes()
    data = json.loads(raw)
    digest = hashlib.sha256(raw).hexdigest()
    results = json.loads((directory / "results.json").read_bytes())
    assert results["scenesSha256"] == digest
    assert best in results["modes"] and best not in "FG"
    assert first in {s["id"] for s in data["scenes"]}
    for scene in data["scenes"]:
        check(scene)
    data.update(scenesSha256=digest,best=best,first=first)
    js = read(HERE/"edge.js").replace("// __BLOCKS__",read(SHARED/"blocks.js"))
    page = read(HERE/"edge.html").replace("__STYLE__",read(SHARED/"style.css")).replace("__VIEWER__",js)
    payload = json.dumps(data,ensure_ascii=False,separators=(",",":")).replace("<",r"\u003c")
    target = directory/"river-edge.html"
    target.write_text(page.replace("__SCENES__",payload),encoding="utf8")
    print(target, best, len(data["scenes"]), digest)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--directory",type=Path,default=OUT)
    p.add_argument("--best",required=True)
    p.add_argument("--first",default="rolling")
    opts = p.parse_args()
    pack(opts.directory,opts.best,opts.first)
