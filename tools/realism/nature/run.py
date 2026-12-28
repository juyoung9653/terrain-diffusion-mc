"""Compile climate, hillslope, stand, wildlife and atmosphere tests without loading the game."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
PACKAGE = "src/main/java/com/github/xandergos/terraindiffusionmc"
COMMON = ROOT / "common" / PACKAGE


def game_classpath(artifact_sha):
    """Compile against the exact measured TD binary and existing mapped game libraries."""
    def matches(path):
        with path.open("rb") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest() == artifact_sha

    candidates = [*(ROOT / "neoforge/build/libs").glob("*.jar"),
                  *(ROOT / "build/realism/independent").glob("*/*.jar")]
    jar = next((p for p in candidates
                if not p.name.endswith(("-sources.jar", "-javadoc.jar")) and matches(p)), None)
    if not jar:
        raise RuntimeError("미검증. 기준과 일치하는 모드 JAR이 없습니다.")
    version = next(line.split("=", 1)[1].strip() for line in
                   (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
                   if line.startswith("neo_form_version="))
    game = ROOT / "common/build/moddev/artifacts" / f"vanilla-{version}-merged.jar"
    libraries = ROOT / "neoforge/build/moddev/serverLegacyClasspath.txt"
    if not game.is_file() or not libraries.is_file():
        raise RuntimeError("미검증. 게임 컴파일에 필요한 ModDev 파일이 없습니다.")
    deps = [Path(line) for line in libraries.read_text(encoding="utf-8-sig").splitlines() if line.strip()]
    if not deps or not all(p.is_file() for p in deps):
        raise RuntimeError("미검증. 게임 컴파일용 라이브러리가 누락되었습니다.")
    return os.pathsep.join(map(str, (jar, game, *deps)))


def main(checks=("NatureTest", "RegionalWeatherTest"), game_sources=(), artifact_sha=None):
    homes = [Path(os.environ.get("JAVA_HOME", "")), ROOT / ".tmp/research-jdk21",
             Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta"]
    javac = next((path for home in homes if (path := shutil.which(str(home / "bin/javac")))),
                 shutil.which("javac"))
    if not javac:
        raise RuntimeError("미검증. JDK 21이 필요합니다.")
    pipeline = ["FastNoiseLite", "TerralithBiomeClassifier", "ShoreClassifier",
                "EcologyClassifier", "WetlandEcology"]
    ecology = ["FeatureEcologyMath", "CanopyPolicy", "Habitat", "Hillslope", "StandClimate", "ForestFloor"]
    tests = ROOT / "common" / PACKAGE.replace("src/main", "src/test") / "world/ecology"
    extras = [name for name in checks if name not in ("NatureTest", "RegionalWeatherTest")]
    if extras:
        ecology.extend(["PlantHabitat", "NativePlantHabitat", "Understory"])
    with tempfile.TemporaryDirectory(prefix="td-nature-") as output:
        options = ["-cp", game_classpath(artifact_sha), "-sourcepath", output] if game_sources else []
        subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-d", output,
                        "-proc:none", *options, *(ROOT / name for name in game_sources),
                        *(COMMON / "pipeline" / (name + ".java") for name in pipeline),
                        COMMON / "pipeline/RealisticTerrain.java",
                        COMMON / "pipeline/RegionalStrata.java",
                        *(COMMON / "world/ecology" / (name + ".java") for name in ecology),
                        COMMON / "world/RegionalHabitats.java",
                        ROOT / "neoforge" / PACKAGE / "client/AtmosphereMath.java",
                        ROOT / "neoforge" / PACKAGE / "client/WeatherParticleScope.java",
                        *((tests if name in extras else HERE) / (name + ".java") for name in checks)], check=True)
        for name in checks:
            package = "com.github.xandergos.terraindiffusionmc.world."
            if name != "RegionalWeatherTest":
                package += "ecology."
            subprocess.run([Path(javac).with_name("java"), "-ea", "-cp", output, package + name], check=True)


if __name__ == "__main__":
    main()
