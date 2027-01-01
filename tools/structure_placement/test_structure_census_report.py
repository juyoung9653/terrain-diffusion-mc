"""Offline fixtures for counting final starts separately from planner work."""

from collections import Counter
import json
from pathlib import Path
import sys
import tempfile
import unittest

from openpyxl import load_workbook

sys.path.insert(0, str(Path(__file__).resolve().parent))
import structure_census_report as report


def site(x, name="test:a"):
    return dict(id=name, x=x, z=-1)


def event(x, reason, attempts=(), preflight=(), *, name="test:a", **details):
    real = reason != "speculative_only"
    return dict(**site(x, name), finalReason=reason, speculativeOnly=not real,
                visits=int(real), visitReasons={reason: 1} if real else {}, successes=int(reason == "success"),
                attempts=len(attempts), retries=max(0, len(attempts)-1), attemptReasons=Counter(attempts),
                preflightVisits=int(bool(preflight)), preflightAttempts=len(preflight),
                preflightRetries=max(0, len(preflight)-1), preflightAttemptReasons=Counter(preflight), **details)


class CensusTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.before = self.root / "before"
        self.after = self.root / "after"
        self.output = self.root / "report.xlsx"
        self.seed = -9007199254740999
        self.info = dict(dimensions=["minecraft:overworld"], registeredSets=["test:s"],
                         possibleStructureSets=["test:s"], originalOverlap=[], effectiveOverlap=["test:forest"])
        self.events = [
            event(-2, "success", ["terrain:slope", "viable"], ["collision_component", "viable"]),
            event(-1, "biome_rejected", preflight=["terrain:slope", "biome_rejected"],
                  selectionReason="member_not_selected", preflightReason="biome_rejected"),
            event(0, "member_not_selected"), event(1, "alternate_origin"), event(2, "policy_density"),
            event(3, "competitor_distance", competitor=dict(id="test:b", x=1, z=1, distanceBlocks=3.55,
                                                            requiredGapBlocks=6)),
            event(4, "terrain:slope", ["collision_component", "terrain:slope"]),
            event(5, "policy_unsupported_set"), event(6, "native_invalid", ["native_invalid"]),
            event(7, "speculative_only", preflight=["biome_rejected", "biome_rejected"], name="test:b"),
        ]
        self.events[0].update(visits=2, visitReasons=dict(deferred=1, success=1))
        self.starts = [site(-2), site(5, "test:b")]

    def write(self, directory, *, seed=None, left=-2, passed=True):
        directory.mkdir(exist_ok=True)
        seed = self.seed if seed is None else seed
        bounds = [left, -2, left+10, 8]
        probe = dict(bounds=bounds, ownersChecked=121, saveFlushed=True)
        receipt = dict(status="success", structureCensus=probe)
        structures = {"test:a": self.info, "test:b": self.info,
                      "test:end": dict(self.info, dimensions=["minecraft:the_end"], possibleStructureSets=[])}
        data = dict(**probe, coverage=dict(status="ok", seed=seed, structures=structures),
                    startsFull=self.starts, events=self.events)
        records = {"input-manifest": dict(complete=True, seed=seed, scale=2),
                   "receipt": receipt, "structure-census": data,
                   "launch-result": dict(exit_code=0, timed_out=False, passed=passed,
                                         source_world_metadata_unchanged=True, receipt=receipt)}
        for name, record in records.items():
            (directory / f"{name}.json").write_text(json.dumps(record), encoding="utf-8")
        return report.load_run(directory)

    def add_dimensions(self, directory, *, improved=False):
        data = report.read(directory / "structure-census.json")
        structures = data["coverage"]["structures"]
        structures["test:end"]["effectiveOverlap"] = []
        structures["test:a"]["dimensions"].append("minecraft:the_nether")
        probes = {}
        receipt = report.read(directory / "receipt.json")
        for dim in report.DIMENSIONS.keys() - {report.OVERWORLD}:
            filename = f"structure-census-{dim.replace(':', '-')}.json"
            probes[dim] = dict(receipt["structureCensus"], file=filename)
            data.update(dimension=dim, events=[], startsFull=[])
            if dim == "minecraft:the_nether":
                if improved:
                    data.update(events=[event(-2, "success", ["viable"])], startsFull=[site(-2)])
                else:
                    data.update(events=[event(-2, "biome_rejected", ["biome_rejected"])])
            if dim == "minecraft:the_end" and improved:
                data["startsFull"] = [site(0, "test:end")]
            (directory / filename).write_text(json.dumps(data))
        receipt["otherStructureCensuses"] = probes
        launch = report.read(directory / "launch-result.json")
        launch["receipt"] = receipt
        (directory / "receipt.json").write_text(json.dumps(receipt))
        (directory / "launch-result.json").write_text(json.dumps(launch))
        return report.load_other(directory)

    def test_dimensions_stay_separate_in_one_workbook(self):
        prior = self.root / "other-before"
        self.write(self.before)
        self.write(prior)
        self.write(self.after)
        older = self.add_dimensions(prior)
        newer = self.add_dimensions(self.after, improved=True)
        summary = report.make_report(report.load_run(self.before), report.load_run(self.after),
                                     {"test:unplaced": {"test.jar"}}, self.output, older, newer)
        self.assertEqual(summary["after"]["full"], 2)
        self.assertEqual(summary["other"]["minecraft:the_end"][1]["start_only"], 1)
        book = load_workbook(self.output)
        self.addCleanup(book.close)
        totals = list(book["차원별 요약"].values)
        self.assertEqual(totals[2][:5], ("전체 차원", "후", 4, 1, 4))
        self.assertEqual(totals[4][:5], ("오버월드", "후", 2, 0, 2))
        by_id = {row[:2]: row for row in book["구조물별 비교"].values}
        self.assertEqual(by_id["네더", "test:a"][8:10], (1, 0))
        self.assertEqual(by_id["엔드", "test:end"][8:10], (None, None))
        self.assertEqual(by_id["오버월드", "test:unplaced"][-1], "실행 등록부에 없음")
        zero = next(r for r in book["생성 0건"].values if r[0] == "엔드")
        self.assertEqual(zero[3], "조사 범위에 방문 기록 없음")
        self.assertIsNone(zero[-1])
        sites = [r[:6] for r in book["후보 위치"].values if r[1:4] == ("test:a", -2, -1)]
        self.assertEqual([r[0] for r in sites], ["오버월드", "네더"])
        self.assertEqual(sites[1][-2:], ("바이옴 불일치", "생성"))

    def test_dimension_input_integrity(self):
        before = self.write(self.before)
        after = self.write(self.after)
        older = self.add_dimensions(self.before)
        newer = self.add_dimensions(self.after)
        with self.assertRaises(ValueError):
            report.make_report(before, after, {}, self.output, older)
        missing = {d: r for d, r in older.items() if d != "minecraft:the_end"}
        with self.assertRaises(ValueError):
            report.make_report(before, after, {}, self.output, missing, missing)
        newer["minecraft:the_end"].seed += 1
        with self.assertRaises(ValueError):
            report.make_report(before, after, {}, self.output, older, newer)
        path = self.after / "structure-census-minecraft-the_end.json"
        wrong = dict(report.read(path), dimension="minecraft:the_nether")
        path.write_text(json.dumps(wrong))
        with self.assertRaises(ValueError):
            report.load_other(self.after)

    def test_final_sites_and_retries(self):
        run = self.write(self.before)
        c = run.stats["test:a"]
        self.assertEqual(report.metrics(c), (1, 5, 4, 4/5, 2, 1, 1/2))
        self.assertEqual((c["visited"], c["visits"], c["attempts"], c["retries"]), (9, 10, 5, 2))
        self.assertEqual((c["unselected"], c["policy"], c["unknown"], c["competition"]), (2, 1, 1, 1))
        self.assertEqual(run.reasons["test:a", "실제 조립", "collision_component"], 1)
        self.assertEqual(run.reasons["test:a", "최종 위치", "collision_component"], 0)
        self.assertEqual(run.reasons["test:a", "최종 위치", "terrain:slope"], 1)
        b = run.stats["test:b"]
        self.assertEqual((b["speculative"], b["start_only"], b["preflightRetries"]), (1, 1, 1))
        self.assertEqual(report.metrics(b), (1, 0, 0, None, 0, 0, None))
        self.assertEqual(report.verdict(run, "test:end"), "다른 차원만 대상")

    def test_completion_is_authoritative(self):
        self.starts = [site(-1), site(7, "test:b")]
        run = self.write(self.before)
        self.assertEqual(run.stats["test:a"]["unexpected"], 1)
        self.assertEqual(run.stats["test:b"]["start_only"], 1)
        self.assertEqual(run.sites["test:a", -2, -1][0], "lost")
        self.assertEqual(run.sites["test:a", -1, -1][0], "success")

    def test_estimated_owner_is_not_confirmed_distance_competition(self):
        self.events[5]["conservative"] = True
        run = self.write(self.before)
        self.assertEqual(run.stats["test:a"]["competition"], 0)
        self.assertEqual(run.stats["test:a"]["conservative"], 1)
        self.assertEqual(run.reasons["test:a", "생성기 방문", "competitor_distance"], 1)
        self.assertEqual(run.reasons["test:a", "최종 위치", "conservative_distance"], 1)

    def test_mismatched_runs(self):
        before = self.write(self.before)
        for change in (dict(seed=0), dict(left=-3)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                report.make_report(before, self.write(self.after, **change), {}, self.output)
        with self.assertRaises(ValueError):
            self.write(self.after, passed=False)

    def test_bad_counts_duplicate_and_outside(self):
        for changes in (dict(attempts=8), dict(retries=2), dict(successes=0), dict(visits=4),
                        dict(preflightAttempts=-1), dict(x=0), dict(x=-3), dict(speculativeOnly=True)):
            with self.subTest(change=changes), self.assertRaises(ValueError):
                original = self.events[0]
                self.events[0] = dict(original, **changes)
                self.write(self.before)
            self.events[0] = original
        self.starts.append(site(-2))
        with self.assertRaises(ValueError):
            self.write(self.after)

    def test_workbook_and_union(self):
        inventory = self.root / "inventory.json"
        inventory.write_text(json.dumps([["a.jar", "worldgen/structure", "test:missing", {}],
                                         ["b.jar", "worldgen/structure", "test:missing", {}],
                                         ["a.jar", "structure", "test:piece", {}]]))
        before = self.write(self.before)
        self.events[6] = event(4, "success", ["viable"])
        self.starts.append(site(4))
        after = self.write(self.after)
        summary = report.make_report(before, after, report.inventory(inventory), self.output)
        self.assertEqual(summary["structures"], 4)
        book = load_workbook(self.output)
        self.addCleanup(book.close)
        self.assertEqual(book["요약"]["B2"].value, str(self.seed))
        compare = book["구조물별 비교"]
        self.assertEqual(compare["H2"].number_format, "0.00%")
        self.assertEqual(compare["H2"].value, 0.8)
        self.assertEqual(compare["I2"].value, 0.6)
        self.assertIsNone(compare["H3"].value)
        self.assertEqual(compare["A5"].value, "test:missing")
        self.assertEqual(book["등록 정보"]["I9"].value, "a.jar, b.jar")
        self.assertEqual(book["생성 0건"].max_row, 5)
        rows = list(book["후보 위치"].values)
        rival = dict(zip(rows[0], rows[6]))
        self.assertEqual(rival["계획 간격 전"], 3.55)
        self.assertEqual(book["후보 위치"]["AD7"].number_format, "General")
        self.assertEqual(dict(zip(rows[0], rows[7]))["실제 조립 사유 전체 전"], "조각 충돌 1 · 경사 제한 1")


if __name__ == "__main__":
    unittest.main()
