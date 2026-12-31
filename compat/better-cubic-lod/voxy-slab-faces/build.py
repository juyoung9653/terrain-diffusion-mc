"""Build and verify a separate Voxy candidate from the exact storage-patched graphics JAR."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
PRISM = Path(os.environ["APPDATA"]) / "PrismLauncher"
NAME = "voxy-0.2.12-alpha.jar"
MODS = PRISM / "instances/1.21.1 neoforge rpg/minecraft/mods"
BASE = "64089027de38682eb2fae092108dc40d7093242d7f30078775bd0039757597f3"
TARGET = "me/cortex/voxy/client/core/rendering/building/RenderDataFactory.class"
# Measured in the copied world. Full grass block, bottom grass slab and top stone slab.
OBSERVED = ["41070707070707", "1040404040a07", "4040404070a"]


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def build(args):
    if digest(args.base) != BASE:
        raise ValueError("Use the original storage-patched Voxy JAR (or its matching backup)")
    asm, = (Path(os.environ.get("GRADLE_USER_HOME") or ROOT / ".gradle") / "caches/modules-2/files-2.1/org.ow2.asm/asm/9.9").rglob("asm-9.9.jar")
    args.output.mkdir(parents=True, exist_ok=True)
    dest = args.output / NAME
    if dest.resolve() == args.base.resolve() or dest.resolve().parent == MODS.resolve():
        raise ValueError("Build in a separate directory")
    with TemporaryDirectory(dir=args.output) as tmp:
        work = Path(tmp)
        before, after = work / "before.class", work / "after.class"
        candidate = work / NAME
        with ZipFile(args.base) as old:
            before.write_bytes(old.read(TARGET))
            subprocess.run([args.bin / "javac.exe", "-proc:none", "-encoding", "UTF-8", "--release", "21",
                            "-cp", asm, "-d", work, HERE / "SlabOcclusion.java"], check=True)
            subprocess.run([args.bin / "java.exe", "-cp", os.pathsep.join(map(str, [work, asm])),
                            "SlabOcclusion", before, after], check=True)
            with ZipFile(candidate, "x") as out:
                out.comment = old.comment
                for entry in old.infolist():
                    out.writestr(entry, after.read_bytes() if entry.filename == TARGET else old.read(entry))
        with ZipFile(args.base) as old, ZipFile(candidate) as new:
            if old.namelist() != new.namelist() or new.testzip():
                raise ValueError("Invalid output archive")
            changed = [name for name in new.namelist() if old.read(name) != new.read(name)]
            if changed != [TARGET]:
                raise ValueError(f"Unexpected changes: {changed}")
        test = HERE.parent / "tests/voxy/slab_faces.py"
        for jar, flags in [(args.base, ["--baseline"]), (candidate, [])]:
            subprocess.run([sys.executable, "-X", "utf8", "-B", test, "--jar", jar,
                            "--bin", args.bin, "--mods", args.mods, "--hex", *OBSERVED, *flags], check=True)
        receipt = dict(original=BASE, sha256=digest(candidate), changed=changed,
                       originalClass=digest(before), patchedClass=digest(after), asm=digest(asm),
                       inputs={p.name: digest(p) for p in (Path(__file__), HERE / "SlabOcclusion.java",
                                                           test, test.with_name("SlabFaces.java"))},
                       testedModels=OBSERVED, cases=144, baselineMissing=4, patchedMissing=0)
        if dest.exists():
            if digest(dest) != receipt["sha256"]:
                raise FileExistsError("Use a new output directory for a different build")
        else:
            candidate.rename(dest)
        (args.output / "voxy-build.json").write_text(json.dumps(receipt, indent=2), encoding="utf8")
        print(dest, receipt["sha256"])


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--base", type=Path, default=MODS / NAME)
    cli.add_argument("--mods", type=Path, default=MODS)
    cli.add_argument("--bin", type=Path, default=PRISM / "java/java-runtime-delta/bin")
    cli.add_argument("--output", type=Path, default=HERE.parent / "build/voxy-slab-faces")
    build(cli.parse_args())
