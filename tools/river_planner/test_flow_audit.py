import csv
import tempfile
import unittest
from pathlib import Path

from flow_audit import audit, route


class FlowAuditTest(unittest.TestCase):
    def test_two_cells_flow_only_downhill(self):
        for method in ("d8", "mfd"):
            edges, area, totals = route(2, 1, 2, [(100, 1, False), (0, 1, True)], method)
            self.assertEqual([[(1, 1.)], []], edges)
            self.assertEqual([4, 8], area)
            self.assertEqual(8, totals["oceanDischarge"])

    def test_two_mouths_conserve_runoff(self):
        cells = [(0, 0, True), (3, 12, False), (0, 0, True)]
        _, area, total = route(3, 1, 1, cells, "mfd")
        self.assertEqual([6, 12, 6], area)
        self.assertEqual(12, total["oceanDischarge"])
        _, single, _ = route(3, 1, 1, cells, "d8")
        self.assertEqual([12, 12, 0], single)

    def test_depression_plateau_and_halo_balance(self):
        with tempfile.TemporaryDirectory() as folder:
            dem = Path(folder) / "dem.csv"
            rows = [(x,z,(-4 if (x,z)==(2,2) else 6 if x==0 else 5),1,x==4) for z in range(5) for x in range(5)]
            def write(data):
                with dem.open("w", newline="", encoding="utf-8") as stream:
                    writer = csv.writer(stream)
                    writer.writerow(["x","z","ground","runoff","ocean"])
                    writer.writerows(data)
            write(rows)
            first = audit(dem, halo=1)
            for method in ("d8","mfd"):
                totals = first[method]
                self.assertEqual(1, totals["filledCells"])
                self.assertAlmostEqual(25, totals["discharge"])
                sub = totals["interior"]
                self.assertAlmostEqual(9 + sub["inflowFromHalo"], sub["outflowToHalo"] + sub["terminalDischarge"])
            write(reversed(rows))
            self.assertEqual(first, audit(dem, halo=1))
            write(rows[:-1])
            with self.assertRaisesRegex(ValueError, "rectangular"):
                audit(dem)
            write([*rows, rows[0]])
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                audit(dem)


if __name__ == "__main__":
    unittest.main()
