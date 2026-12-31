"""Verify the supported trading and locate APIs in the installed JARs without loading Minecraft."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile

PROJECT = Path(__file__).resolve().parents[1]


def find_jar(mods, pattern):
    candidates = sorted(mods.glob(pattern))
    if len(candidates) != 1:
        raise ValueError(f"Expected one {pattern} in {mods}, found {len(candidates)}")
    return candidates[0]


def inspect_class(javap, jar, name):
    result = subprocess.run(
        [javap, "-p", "-c", "-s", "-classpath", str(jar), name],
        capture_output=True, check=True, timeout=15,
    )
    # Only ASCII signatures matter. javap can emit item names in a local Windows code page.
    return result.stdout.decode("ascii", errors="replace")


def verify(javap, mods):
    supplementaries = find_jar(mods, "supplementaries-1.21.1-*.jar")
    visible_traders = find_jar(mods, "visibletraders-*.jar")
    neoforge = PROJECT.parents[1] / "neoforge/build/moddev/artifacts/neoforge-21.1.264.jar"
    supplementaries_package = "net.mehvahdjukaar.supplementaries.common.entities.trades"
    contracts = (
        (supplementaries, f"{supplementaries_package}.RandomAdventurerMapListing", (
            "getOffer(net.minecraft.world.entity.Entity, net.minecraft.util.RandomSource)",
            "AdventurerMapsHandler.createMapOrQuill:",
        )),
        (supplementaries, f"{supplementaries_package}.AdventurerMapsHandler", (
            "StructureLocator.findNearestStructure:",
            "MapItem.renderBiomePreviewMap:",
            "createStructureMap(net.minecraft.server.level.ServerLevel, net.minecraft.core.BlockPos,",
        )),
        (supplementaries, "net.mehvahdjukaar.supplementaries.common.worldgen.FairRingIterator", (
            "FairRingIterator(java.util.List<java.lang.Integer>, long, boolean)",
        )),
        (visible_traders, "net.ramixin.visibletraders.mixins.VillagerMixin", (
            "visibleTraders_NeoForge$lockedOffers:Ljava/util/List;",
            "MerchantOffers.removeLast:",
            "MerchantOffers.addAll:",
        )),
        (visible_traders, "net.ramixin.visibletraders.ServerPlayerDuck", (
            "visibleTraders$wrapAndSendMerchantOffers(",
        )),
        (neoforge, "net.minecraft.server.level.ServerChunkCache", (
            "getChunkFutureMainThread(int, int, net.minecraft.world.level.chunk.status.ChunkStatus, boolean)",
            "scheduleChunkGenerationTask:",
        )),
        (neoforge, "net.minecraft.world.level.chunk.ChunkGeneratorStructureState", (
            "ringPositions:Ljava/util/Map;",
        )),
        (neoforge, "net.minecraft.world.level.levelgen.structure.StructureCheck", (
            "StructurePlacement.applyAdditionalChunkRestrictions:(IIJ)Z",
        )),
        (neoforge, "net.minecraft.world.item.MapItem", (
            "net/minecraft/server/level/ServerLevel.getBiome:(Lnet/minecraft/core/BlockPos;)",
        )),
    )
    for jar, name, expected in contracts:
        bytecode = inspect_class(javap, jar, name)
        for fragment in expected:
            if fragment not in bytecode:
                raise AssertionError(f"{jar.name}: {name} has no {fragment}")


def verify_patch(javap, patch):
    with ZipFile(patch) as archive:
        if archive.testzip() is not None:
            raise AssertionError("Unreadable patch archive")
        config = json.loads(archive.read("supplementaries_async_maps.mixins.json"))
        for mixin in config["mixins"]:
            archive.getinfo(config["package"].replace(".", "/") + "/" + mixin + ".class")
        if b"${version}" in archive.read("META-INF/neoforge.mods.toml"):
            raise AssertionError("Unresolved version")

    package = "dev.juyoung.asyncmaps."
    classes = ["DestinationSearch", "AsyncMaps", "MapPreview", "mixin.ListingMixin"]
    instructions = "\n".join(inspect_class(javap, patch, package + name) for name in classes)
    for blocking in (".getChunk:", ".getChunkFuture:", ".managedBlock:", "CompletableFuture.join:",
                     "CompletableFuture.get:", "StructureLocator.findNearestStructure:", ".getRingPositionsFor:"):
        if blocking in instructions:
            raise AssertionError(f"Blocking operation in patch: {blocking}")
    for required in ("asyncMaps$request:", "CompletableFuture.getNow:", ".addRegionTicket:", ".removeRegionTicket:",
                     "StructurePlacement.applyAdditionalChunkRestrictions:(IIJ)Z",
                     "AdventurerMapsHandler.createStructureMap:", ".addReference:", "visibleTraders$wrapAndSendMerchantOffers:"):
        if required not in instructions:
            raise AssertionError(f"Missing operation in patch: {required}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--mods", required=True, type=Path)
    parser.add_argument("--patch", type=Path)
    args = parser.parse_args()
    javap_name = "javap.exe" if os.name == "nt" else "javap"
    javap = args.java_home / "bin" / javap_name if args.java_home else shutil.which("javap")
    if not javap or not Path(javap).is_file():
        parser.error("Pass --java-home for a JDK 21+ installation")
    verify(str(javap), args.mods)
    verify_patch(str(javap), args.patch or find_jar(PROJECT / "build/libs", "supplementaries-async-maps-*.jar"))
    print("PASS: installed signatures, mixin packaging and nonblocking calls in the compiled patch")


if __name__ == "__main__":
    main()
