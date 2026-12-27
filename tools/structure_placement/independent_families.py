"""Build or verify a Terralith-free variant of an existing TD Family Order companion.

The independent variant is a fixture input, not an install receipt. Keep the legacy
companion in installations with Terralith. This tool never updates a file in place.
"""
import argparse
import copy
import hashlib
import io
import json
from pathlib import Path
from zipfile import BadZipFile, ZipFile

NAME = "td-structure-family-order-1.0.jar"
PACK = "compat/structure_families/data/"
SETS = PACK + "minecraft/worldgen/structure_set/"
REGULAR = PACK + "terralith/worldgen/structure_set/regular.json"
ROSTER = "td-family-roster.json"
OUTPOST = PACK + "minecraft/tags/worldgen/biome/has_structure/pillager_outpost.json"
EXCLUDED = {"igloos": "terralith:igloo", "swamp_huts": "terralith:witch_hut"}
ONLY_TERRALITH = {"terralith:desert_outpost", "terralith:valley_lodge", "terralith:glacial_hut"}
OPTIONAL = {"#terralith:reference/forest", "#terralith:reference/taiga"}


def require(value, message):
    if not value:
        raise ValueError(message)


def _unique(pairs):
    result = dict(pairs)
    require(len(result) == len(pairs), "duplicate JSON key")
    return result


def _encode(obj):
    return (json.dumps(obj, indent=2, ensure_ascii=False) + "\n").encode("utf-8")


def _members(entry):
    return [s["structure"] for s in entry["structures"]]


def _convert(raw):
    with ZipFile(io.BytesIO(raw)) as src:
        names = src.namelist()
        require(len(names) == len(set(names)), "duplicate companion entries")
        require("tdfamilyorder/FamilyOrder.class" in names and "td_family_order.mixins.json" in names,
                "not a TD Family Order companion")
        require(not any(n.upper().startswith("META-INF/") and n.upper().endswith((".SF", ".RSA", ".DSA", ".EC"))
                        for n in names), "cannot convert a signed companion")

        def load(name):
            return json.loads(src.read(name), object_pairs_hook=_unique)

        regular = _members(load(REGULAR))
        require(len(regular) == 3 and set(regular) == ONLY_TERRALITH, "unexpected regular set members")
        replacements = {}
        roster = load(ROSTER)
        counts = {}
        for family in roster:
            key, members = family["family"], family["members"]
            require(key not in counts, "duplicate roster family")
            path = SETS + key + ".json"
            data = load(path)
            require(list(members) == _members(data), f"{key}: roster and set order differ")
            if key in EXCLUDED:
                removed = EXCLUDED[key]
                require(members.pop(removed, None) == "terralith", f"{key}: missing Terralith member")
                data["structures"] = [e for e in data["structures"] if e["structure"] != removed]
                require(members and list(members) == _members(data), f"{key}: mismatched converted family")
                replacements[path] = _encode(data)
            counts[key] = len(members)
        require(EXCLUDED.keys() <= counts.keys(), "missing igloos or swamp huts")
        replacements[ROSTER] = _encode(roster)
        tag = load(OUTPOST)
        for name in OPTIONAL:
            require(tag["values"].count(name) == 1, f"unexpected outpost tag {name}")
            index = tag["values"].index(name)
            tag["values"][index] = {"id": name, "required": False}
        replacements[OUTPOST] = _encode(tag)

        output = io.BytesIO()
        with ZipFile(output, "w") as dst:
            dst.comment = src.comment
            for entry in src.infolist():
                path = entry.filename
                if path == REGULAR:
                    continue
                data = replacements[path] if path in replacements else src.read(path)
                if path.endswith(".json") and path != OUTPOST:
                    require(b"terralith:" not in data, f"unhandled Terralith reference in {path}")
                dst.writestr(copy.copy(entry), data)
    return output.getvalue(), counts


def _expected(raw):
    try:
        return _convert(raw)
    except (BadZipFile, KeyError, TypeError, AttributeError, IndexError) as error:
        raise ValueError(f"unsupported TD Family Order companion: {error}") from error


def verify(source: Path, candidate: Path) -> dict:
    """Require the exact conversion of the supplied original, including all unchanged entries."""
    raw = Path(source).read_bytes()
    expected, counts = _expected(raw)
    actual = Path(candidate).read_bytes()
    require(actual == expected, "independent family JAR differs from the verified conversion")
    return {"source_sha256": hashlib.sha256(raw).hexdigest(), "sha256": hashlib.sha256(actual).hexdigest(),
            "bytes": len(actual), "families": counts, "removed_structures": sorted(ONLY_TERRALITH | set(EXCLUDED.values())),
            "optional_biome_tags": sorted(OPTIONAL)}


def build(source: Path, candidate: Path) -> dict:
    target = Path(candidate)
    expected, _ = _expected(Path(source).read_bytes())
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open("xb") as stream:
        stream.write(expected)
    return verify(source, target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--verify", action="store_true", help="only verify an already converted JAR")
    args = parser.parse_args()
    result = (verify if args.verify else build)(args.source, args.candidate)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
