"""Pack the offline, single-reach route comparison without external assets."""
from pathlib import Path
import hashlib
import json
import sys

HERE = Path(__file__).resolve().parent
SHARED = HERE.parent / "viewer"
OUT = HERE.parents[2] / "build/valley-sim"


def read(path):
    return path.read_text(encoding="utf-8")


def check(scene):
    size = scene["width"] * scene["depth"]
    assert len(scene["ground"]) == size
    assert set(scene["variants"]) == set("DEF")
    for key, v in scene["variants"].items():
        for field in ("bed", "source", "flow", "flowLevel", "wall", "wallBase"):
            assert len(v[field]) == size, (scene["id"], key, field)
        sources = walls = wet = 0
        for i, y in enumerate(v["source"]):
            bed = v["bed"][i]
            wall = v["wall"][i]
            if y is not None:
                assert y > bed and wall is None
                sources += y - bed
            if wall is not None:
                assert wall >= v["wallBase"][i] > bed
                walls += wall - v["wallBase"][i] + 1
            if v["flow"][i] is not None:
                assert v["flow"][i] > bed and 1 <= v["flowLevel"][i] <= 8
                wet += int(y is None)
        for k, val in [("addedWalls", walls), ("sourceBlocks", sources), ("wetBanks", wet)]:
            assert v["metrics"][k] == val, (scene["id"], key, k, val)
    assert scene["variants"]["E"]["source"] == scene["variants"]["F"]["source"]


def pack(directory):
    raw = (directory / "scenes.json").read_bytes()
    data = json.loads(raw)
    digest = hashlib.sha256(raw).hexdigest()
    results = json.loads((directory / "results.json").read_bytes())
    if results["scenesSha256"] != digest:
        raise ValueError("Mismatched results")
    for scene in data["scenes"]:
        check(scene)
    data["scenesSha256"] = digest
    js = read(HERE / "valley.js").replace("// __BLOCKS__", read(SHARED / "blocks.js"))
    page = read(HERE / "valley.html").replace("__STYLE__", read(SHARED / "style.css")).replace("__VIEWER__", js)
    payload = json.dumps(data, ensure_ascii=False, separators=(",", ":")).replace("<", r"\u003c")
    target = directory / "valley.html"
    target.write_text(page.replace("__SCENES__", payload), encoding="utf-8")
    print(target, len(data["scenes"]), "scenes", digest)


if __name__ == "__main__":
    pack(Path(sys.argv[1]) if len(sys.argv) > 1 else OUT)
