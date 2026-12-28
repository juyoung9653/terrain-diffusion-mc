"""Make a self-contained, matched terrain and optional saved-world comparison."""
import argparse
import json
from pathlib import Path


SITES = ("peaks", "coast", "winter", "basin")


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def check_plane(values, n, valid, label):
    if not isinstance(values, list) or len(values) != n or not all(map(valid, values)):
        raise ValueError(f"{label} 자료에 알맞은 값 {n}개가 필요합니다.")
    return values


def collect(data, saved=None):
    if (data["kind"], data["profile"], data["baselineProfile"], data["scale"]) != (
            "native-relief-replay", 4, 3, 1):
        raise ValueError("배율 1의 설정 3과 4를 비교하는 지형 자료가 필요합니다.")
    output = dict(seed=str(data["seed"]), terrain={}, blocks={})
    for kind, source in (("terrain", data), ("blocks", saved)):
        if source is None:
            continue
        if str(source.get("seed", data["seed"])) != output["seed"] or source.get("scale", 1) != 1:
            raise ValueError("저장 블록과 지형의 시드나 배율이 다릅니다.")
        for name in SITES:
            if name not in source["sites"] and kind == "blocks":
                continue
            site = source["sites"][name]
            size = site.get("size", site.get("width"))
            if (type(size) != int or not 1 < size <= 1024 or site.get("height", size) != size
                    or any(type(site[k]) != int for k in ("x0", "z0"))):
                raise ValueError(f"{name} 지형 범위를 확인해 주세요.")
            dst = output[kind][name] = dict(size=size, x0=site["x0"], z0=site["z0"])
            for side, key in (("before", "baselineY"), ("after", "groundY")):
                raw = site[side] if kind == "blocks" else {"ground": site[key]}
                result = dst[side] = {}
                result["ground"] = check_plane(raw["ground"], size**2, lambda y: type(y) == int, name)
                if kind == "blocks":
                    result["material"] = check_plane(raw["material"], size**2, lambda s: isinstance(s, str) and s, name)
                    result["canopy"] = check_plane(raw["canopy"], size**2, lambda x: x in (0, 1), name)
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--relief", required=True, type=Path)
    parser.add_argument("--blocks", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    template = Path(__file__).with_suffix(".html")
    if args.output.suffix.lower() != ".html" or args.output.resolve() == template.resolve():
        parser.error("새 HTML 파일 경로를 지정해 주세요.")
    payload = collect(read(args.relief), read(args.blocks) if args.blocks else None)
    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    page = template.read_text(encoding="utf-8").replace("__PAYLOAD__", encoded.replace("<", "\\u003c"))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(page, encoding="utf-8")
    print(args.output, "지형", len(payload["terrain"]), "저장 블록", len(payload["blocks"]))


if __name__ == "__main__":
    main()
