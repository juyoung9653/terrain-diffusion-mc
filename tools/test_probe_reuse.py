"""Small fake writer only. No Gradle, world generator or game process."""
from __future__ import annotations

from contextlib import redirect_stdout
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
from probe_suite import Job, density_receipt, run_suite

ROOT = Path(__file__).resolve().parents[1]
FAMILY = "structure-density"


class ServerReuseTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, {"MC_TEST_FORCE": "0", "MC_TEST_PLAN": "0",
                                                  "MC_TEST_OFFLINE_ONLY": "0"}))
        self.logs = self.enterContext(redirect_stdout(io.StringIO()))
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory(dir=ROOT / "build")))
        self.code = self.root / "common/src/main/java/Example.java"
        self.code.parent.mkdir(parents=True)
        self.code.write_text("one")
        self.count = self.root / "child-count"
        self.count.write_text("")
        self.a, self.b = self.job("a"), self.job("b")
        self.request = dict(options={"support": True})
        self.probe = self.root / "probe"
        self.probe.write_text("first")
        self.enterContext(patch("probe_storage.maintain", return_value={"status": "ok"}))

    def job(self, name):
        d = self.root / "build" / FAMILY / name
        (d / "world").mkdir(parents=True)
        (d / "input-manifest.json").write_text("{}")
        result = d / "world/density-audit.json"
        script = ("from pathlib import Path;import sys;"
                  "Path(sys.argv[1]).write_text('{\"success\":true}');"
                  "open(sys.argv[2],'a').write(sys.argv[3]);")
        return Job(d, [sys.executable, "-B", "-c", script, str(result), str(self.count), name],
                   result, density_receipt, diagnostic_inputs=(Path("probe"),))

    def run_jobs(self, *jobs, **kwargs):
        return run_suite(self.root, FAMILY, list(jobs), {}, **({"request": self.request} | kwargs))

    def test_same_result_reused_without_new_evidence(self):
        self.assertEqual(0, self.run_jobs(self.a))
        receipt = self.a.run / "validation-evidence.json"
        before = (receipt.read_bytes(), receipt.stat().st_mtime_ns)
        with patch("probe_suite.subprocess.Popen", side_effect=AssertionError):
            self.assertEqual(0, self.run_jobs(self.a))
        self.assertEqual(before, (receipt.read_bytes(), receipt.stat().st_mtime_ns))
        self.assertEqual("a", self.count.read_text())
        self.assertIn('"status": "reused"', self.logs.getvalue())

    def test_only_changed_job_and_changed_checks(self):
        self.run_jobs(self.a, self.b)
        (self.b.run / "world/columns.csv").write_text("new evidence")
        self.run_jobs(self.a, self.b)
        self.assertEqual("abb", self.count.read_text())
        self.probe.write_text("other")
        self.run_jobs(self.a, self.b)
        self.assertEqual("abbab", self.count.read_text())
        self.code.write_text("two")
        self.run_jobs(self.a, self.b)
        self.assertEqual("abbabab", self.count.read_text())

    def test_replaced_java_runtime_rechecks_same_folder(self):
        home = self.root / "test-java"
        modules = home / "lib/modules"
        modules.parent.mkdir(parents=True)
        modules.write_bytes(b"100")
        env = {"JAVA_HOME": str(home)}
        def check():
            return run_suite(self.root, FAMILY, [self.a], env, request=self.request)
        self.assertEqual(0, check())
        self.assertEqual(0, check())
        self.assertEqual("a", self.count.read_text())
        modules.write_bytes(b"101")
        self.assertEqual(0, check())
        self.assertEqual("aa", self.count.read_text())

    def test_force_and_malformed_evidence(self):
        self.run_jobs(self.a)
        self.run_jobs(self.a, force=True)
        self.a.receipt.write_text("stale")
        self.run_jobs(self.a)
        (self.a.run / "input-manifest.json").write_text('{"test":2}')
        self.run_jobs(self.a)
        self.run_jobs(self.a, request={"options": {"support": False}})
        self.assertEqual("aaaaa", self.count.read_text())

    def test_restarts_never_replaced_by_old_initial_runs(self):
        self.run_jobs(self.a)
        self.request["options"]["verify_restart"] = True
        self.run_jobs(self.a)
        self.run_jobs(self.a)
        self.assertEqual("aaa", self.count.read_text())

    def test_force_failing_preflight_never_recovers_old_success(self):
        self.run_jobs(self.a)
        job = Job(self.a.run, self.a.command, self.a.receipt, density_receipt,
                  prepare=Mock(side_effect=ValueError("interrupted")),
                  diagnostic_inputs=self.a.diagnostic_inputs)
        with self.assertRaisesRegex(ValueError, "interrupted"):
            self.run_jobs(job, force=True)
        self.run_jobs(self.a)
        self.assertEqual("aa", self.count.read_text())

    def test_retry_runs_only_failed_sibling(self):
        failed = Job(self.b.run, [*self.b.command[:3], self.b.command[3] + "\nsys.exit(2)", *self.b.command[4:]],
                     self.b.receipt, density_receipt, diagnostic_inputs=self.b.diagnostic_inputs)
        self.assertEqual(1, self.run_jobs(self.a, failed, keep_inputs=True))
        self.assertEqual("ab", self.count.read_text())
        self.assertEqual(0, self.run_jobs(self.a, self.b, keep_inputs=True))
        self.assertEqual("abb", self.count.read_text())

    def test_no_commands_in_plan_and_offline_preflight_only(self):
        prepare, offline = Mock(), Mock()
        job = Job(self.a.run, self.a.command, self.a.receipt, density_receipt,
                  prepare=prepare, preflight_only=offline)
        self.run_jobs(job, plan=True)
        prepare.assert_not_called()
        offline.assert_not_called()
        with patch.dict(os.environ, {"MC_TEST_OFFLINE_ONLY": "1"}):
            self.run_jobs(job, force=True)
        prepare.assert_not_called()
        offline.assert_called_once_with()
        self.assertEqual("", self.count.read_text())
        self.assertFalse(job.receipt.exists())


if __name__ == "__main__":
    unittest.main()
