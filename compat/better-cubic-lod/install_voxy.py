"""Install the tested Voxy renderer over the exact packed-storage build, retaining its rollback copy."""
import argparse
import json
import os
import shutil
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from install import GAME, ROOT, TD, VOXY, check, check_log, current, digest, game_closed, read, save

sys.path.insert(0, str(ROOT / "tools/memory_probe"))
import disk_libraries

BASE = "64089027de38682eb2fae092108dc40d7093242d7f30078775bd0039757597f3"
BACKUP = ".terrain-diffusion-backups/voxy-slab-faces"
MESH = "me/cortex/voxy/client/core/rendering/building/RenderDataFactory.class"


def verified_run(path, jar):
    run = path.parent
    data = read(path)
    check(data["schema"] == "voxy-slab-1" and data["status"] == "passed" and data["exitCode"] == 0
          and data["startedNs"] < data["finishedNs"], "Voxy test did not finish successfully")
    side = read(jar.with_name(jar.name + ".validation.json"))
    check(side["schema"] == data["schema"] and (ROOT / side["validation"]).resolve() == path
          and side["evidenceSha256"] == digest(path), "Stale validation sidecar")
    check(jar.name == Path(VOXY).name and side["jarSha256"] == data["jarSha256"] == digest(jar)
          and data["voxySha256"] == data["mods"][jar.name] == BASE, "Wrong Voxy build")
    build = read(jar.parent / "voxy-build.json")
    check(build["original"] == BASE and build["sha256"] == data["jarSha256"]
          and (build["cases"], build["baselineMissing"], build["patchedMissing"]) == (144, 4, 0),
          "Missing matched before/after checks")
    for name, key in (("input-manifest.json", "manifestSha256"), ("slab-test-inputs.json", "inputsSha256"),
                      ("launcher-output.txt", "logSha256"), ("slab-receipt.json", "receiptSha256")):
        check(digest(run / name) == data[key], f"Changed run artifact: {name}")
    check_log(run / "launcher-output.txt")
    check_log(run / "logs/latest.log")
    manifest = read(run / "input-manifest.json")["sha256"]
    check(manifest[VOXY] == data["jarSha256"], "Tested a different renderer")
    result = read(run / "slab-receipt.json")
    check(result == data["receipt"] and result["status"] == "passed", "Invalid diagnostic receipt")
    for site in ("grass", "snow"):
        row = result[site]
        check(row["renderer"] and row["checked"] == 144 and row["mismatches"] == 0,
              "Missing Voxy face verification at " + site)
    tint = data["tintObservations"]
    check(tint["worldCount"] > 0 and tint["mipCount"] == 4 * tint["worldCount"]
          and tint["paletteCount"] > 0 and tint["syntheticCount"] == 4
          and all(tint[k] == 0 for k in ("worldBiomeDifferences", "worldBlockDifferences",
                                         "paletteDifferences", "mipDifferences", "syntheticDifferences")),
          "Incomplete or mismatched biome checks")
    return data


def compare(base, candidate):
    with ZipFile(base) as original, ZipFile(candidate) as updated:
        check(original.namelist() == updated.namelist() and not updated.testzip(), "Unexpected Voxy archive layout")
        changed = [name for name in updated.namelist() if original.read(name) != updated.read(name)]
        check(changed == [MESH], "Unexpected changes to Voxy: " + str(changed))
        return changed


def install(game, jar, validation, apply):
    data = verified_run(validation, jar)
    dest = game / VOXY
    base_dir = game / BACKUP
    previous = base_dir / dest.name
    check(dest.resolve() == dest and base_dir.resolve() == base_dir, "Redirected install or backup path")
    before = current(dest)
    after = data["jarSha256"]
    check(before in (BASE, after) and after != BASE, "Different Voxy build installed")
    expected = dict(data["mods"])
    expected[dest.name] = before
    check({p.name: digest(p) for p in dest.parent.glob("*.jar")} == expected, "Instance differs from test inputs")
    library, = dest.parent.glob("terrain-diffusion-onnxruntime-library-*.jar")
    disk_libraries.verify(game / (TD + ".onnx-receipt.properties"), library, game / TD)
    installed = before == after
    if installed:
        check(current(previous) == BASE, "Missing previous Voxy build")
    changes = compare(previous if installed else dest, jar)
    receipt = dict(original=BASE, installed=after, validation=digest(validation), changes=changes)
    if installed:
        check(read(base_dir / "installation.json") == receipt, "Different installation receipt")
    elif apply:
        game_closed()
        check(not os.path.lexists(base_dir), "Existing Voxy backup needs review")
        base_dir.parent.mkdir(parents=True, exist_ok=True)
        with TemporaryDirectory(dir=base_dir.parent) as temp:
            stage = Path(temp)
            backup = stage / "backup"
            backup.mkdir()
            shutil.copy2(dest, backup / dest.name)
            save(backup / "installation.json", json.dumps(receipt, indent=2).encode())
            shutil.copyfile(jar, stage / dest.name)
            check(current(backup / dest.name) == BASE and current(stage / dest.name) == after, "Staging failed")
            game_closed()
            check(current(dest) == BASE, "Game files changed while staging")
            backup.rename(base_dir)
            try:
                (stage / dest.name).replace(dest)
                check(current(dest) == after, "Installed hash mismatch")
            except BaseException:
                if current(dest) == after:
                    shutil.copyfile(previous, stage / "restore")
                    (stage / "restore").replace(dest)
                if current(dest) == BASE:
                    base_dir.rename(backup)
                raise
        installed = True
    return dict(receipt, applied=installed, backup=str(previous) if installed else None)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--validation", type=Path, required=True)
    cli.add_argument("--jar", type=Path, required=True)
    cli.add_argument("--apply", action="store_true")
    args = cli.parse_args()
    print(json.dumps(install(GAME, args.jar.resolve(), args.validation.resolve(), args.apply)))
