"""Exercise the installed Voxy geometry methods. No game, world, GPU or changes to installed JARs.

Default inputs model dry, opaque, axis-aligned half slabs. Pass --hex FULL BOTTOM TOP
to repeat with observed VoxySlabProbe model data. The harness supplies raw packed
states, a small model lookup and an in-memory quad sink. All mesh generation,
bitmasks, face queries and scan merging are from the installed JAR.
"""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
PRISM = Path(os.environ.get("APPDATA", ".")) / "PrismLauncher"
MODS = PRISM / "instances/1.21.1 neoforge rpg/minecraft/mods"

STUBS = {
    "me.cortex.voxy.commonImpl.VoxyCommon": """
        public static boolean isVerificationFlagOn(String name) { return true; }""",
    "me.cortex.voxy.common.util.MemoryBuffer": """
        public long address;
        public MemoryBuffer(long bytes) {}
        public void free() {}""",
    "org.lwjgl.system.MemoryUtil": """
        public static final java.util.List<Long> quads = new java.util.ArrayList<>();
        public static void memPutLong(long ptr, long value) { quads.add(value); }""",
    "me.cortex.voxy.common.world.other.Mapper": """
        public static int getBlockId(long state) { return (int)((state >>> 27) & 0xfffff); }
        public static boolean isAir(long state) { return getBlockId(state) == 0; }
        public static int getLightId(long state) { return (int)(state >>> 56); }""",
    "me.cortex.voxy.client.core.model.ModelFactory": """
        public long[] metadata = new long[4];
        public int[] _unsafeRawAccess() { return new int[] {0,1,2,3}; }
        public int getModelId(int id) { return id; }
        public long getModelMetadataFromClientId(int id) { return metadata[id]; }""",
}


def run(args):
    jar = args.jar or args.mods / "voxy-0.2.12-alpha.jar"
    print("Voxy", sha256(jar.read_bytes()).hexdigest(), flush=True)
    with ZipFile(args.mods / "terrain_slabs-neoforge-3.5.2-ts.2.jar") as ts:
        for name, low, high in [("bottom", 0, 8), ("top", 8, 16)]:
            model = json.loads(ts.read(f"assets/terrain_slabs/models/block/grass_slab_{name}.json"))
            if not all(e["from"][1] == low and e["to"][1] == high for e in model["elements"]):
                raise ValueError(f"Unexpected grass slab shape: {name}")
    with TemporaryDirectory() as tmp:
        files = []
        for qualified, body in STUBS.items():
            package, name = qualified.rsplit(".", 1)
            source = Path(tmp) / (name + ".java")
            source.write_text(f"package {package}; public class {name} {{ {body} }}", encoding="utf8")
            files.append(source)
        subprocess.run([args.bin / "javac.exe", "--release", "21", "-proc:none", "-cp", jar, "-d", tmp,
                        *files, HERE / "SlabFaces.java"], check=True)
        subprocess.run([args.bin / "java.exe", "-Xverify:all", "-cp", os.pathsep.join([tmp, str(jar)]),
                        "SlabFaces", *args.hex, "baseline" if args.baseline else "fixed"], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mods", type=Path, default=MODS)
    parser.add_argument("--jar", type=Path, help="Test this Voxy JAR without installing it")
    parser.add_argument("--baseline", action="store_true", help="Require exactly the four original missing faces")
    parser.add_argument("--bin", type=Path, default=PRISM / "java/java-runtime-delta/bin")
    # ModelFactory: 0x07 flush full face, 0x04 side half face, 0x0a inset face.
    parser.add_argument("--hex", nargs=3, default=["40070707070707", "040404040a07", "04040404070a"])
    run(parser.parse_args())
