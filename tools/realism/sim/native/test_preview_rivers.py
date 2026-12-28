"""Exercise the real drainage planner and preview scheduler without ONNX or a game."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from . import run


class PreviewRiverTest(unittest.TestCase):
    def test_lookahead_matches_the_planner(self):
        java = run.lab.JAVA / 'bin'
        sources = [run.BASE / 'world/river' / (name + '.java') for name in run.RIVER]
        sources += [run.BASE / 'pipeline' / (name + '.java') for name in (
            'RealisticTerrain', 'RegionalStrata', 'BroadEcologyClimate', 'ElevationDetail', 'FastNoiseLite')]
        sources.extend((run.HERE / 'PreviewRiverInputs.java', run.HERE / 'checks/PreviewRiverInputsCheck.java'))
        with tempfile.TemporaryDirectory() as root:
            subprocess.run([java / 'javac.exe', '-J-XX:TieredStopAtLevel=1', '-proc:none', '-encoding', 'UTF-8',
                            '-d', Path(root), *sources], check=True, cwd=root)
            subprocess.run([java / 'java.exe', '-cp', root,
                            'com.github.xandergos.terraindiffusionmc.pipeline.PreviewRiverInputsCheck'],
                           check=True, cwd=root)
