"""Compile the lake preparation order test without the game or Gradle."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory

here = Path(__file__).resolve().parent
package = "com.github.xandergos.terraindiffusionmc.hydrology"
relative = Path("common/src/main/java") / package.replace(".", "/")
default_root = next((p for p in here.parents if (p / relative).is_dir()), Path.cwd())
parser = ArgumentParser(description=__doc__)
parser.add_argument("--root", type=Path, default=default_root)
parser.add_argument("--java-home", type=Path, default=os.environ.get("JAVA_HOME"))
parser.add_argument("--legacy-carver", type=Path,
                    help="Use a local v3 RiverCarver.java when the v3 revision is unavailable")
parser.add_argument("--baseline-ref", default="00c780a")
args = parser.parse_args()
root = args.root.resolve()
hydrology = root / relative
assert hydrology.is_dir(), hydrology
if args.java_home:
    bin_dir = Path(args.java_home).resolve() / "bin"
    suffix = ".exe" if os.name == "nt" else ""
    java, javac = bin_dir / ("java" + suffix), bin_dir / ("javac" + suffix)
else:
    java, javac = shutil.which("java"), shutil.which("javac")
    if not java or not javac:
        parser.error("Use Java 21 or newer via JAVA_HOME, --java-home or PATH")
if args.legacy_carver:
    legacy = args.legacy_carver.read_text(encoding="utf8")
else:
    if not re.fullmatch("[a-fA-F0-9]{7,40}", args.baseline_ref):
        parser.error("Use a commit ID for --baseline-ref")
    legacy = subprocess.check_output([
        "git","-C",root,"show",f"{args.baseline_ref}:{(relative/'RiverCarver.java').as_posix()}"
    ], encoding="utf8")
if "lakeInputs(" in legacy:
    parser.error("The baseline must predate asynchronous lake preparation")
legacy = re.sub(r"\bRiverCarver\b", "LegacyRiverCarver", legacy)

build = root / "build"
build.mkdir(exist_ok=True)
with TemporaryDirectory(prefix="orogeny-lake-order-", dir=build) as directory:
    temp = Path(directory)
    # Hydrology is standalone. Replace its sole info log for this test only.
    (temp/"Logger.java").write_text("package org.slf4j; public interface Logger { void info(String text); }", encoding="utf8")
    (temp/"LoggerFactory.java").write_text("package org.slf4j; public final class LoggerFactory { public static Logger getLogger(Class<?> source) { return text -> {}; } }", encoding="utf8")
    (temp/"LegacyRiverCarver.java").write_text(legacy, encoding="utf8")
    sources = [
        *sorted(hydrology.glob("*.java")), hydrology.parent/"pipeline/FastNoiseLite.java",
        here/"LakePreparationOrderTest.java", temp/"LegacyRiverCarver.java",
        temp/"Logger.java", temp/"LoggerFactory.java",
    ]
    subprocess.run([javac,"--release","21","-J-XX:ActiveProcessorCount=2","-encoding","UTF-8",
                    "-proc:none","-d",temp,*sources],check=True,cwd=temp,timeout=40)
    subprocess.run([java,"-XX:ActiveProcessorCount=2","-Xmx400m","-ea","-cp",temp,
                    package+".LakePreparationOrderTest"],check=True,cwd=temp,timeout=70)
