from pathlib import Path
import tempfile
import unittest

from diagnose_windows_cuda import LIBRARIES, diagnose


class WindowsCudaDiagnosticsTest(unittest.TestCase):
    def test_missing_duplicate_and_repeated_search_directories(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            first, second = root / "first", root / "second"
            first.mkdir()
            second.mkdir()
            for name in LIBRARIES[:-1]:
                (first / name).touch()
            (second / LIBRARIES[0]).touch()
            result = diagnose(f'"{first}";{second};{first};', "LoadLibrary failed with error 126")
            self.assertEqual([126], result["loadLibraryErrorCodes"])
            self.assertIsNone(result["providerFromLog"])
            self.assertEqual([str(first / LIBRARIES[0]), str(second / LIBRARIES[0])],
                             result["libraries"][LIBRARIES[0]]["candidatesInPathOrder"])
            self.assertEqual(["multiple", "present", "present", "missing"],
                             [result["libraries"][name]["status"] for name in LIBRARIES])

    def test_reports_the_recorded_provider_separately_from_cuda_files(self):
        for provider in ("DirectML", "CUDA", "CPU"):
            result = diagnose("", f"Detected CUDA artifact\nTerrain diffusion inference: {provider}\n")
            self.assertEqual(provider, result["providerFromLog"])
            self.assertTrue(all(item["status"] == "missing" for item in result["libraries"].values()))
