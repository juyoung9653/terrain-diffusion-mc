"""JDK lookup and bytecode inspection for offline Streams checks."""
from __future__ import annotations

import re
import shutil
import subprocess
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


def java_tool(name: str, java_home: Path | None) -> str:
    candidate = java_home / "bin" / f"{name}.exe" if java_home else None
    if candidate and candidate.is_file():
        return str(candidate)
    for known in (Path(r"C:\Program Files\Eclipse Adoptium\jdk-21.0.8.9-hotspot"),
                  Path(r"C:\Program Files\Java\jdk-21")):
        candidate = known / "bin" / f"{name}.exe"
        if candidate.is_file():
            return str(candidate)
    return shutil.which(name) or ""


def javap(javap_path: str, jar: Path, class_name: str, *flags: str) -> str:
    result = subprocess.run([javap_path, *flags, "-classpath", str(jar), class_name],
                            cwd=ROOT, text=True, capture_output=True,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    if result.returncode or "Compiled from" not in result.stdout:
        raise AssertionError(f"javap failed for {class_name}: {result.stderr[-6000:]}")
    return result.stdout


def method_for_descriptor(text: str, descriptor: str) -> str:
    marker = "descriptor: " + descriptor
    at = text.find(marker)
    if at < 0:
        return ""
    declarations = list(re.finditer(r"(?m)^  (?:public|private|protected|static) .*", text))
    prior = [match for match in declarations if match.start() < at]
    assert prior, "method declaration preceding descriptor was not found"
    start = prior[-1].start()
    following = [match for match in declarations if match.start() > at]
    end = len(text) if not following else following[0].start()
    return text[start:end]
