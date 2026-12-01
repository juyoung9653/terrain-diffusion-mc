"""Shared checks for the Streams shallow-bed mixins."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re

if __package__:
    from .streams_java import ROOT, java_tool, javap, method_for_descriptor
else:
    from streams_java import ROOT, java_tool, javap, method_for_descriptor

MIXINS = ROOT / "neoforge/src/main/java/com/github/xandergos/terraindiffusionmc/mixin"
CARVER = "dev.streamsreflowing.worldgen.RiverCarverFeature"
DEPTH_DESCRIPTOR = (
    "(Ldev/streamsreflowing/core/compose/ColumnPlan;"
    "Ldev/streamsreflowing/core/config/StreamsConfig;DDDJIIIID)I"
)


def default_jar(version: str) -> Path:
    appdata = os.environ.get("APPDATA")
    if not appdata:
        return Path(f"missing-StreamsReflowing-{version}.jar")
    return Path(appdata) / "PrismLauncher/instances/1.21.1 neoforge rpg/minecraft/mods" / (
        f"StreamsReflowing-1.21.1-neoforge-{version}.jar"
    )


def audit(version: str, target_class: str, braid_diagnostic: str | None = None) -> Path:
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", type=Path, default=default_jar(version))
    parser.add_argument("--java-home", type=Path,
                        default=Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    args = parser.parse_args()
    assert args.jar.is_file(), f"missing Streams JAR: {args.jar}"
    javap_path = java_tool("javap", args.java_home)
    assert javap_path, "javap was not found"

    target = javap(javap_path, args.jar, target_class, "-p", "-s", "-c")
    helper = method_for_descriptor(target, DEPTH_DESCRIPTOR)
    assert helper, f"{version} depth helper descriptor missing"
    public_depth_helpers = re.findall(
        r"(?ms)^  public static int proprietary1\([^;]+;\n    descriptor: "
        + re.escape(DEPTH_DESCRIPTOR), target)
    assert len(public_depth_helpers) == 1, "public static depth helper is no longer unique"
    assert re.search(r"(?:private|public|protected) static int proprietary1\(", helper), (
        "depth helper is no longer static int proprietary1"
    )

    invocation = target_class.rsplit(".", 1)[-1] + ".proprietary1:" + DEPTH_DESCRIPTOR
    carver = javap(javap_path, args.jar, CARVER, "-p", "-s", "-c")
    place = method_for_descriptor(
        carver, "(Lnet/minecraft/world/level/levelgen/feature/FeaturePlaceContext;)Z")
    assert place, "RiverCarverFeature.place descriptor missing"
    assert place.count(invocation) == 1, "RiverCarverFeature.place depth route changed"
    if braid_diagnostic:
        assert carver.count(invocation) == 3, "RiverCarverFeature depth-callsite count changed"
        braid = javap(javap_path, args.jar, braid_diagnostic, "-p", "-s", "-c")
        assert braid.count(invocation) == 1, "braid diagnostic depth route changed"

    mixin = MIXINS / ("StreamsShallowBed" + version.replace(".", "") + "Mixin.java")
    source = mixin.read_text(encoding="utf-8")
    required = (
        f'@Mixin(targets = "{target_class}", remap = false)',
        "@ModifyReturnValue(method = DEPTH_HELPER, at = @At(\"RETURN\"), require = 1, remap = false)",
        "private static int terrainDiffusion$preservePlannedShallowBed",
        "StreamsNaturalRiverAdapter.active(config)",
        "StreamsNaturalRiverAdapter.version(config)",
        'StreamsRecordAccess.read(plan, "inChannel")',
        'StreamsRecordAccess.read(plan, "source")',
        'StreamsRecordAccess.read(plan, "terminal")',
        'StreamsRecordAccess.number(plan, "waterSurfaceY")',
        'StreamsRecordAccess.number(plan, "bedY")',
        "ShallowRiverBedPolicy.normalizeDepth",
    )
    missing = [item for item in required if item not in source]
    assert not missing, "mixin guard contract missing: " + ", ".join(missing)
    if braid_diagnostic:
        assert "NoDecompilePermissionEver_001" not in source, "2.17.3 mixin retained 2.16.2 target"
    assert "source()" not in source and "terminal()" not in source, (
        "mixin must use the audited record access mapping for source/terminal"
    )
    return args.jar
