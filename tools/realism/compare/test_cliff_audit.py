"""Check counting and seam support independently of the saved photo fixtures."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
from tools.realism.compare import cliff_audit as audit
from tools.realism.compare import cliff_context as context


class TestCliffAudit(unittest.TestCase):
    def test_saved_faces(self):
        # The wall straddles chunk X=0. Its eastmost corner also faces +X.
        centres = {(-1, 0), (0, 0)}
        rows = {-1: ["tuff", "tuff", "stone", "snow"],
                0: ["tuff", "andesite", "coal_ore", "air"]}

        class World:
            def state(self, x, y, z):
                material = rows[x][y - 65] if (x, z) in centres else "air"
                return "minecraft:" + material, False

        faces, skipped = audit.sample(World(), centres, lambda x, z: 68 if (x, z) in centres else 64)
        expected = {point: "minecraft:tuff" if point[1] < 67 else "minecraft:stone" for point in faces}
        breaks = []
        result = audit.summarize(faces, skipped, expected, lambda *row: breaks.append(row))
        self.assertEqual((result["potential"], result["exposedBlocks"]), (8, 7))
        self.assertEqual((skipped["void"], result["snowIce"], result["ore"]), (1, 1, 1))
        self.assertEqual(result["allExposed"], audit.fraction(4, 7))
        self.assertEqual(result["hostOnly"], audit.fraction(4, 5))
        self.assertEqual(result["depthAtLeast4"], audit.fraction(0, 0))
        self.assertEqual(result["pairs"]["vertical"]["contactBothMatch"], audit.fraction(1, 2))
        border = result["pairs"]["chunkBorder"]
        self.assertEqual(border["sameUnitBothMatch"], audit.fraction(1, 3))
        self.assertEqual(border["unexpectedHostBreaks"], 1)
        self.assertEqual([r for r in breaks if "lateral" in r[2]],
                         [((-1, 66, 0), (0, 66, 0), ["lateral", "chunkBorder"])])

    def test_obstruction_or_unknown_is_not_exposed(self):
        class World:
            def state(self, x, y, z):
                if x == -1:
                    return None if y == 65 else ("minecraft:oak_leaves", False)
                return "minecraft:tuff", False

        faces, skipped = audit.sample(World(), {(0, 0)}, lambda x, z: 64 if x < 0 else 66)
        self.assertFalse(faces)
        self.assertEqual(dict(skipped), {"unknown": 1, "blocked": 1})

    def test_buried_connection_and_bounded_search(self):
        # The exposed tips are separated by stone but connected across the chunk edge below.
        tips = {(-1, 90, 0), (1, 90, 0)}
        blocks = tips | {(x, 89, 0) for x in range(-1, 2)} | {(2, 90, 1)}

        class World:
            def state(self, *xyz):
                return ("minecraft:granite" if xyz in blocks else "minecraft:stone"), False

        faces = {q: ("minecraft:granite", 0, set()) for q in tips}
        self.assertEqual(list(context.granite_groups(World(), faces)), [(blocks - {(2, 90, 1)}, False)])
        blocks.update((1, y, 0) for y in range(70, 89))
        (group, clipped), = context.granite_groups(World(), faces)
        self.assertTrue(clipped)
        self.assertEqual(min(y for _, y, _ in group), 78)


if __name__ == "__main__":
    unittest.main()
