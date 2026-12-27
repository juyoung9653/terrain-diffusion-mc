"""Offline TD Family Order checks. Optionally resolve direct references against a prepared fixture."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import tempfile
import unittest
from zipfile import ZipFile

if __package__:
    from . import independent_families as family
else:
    import independent_families as family

ROOT = Path(__file__).resolve().parents[2]


def audit(fixture, candidate):
    """Check direct registry keys only. The runtime still decides pack priority and conditions."""
    manifest = json.loads((fixture / "input-manifest.json").read_text(encoding="utf-8"))
    paths = [ROOT / ".gradle/caches/neoformruntime/artifacts/minecraft_1.21.1_client.jar"]
    for name, entry in manifest["files"].items():
        if not re.fullmatch(r"mods/[^/\\]+\.jar", name):
            continue
        path = fixture / name
        if not path.exists():
            family.require(re.fullmatch("[0-9a-f]{64}", entry["sha256"]), "invalid fixture digest")
            path = ROOT / "build/probe-inputs/runtime-objects" / entry["sha256"]
        with path.open("rb") as stream:
            family.require(hashlib.file_digest(stream, "sha256").hexdigest() == entry["sha256"], name)
        if path.name == family.NAME or name == "mods/" + family.NAME:
            family.verify(path, candidate)
            path = candidate
        paths.append(path)
    family.require(candidate in paths and len(paths)-1 == manifest["active_mod_jars"], "unexpected fixture inputs")
    available, refs = set(), []
    for path in paths:
        with ZipFile(path) as jar:
            for n in jar.namelist():
                key = n.removeprefix("compat/structure_families/") if path == candidate else n
                if not key.startswith("data/") or not key.endswith(".json"):
                    continue
                match = re.fullmatch(r"data/([^/]+)/(tags/)?worldgen/(structure|biome|structure_set|template_pool)/(.+)\.json", key)
                if not match:
                    continue
                ns, tag, registry, resource = match.groups()
                if ns != "terralith":
                    available.add((registry, ("#" if tag else "") + ns + ":" + resource))
                if path != candidate:
                    continue
                data = json.loads(jar.read(n))
                if tag:
                    for entry in data["values"]:
                        if isinstance(entry, str):
                            refs.append((registry, entry))
                        elif entry.get("required", True):
                            refs.append((registry, entry["id"]))
                elif registry == "structure_set":
                    refs.extend(("structure", item["structure"]) for item in data["structures"])
                    placement = data["placement"]
                    if "exclusion_zone" in placement:
                        refs.append(("structure_set", placement["exclusion_zone"]["other_set"]))
                    if "preferred_biomes" in placement:
                        refs.append(("biome", placement["preferred_biomes"]))
                elif registry == "structure":
                    refs.append(("biome", data["biomes"]))
                    if "start_pool" in data:
                        refs.append(("template_pool", data["start_pool"]))
    missing = sorted(set(refs) - available)
    family.require(not missing, f"unresolved required registry entries: {missing}")
    return {"jars": len(paths)-1, "required": len(refs), "unique": len(set(refs)),
            "by_registry": dict(Counter(k for k, v in refs)), "missing": missing}


class FamilyOrderTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.source = Path(self.temp.name) / "legacy.jar"
        self.target = self.source.with_name("independent.jar")
        with ZipFile(self.source, "x") as jar:
            jar.writestr("tdfamilyorder/FamilyOrder.class", b"identical")
            jar.writestr("td_family_order.mixins.json", b"{}")
            groups = []
            for key, removed in family.EXCLUDED.items():
                members = {"minecraft:test": "minecraft", removed: "terralith", "epic:test": "epic"}
                groups.append({"family": key, "members": members})
                jar.writestr(family.SETS + key + ".json", json.dumps({
                    "structures": [{"structure": k, "weight": i+1} for i, k in enumerate(members)],
                    "placement": {"salt": 422}}))
            jar.writestr(family.REGULAR, json.dumps({"structures": [{"structure": k} for k in family.ONLY_TERRALITH]}))
            jar.writestr(family.ROSTER, json.dumps(groups))
            jar.writestr(family.OUTPOST, json.dumps({"replace": False, "values": ["minecraft:forest", *sorted(family.OPTIONAL)]}))

    def test_preserves_order_weights_tags_and_original(self):
        original = self.source.read_bytes()
        result = family.build(self.source, self.target)
        self.assertEqual(result, family.verify(self.source, self.target))
        self.assertEqual(self.source.read_bytes(), original)
        with ZipFile(self.source) as src, ZipFile(self.target) as dst:
            self.assertEqual([p for p in src.namelist() if p != family.REGULAR], dst.namelist())
            self.assertEqual(dst.read("tdfamilyorder/FamilyOrder.class"), b"identical")
            for row in json.loads(dst.read(family.ROSTER)):
                self.assertEqual(list(row["members"]), ["minecraft:test", "epic:test"])
                key = family.SETS + row["family"] + ".json"
                old = json.loads(src.read(key))
                old["structures"].pop(1)
                self.assertEqual(old, json.loads(dst.read(key)))
            tag = json.loads(dst.read(family.OUTPOST))
            self.assertFalse(tag["replace"])
            self.assertEqual(tag["values"][0], "minecraft:forest")
            self.assertEqual(tag["values"][1:], [{"id": n, "required": False} for n in sorted(family.OPTIONAL)])
        with self.assertRaises(FileExistsError):
            family.build(self.source, self.target)

    def test_rejects_reordered_or_modified_entries(self):
        family.build(self.source, self.target)
        edited = self.source.with_name("altered.jar")
        for change in ("reorder", "weight", "class"):
            with ZipFile(self.target) as src, ZipFile(edited, "w") as dst:
                for entry in src.infolist():
                    data = src.read(entry)
                    if entry.filename.endswith("igloos.json") and change != "class":
                        body = json.loads(data)
                        if change == "reorder":
                            body["structures"].reverse()
                        else:
                            body["structures"][0]["weight"] = 12
                        data = family._encode(body)
                    if entry.filename.endswith(".class") and change == "class":
                        data += b"changed"
                    dst.writestr(entry, data)
            with self.assertRaises(ValueError):
                family.verify(self.source, edited)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture", type=Path)
    parser.add_argument("--candidate", type=Path)
    args = parser.parse_args()
    if args.fixture or args.candidate:
        if not args.fixture or not args.candidate:
            parser.error("--fixture and --candidate must be used together")
        print(json.dumps(audit(args.fixture, args.candidate), indent=2))
    unittest.main(argv=[__file__])
