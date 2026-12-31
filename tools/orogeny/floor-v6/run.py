"""Run the production v6 placement and current methods on in-memory columns. No game startup."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
SRC = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"


def part(text, first, stop):
    start = text.index(first)
    return text[start:text.index(stop, start)]


def run():
    if os.environ.get("JAVA_HOME"):
        java = Path(os.environ["JAVA_HOME"]) / "bin"
    elif shutil.which("javac"):
        java = Path(shutil.which("javac")).parent
    else:
        java = Path(os.environ["APPDATA"]) / "PrismLauncher/java/java-runtime-delta/bin"
    river = SRC / "world/river"
    client = ROOT / "neoforge/src/main/java/com/github/xandergos/terraindiffusionmc/client"
    materials = (client.parent / "compat/terrainslabs/RegionalBedMaterial.java").read_text(encoding="utf8")
    writer = (river / "OrogenyRiverWaterPlacer.java").read_text(encoding="utf8")
    currents = (river / "SurfaceRiverCurrents.java").read_text(encoding="utf8")
    surface = (SRC / "world/ecology/EcoSurfaceFeature.java").read_text(encoding="utf8")
    banks = part(surface, "if (stands && material == FeatureEcologyMath.SurfaceMaterial.GRASS",
                 "if (material == FeatureEcologyMath.SurfaceMaterial.SAND) {")
    stand = (SRC / "world/ecology/StandEcology.java").read_text(encoding="utf8")
    # Only swap the game-facing types. Keep the actual planning arrays, hydraulic calculation,
    # block writer, current encoder and current rebind logic in the compiled test.
    classes = {
        "BankProbe": (HERE / "BankProbe.java.in").read_text(encoding="utf8")
            .replace("// SURFACE_RULE", banks)
            .replace("// WATER_SEARCH", stand[stand.index("    static boolean nearWater("):stand.rindex("}")]),
        "OrogenyWaterTile": (SRC / "hydrology/OrogenyWaterTile.java").read_text(encoding="utf8"),
        "RiverCrest": (client / "RiverCrest.java").read_text(encoding="utf8"),
        "RiverPlayerDrift": (client / "RiverPlayerDrift.java").read_text(encoding="utf8"),
        "SurfaceRiverHydraulics": (river / "SurfaceRiverHydraulics.java").read_text(encoding="utf8"),
        "RegionalBedMaterial":
            part(materials, "public final class RegionalBedMaterial", "    private static void coast(")
            + "    private static void coast(WorldGenLevel l, ChunkAccess c, BlockPos p) {}\n"
            + materials[materials.index("    private static String submergedSlab("):],
        "OrogenyRiverWaterPlacer":
            part(writer, "public final class OrogenyRiverWaterPlacer", "    public static void protectCarving(")
            + "}\n",
        "SurfaceRiverCurrents":
            part(currents, "public final class SurfaceRiverCurrents", "    public static void copy(")
            + part(currents, "    public static Vec3 flow(", "    private static ChunkAccess unwrap(")
            + "    private static ChunkAccess unwrap(ChunkAccess chunk) { return chunk; }\n"
            + currents[currents.index("    private static boolean validLocal("):],
    }
    with tempfile.TemporaryDirectory(prefix="floor-v6-") as temp:
        tmp = Path(temp)
        for name, source in classes.items():
            fragment = "\n".join(s for s in source.splitlines() if not s.startswith(("import ", "package ")))
            (tmp / (name + ".java")).write_text("import java.util.*;\n" + fragment, encoding="utf8")
        subprocess.run([java / "javac", "-proc:none", "--release", "21", "-encoding", "UTF-8", "-d", tmp,
                        HERE / "FloorProbe.java", *tmp.glob("*.java")], check=True, cwd=tmp)
        subprocess.run([java / "java", "-ea", "-cp", tmp, "FloorProbe"], check=True, cwd=tmp)
        subprocess.run([java / "java", "-ea", "-cp", tmp, "BankProbe"], check=True, cwd=tmp)


if __name__ == "__main__":
    run()
