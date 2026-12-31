"""Run the production ONNX model wrapper against a tiny real graph and the CPU runtime."""
import argparse
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = Path("com/github/xandergos/terraindiffusionmc")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--runtime", type=Path, required=True, help="ONNX Runtime CPU JAR")
    parser.add_argument("--slf4j", type=Path, required=True)
    args = parser.parse_args()
    executable = ".exe" if os.name == "nt" else ""
    classpath = os.pathsep.join(str(path.resolve()) for path in (args.runtime, args.slf4j))
    folder = ROOT / "build" / "onnx-model-test"
    folder.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        work = Path(tmp)
        config = work / "TerrainDiffusionConfig.java"
        config.write_text("""package com.github.xandergos.terraindiffusionmc.config;
        public final class TerrainDiffusionConfig {
            public static String inferenceDevice() {
                return switch (System.getProperty("test.mode", "cpu")) {
                    case "cpu" -> "cpu";
                    case "require-gpu" -> "gpu";
                    default -> "auto";
                };
            }
            public static boolean offloadModels() { return "offloaded".equals(System.getProperty("test.mode")); }
        }""", encoding="utf-8")
        manager = work / "ModelAssetManager.java"
        manager.write_text("""package com.github.xandergos.terraindiffusionmc.pipeline;
        import java.nio.file.Path;
        public final class ModelAssetManager {
            public static Path resolveAssetPath(String name) { return Path.of(System.getProperty("test.assets"), name); }
        }""", encoding="utf-8")
        production = ROOT / "common/src/main/java" / PACKAGE / "pipeline/OnnxModel.java"
        test = Path(__file__).with_name("OnnxModelCacheTest.java")
        subprocess.run([args.java_home / "bin" / ("javac" + executable), "--release", "21", "-encoding", "UTF-8",
                        "-cp", classpath, "-d", work, config, manager, production,
                        production.with_name("GenerationTimeline.java"), test], check=True)
        subprocess.run([args.java_home / "bin" / ("java" + executable), "-Dtest.assets=" + tmp, "-cp",
                        os.pathsep.join((tmp, classpath)), "OnnxModelCacheTest", tmp], check=True)

if __name__ == "__main__":
    main()
