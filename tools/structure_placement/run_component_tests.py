"""Exercise production component collision/support decisions without a Minecraft process."""

import gzip

if __package__:
    from .inspect_template import NbtReader
    from .java_test_support import ROOT, ensure_output, run_structure_test
else:
    from inspect_template import NbtReader
    from java_test_support import ROOT, ensure_output, run_structure_test


def main():
    output = ensure_output(ROOT / "build/component-geometry-tests")
    fixture = output / "original-contact-blocks.tsv"
    villages = ROOT / "common/src/main/resources/data/terrain-diffusion-mc/structure/basic_village"
    rows = []
    for relative in ("savanna/houses/savanna_cartographer_1.nbt", "taiga/taiga_decoration_4.nbt"):
        path = villages / relative
        template = NbtReader(gzip.decompress(path.read_bytes())).root()
        for block in template["blocks"]:
            coords = map(str, block["pos"])
            name = template["palette"][block["state"]]["Name"]
            final_state = block.get("nbt", {}).get("final_state", "")
            rows.append("\t".join((path.stem, *coords, name, final_state)))
    fixture.write_text("\n".join(rows), encoding="utf-8")
    run_structure_test("component-geometry-tests", "ComponentGeometryTest",
                       "PlacementGeometry", "ComponentGeometry", args=[fixture])


if __name__ == "__main__":
    main()
