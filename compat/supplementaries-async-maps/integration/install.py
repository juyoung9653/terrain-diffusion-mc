"""Verify the two independent add-ons against a reviewed integrated-server run."""
import argparse
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "tools/memory_probe"))
import disk_libraries

GAME = Path(os.environ["APPDATA"]) / "PrismLauncher/instances/1.21.1 neoforge rpg/minecraft"


def check(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as f:
        return file_digest(f, "sha256").hexdigest()


def read(path):
    return json.loads(path.read_bytes())


def closed():
    ps = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"
    script = r"""
    $ErrorActionPreference = 'Stop'
    foreach ($p in (Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'")) {
        if (-not $p.CommandLine -or $p.CommandLine -match '1\.21\.1 neoforge rpg|org\.prismlauncher\.|net\.minecraft\.client\.main|--launchTarget\s+"?(?:neoforge|forge)client') {exit 1}
    }
    Write-Output closed
    """
    result = subprocess.run([ps, "-NoProfile", "-NonInteractive", "-Command", script],
                            capture_output=True, timeout=25)
    check(result.returncode == 0 and result.stdout.strip() == b"closed", "Close Minecraft before installation")


def validate(path, jars):
    ev = read(path)
    run = path.parent
    check(ev["schema"] == "supplementaries-async-maps-1" and ev["status"] == "passed"
          and ev["exitCode"] == 0 and ev["startedNs"] < ev["finishedNs"], "Unsuccessful run")
    for name, key in (("trade-receipt.json", "receiptSha256"), ("launcher-output.txt", "logSha256"),
                      ("input-manifest.json", "manifestSha256"), ("map-test-inputs.json", "inputsSha256")):
        check(digest(run / name) == ev[key], f"Changed test evidence: {name}")
    for log in (run / "launcher-output.txt", run / "logs/latest.log"):
        text = log.read_text(encoding="utf-8", errors="replace")
        check(text and not re.search(r"AccessDeniedException|ZipException|/FATAL|MixinApplyError|InvalidInjectionException",
                                     text, re.I), f"Check log before installation: {log}")
    receipt = read(run / "trade-receipt.json")
    check(receipt == ev["receipt"] and receipt["status"] == "passed" and receipt["pendingBlocked"]
          and receipt["readyAvailable"] and receipt["duplicateRejected"] and receipt["pendingTicks"] >= 1
          and receipt["maxTickGapMillis"] < 40000 and receipt["endTick"] > receipt["startTick"]
          and receipt["mapId"] >= 0 and receipt["requestMillis"] < 1000, "Missing map verification")
    light = receipt["light"]
    check(light["status"] == "passed", "Missing surface verification")
    for site, coords in (("grass", [(368,-138), (367,-144), (367,-138), (369,-138)]),
                         ("snow", [(417,-139), (416,-139), (418,-139), (417,-138)])):
        rows = light[site]["chunks"]
        check(digest(run / "screenshots" / f"td-check-{site}.png") == ev["photos"][site], "Changed capture")
        check([(r["x"], r["z"]) for r in rows] == coords and all(
            r["openSky"] == 256 and r["shaded"] > 0 and r["snow"] == (256 if site == "snow" else 0)
            for r in rows), f"Failed surface checks: {site}")
    expected = {}
    for jar, key in zip(jars, ("jarSha256", "lightJarSha256"), strict=True):
        side = read(jar.with_name(jar.name + ".validation.json"))
        check(jar.suffix == ".jar" and side["jarSha256"] == ev[key] == digest(jar)
              and side["evidenceSha256"] == digest(path)
              and (ROOT / side["validation"]).resolve() == path.resolve(), f"Unverified add-on: {jar.name}")
        with ZipFile(jar) as z:
            check(not z.testzip() and "META-INF/neoforge.mods.toml" in z.namelist()
                  and not any(n.startswith("dev/juyoung/tradetest/") for n in z.namelist()), "Invalid add-on")
        expected[jar.name] = ev[key]
    check(len(expected) == 2 and expected.keys().isdisjoint(ev["mods"]), "Expected two new JARs")
    return ev["mods"], expected


def install(mods, jars, baseline, expected, apply):
    check(mods.resolve() == mods.absolute(), "Redirected mods folder")
    td, = mods.glob("NeoForge-terrain-diffusion-mc-*.jar")
    lib, = mods.glob("terrain-diffusion-onnxruntime-library-*.jar")
    disk_libraries.verify(td.with_name(td.name + ".onnx-receipt.properties"), lib, td)
    active = {f.name: digest(f) for f in mods.glob("*.jar")}
    if active == baseline | expected:
        return "already installed"
    check(active == baseline, "Instance differs from the tested mod set")
    if not apply:
        return "verified only"
    closed()
    added = []
    with TemporaryDirectory(dir=mods.parent) as tmp:
        for jar in jars:
            staged = Path(tmp) / jar.name
            staged.write_bytes(jar.read_bytes())
            check(digest(staged) == expected[jar.name], "Artifact changed while staging")
        closed()
        try:
            for jar in jars:
                dest = mods / jar.name
                # Windows rename refuses to replace an existing destination.
                check(not os.path.lexists(dest), "Destination already exists")
                (Path(tmp) / jar.name).rename(dest)
                added.append(dest)
            check(all(digest(f) == expected[f.name] for f in added), "Installed JAR mismatch")
        except BaseException:
            for f in reversed(added):
                if digest(f) == expected[f.name]:
                    f.rename(Path(tmp) / f.name)
            raise
    return "installed"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--validation", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--light-jar", type=Path, required=True)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    jars = [args.jar, args.light_jar]
    baseline, proposed = validate(args.validation, jars)
    status = install(GAME / "mods", jars, baseline, proposed, args.apply)
    print(json.dumps(dict(status=status, added=proposed, validation=digest(args.validation))))
