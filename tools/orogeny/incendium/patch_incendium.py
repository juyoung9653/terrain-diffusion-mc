"""Build a local compatibility JAR from a local Incendium 5.4.4 JAR, for MC 1.21.1 only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import zipfile

SHA256 = "285a4f69fe2391f2175f7fc9316d727a39c79bdd214923c59284d569bce656f4"
DEFAULT_JAR = Path(os.environ.get("APPDATA", ".")) / (
    "PrismLauncher/instances/1.21.1 neoforge rpg/minecraft/mods/Incendium_1.21.x_v5.4.4.jar"
)
MARKER = "execute unless entity @s[type=minecraft:marker] run return 0\n"
HELPER = "as @e[type=marker,tag=in.helper_entity,limit=1]"
PIVOT = 'summon marker ~ ~ ~ {Tags:["in.checked","in.pivot","in.inferno_entity","td_incendium.local"]}'


def vector(distance, rotation=""):
    # Never tp an existing entity to the origin. NeoForge setPosRaw loads that chunk.
    # execute summon registers a fresh marker directly at its calculated position.
    return (f"execute {rotation}in minecraft:the_nether positioned 0.0 0.0 0.0 "
            f"positioned ^ ^ ^{distance} summon minecraft:marker run function td_incendium:vector")


def overlay(jar):
    if hashlib.sha256(jar.read_bytes()).hexdigest() != SHA256:
        raise ValueError("Expected the reviewed Incendium 5.4.4 JAR for 1.21.1")
    with zipfile.ZipFile(jar) as archive:
        prefix = "data/incendium/function/"
        source = {k[len(prefix):-11]: archive.read(k).decode().replace("\r\n", "\n")
                  for k in archive.namelist() if k.startswith(prefix) and k.endswith(".mcfunction")}
    changes = {}

    def edit(name, before, after):
        old = changes.get(name, source[name])
        if old.count(before) != 1:
            raise ValueError(f"Expected one match in {name}: {before}")
        changes[name] = old.replace(before, after)

    load = source["technical/load"]
    changes["technical/load"] = load[:load.index("#> Forceloading")] + load[load.index("#> ID Tracking"):]
    # Keep the public entry point and its scheduled caller. Old markers are inert
    # and may be needed to identify old saves, so don't destroy them on reload.
    changes["technical/summon_helper"] = "return 0\n"
    edit("misc/aim", "function incendium:technical/summon_helper\n", "")
    edit("misc/aim", HELPER, "summon minecraft:marker")
    changes["misc/aim/helper"] = MARKER + "\n".join((
        vector("1.0"),
        "tp @s ~ ~ ~ ~ ~",
        "data modify storage incendium:temp aim.rotation set from entity @s Rotation",
        "kill @s", ""))
    bow = "item/multiplex_crossbow/arrow/"
    edit(bow + "init", HELPER + " in minecraft:overworld", "summon minecraft:marker")
    changes[bow + "helper"] = MARKER + "\n".join((
        "tp @s ~ ~ ~ ~ ~",
        "function incendium:item/multiplex_crossbow/arrow/rotate",
        vector("1.05", "rotated as @s "),
        "data modify storage incendium:temp aim.rotation set from entity @s Rotation",
        "kill @s", ""))
    helm = "item/scouts_battle_helm/"
    edit(helm + "main", HELPER, "summon minecraft:marker")
    changes[helm + "helper"] = MARKER + source[helm + "helper"].rstrip() + "\nkill @s\n"
    # The boss already keeps its own chunk loaded. A resumed old fight may not
    # have a local pivot yet. Ignore any legacy overworld pivot when rotating.
    armor = "hovering_inferno/armor/"
    edit(armor + "summon",
         'execute in minecraft:overworld run summon marker 0.0 0.0 0.0 {Tags:["in.checked", "in.pivot", "in.inferno_entity"]}',
         "execute at @e[type=blaze,tag=in.hovering_inferno,distance=..25,limit=1,sort=nearest] run " + PIVOT)
    local = "@e[type=marker,tag=in.pivot,tag=td_incendium.local,limit=1]"
    edit(armor + "main", "execute if entity @s[tag=in.shield] rotated as @e[type=marker,tag=in.pivot]",
         f"execute if entity @s[tag=in.shield] unless entity {local} run {PIVOT}\n"
         f"execute if entity @s[tag=in.shield] rotated as {local}")
    result = {f"{prefix}{k}.mcfunction": v for k, v in changes.items()}
    result["data/td_incendium/function/vector.mcfunction"] = (
        MARKER + "data modify storage incendium:temp aim.vector set from entity @s Pos\nkill @s\n")
    # Opt-in only. Vanilla records no owner for a /forceload ticket. Never
    # invoke automatically or when another system also needs this chunk.
    result["data/td_incendium/function/migrate.mcfunction"] = (
        "execute in minecraft:overworld positioned 0.0 0.0 0.0 "
        "unless entity @e[type=marker,tag=in.helper_entity,tag=smithed.entity,distance=..0.001] run return 0\n"
        "execute in minecraft:overworld run forceload remove 0 0\n"
        "execute in minecraft:overworld positioned 0.0 0.0 0.0 "
        "run kill @e[type=marker,tag=in.helper_entity,tag=smithed.entity,distance=..0.001]\n")

    return {name: text.encode("utf8") for name, text in result.items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--out", type=Path, required=True, help="New JAR path in the workspace build directory")
    args = parser.parse_args()
    out = args.out.resolve()
    if out.suffix != ".jar" or out == args.jar.resolve() or out.exists():
        parser.error("Choose a new .jar file. Existing files cannot be replaced.")
    changes = overlay(args.jar)
    out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.jar) as src:
        old = set(src.namelist())
        if len(old) != len(src.namelist()) or len(old & changes.keys()) != 10 or len(changes) != 12:
            raise ValueError("Unexpected Incendium functions")
        with zipfile.ZipFile(out, "x") as dst:
            for item in src.infolist():
                original = src.read(item)
                dst.writestr(item, changes.get(item.filename, original))
            for name in sorted(changes.keys() - old):
                dst.writestr(zipfile.ZipInfo(name), changes[name])
    with zipfile.ZipFile(out) as dst, zipfile.ZipFile(args.jar) as src:
        if dst.testzip() or set(dst.namelist()) != old | changes.keys():
            raise ValueError("Incomplete output")
        for name in dst.namelist():
            expected = changes[name] if name in changes else src.read(name)
            if dst.read(name) != expected:
                raise ValueError(name)
    print(hashlib.sha256(out.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
