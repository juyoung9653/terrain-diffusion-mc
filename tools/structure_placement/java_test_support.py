"""Small shared process helpers for dependency-free Java structure checks."""

from __future__ import annotations

import os
from pathlib import Path
import subprocess
from typing import Iterable


DEFAULT_JAVA_HOME = Path("C:/Program Files/Java/jdk-21")
HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MOD_SOURCE = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
STRUCTURE = MOD_SOURCE / "world/structure"


def java_bin() -> Path:
    """Return the configured JDK bin directory, defaulting to the local Java 21."""
    return Path(os.environ.get("JAVA_HOME", DEFAULT_JAVA_HOME)) / "bin"


def ensure_output(path: Path) -> Path:
    path.mkdir(parents=True, exist_ok=True)
    return path


def run(command: Iterable[str | Path]) -> None:
    """Run a Java tool without a Windows console and forward all of its output."""
    result = subprocess.run(
        [str(part) for part in command], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, errors="replace",
        creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0, check=False,
    )
    if result.stdout:
        print(result.stdout, end="", flush=True)
    result.check_returncode()


def compile_and_run(output: Path, sources: Iterable[Path], test_class: str,
                    *, encoding: bool = True, args: Iterable[str | Path] = ()) -> None:
    """Compile source files into *output*, then execute the supplied test class."""
    output = ensure_output(output)
    javac = [java_bin() / "javac"]
    if encoding:
        javac.extend(("-encoding", "UTF-8"))
    javac.extend(("-d", output, *sources))
    run(javac)
    run((java_bin() / "java", "-cp", output, test_class, *args))


def run_structure_test(directory: str, test_class: str, *sources: str,
                       encoding: bool = True, args: Iterable[str | Path] = ()) -> None:
    files = [STRUCTURE / (name + ".java") for name in sources]
    files.append(HERE / (test_class + ".java"))
    compile_and_run(ROOT / "build" / directory, files, test_class, encoding=encoding, args=args)


def run_compatibility_test(directory: str, name: str, *dependencies: str) -> None:
    output = ensure_output(ROOT / "build" / directory)
    java = Path(os.environ.get("JAVA_HOME", "C:/Program Files/Android/Android Studio/jbr")) / "bin"
    test_class = name + "Test"
    run([java / "javac", "--release", "21", "-d", output,
         *(STRUCTURE / (item + ".java") for item in (name, *dependencies)),
         HERE / (test_class + ".java"), *sorted((HERE / "compat_stubs").rglob("*.java"))])
    run([java / "java", "-ea", "-cp", output,
         "com.github.xandergos.terraindiffusionmc.world.structure." + test_class])
