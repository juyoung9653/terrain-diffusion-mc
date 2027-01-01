"""Offline raw ONNX cache check across two independent JVMs."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest


class AiOutputCacheTest(unittest.TestCase):
    def test_cold_and_warm_processes(self):
        here = Path(__file__).resolve().parent
        java = Path(os.environ["JAVA_HOME"]) / "bin" if os.environ.get("JAVA_HOME") else Path()
        source = here / "probe-java/com/github/xandergos/terraindiffusionmc/diagnostic"
        with tempfile.TemporaryDirectory() as temp:
            subprocess.run([str(java / "javac"), "-encoding", "UTF-8", "-d", temp,
                            source / "AiOutputCache.java", here / "AiOutputCacheTest.java"], check=True)
            for stage in ("cold", "warm"):
                subprocess.run([str(java / "java"), "-cp", temp, f"-Dtd.aiCacheDir={temp}",
                                "AiOutputCacheTest", stage], check=True)
