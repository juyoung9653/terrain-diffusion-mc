"""Java 21, no server. Pass --bcc and --fastutil to use other local jar locations."""
import argparse
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
SOURCE = HERE.parents[1] / "src/main/java/dev/juyoung/bettercubiclod"

# Only the level, terrain and structure inputs are fake. Compile the original
# planner against BCC's CubePos, BuriedCubes, CubeTrackingView and CubeViewTracker.
STUBS = {
    "net.minecraft.world.level.ChunkPos": """
public final class ChunkPos {
    public static long asLong(int x,int z) { return ((long)z<<32) | (x & 0xffffffffL); }
    public static int getX(long pos) { return (int)pos; }
    public static int getZ(long pos) { return (int)(pos>>32); }
}""",
    "net.minecraft.world.level.levelgen.structure.BoundingBox": """
public record BoundingBox(int minX,int minY,int minZ,int maxX,int maxY,int maxZ) {}""",
    "net.minecraft.world.level.levelgen.structure.StructureStart": """
import java.util.List;
public record StructureStart(Object getStructure,BoundingBox getBoundingBox,List<Piece> getPieces) {
    public static class Vanilla {}
    public record Piece(BoundingBox getBoundingBox) {}
    public boolean isValid() { return true; }
}""",
    "net.minecraft.server.level.ServerLevel": """
import dev.fallingcloud.bettercubicchunks.server.*;
import java.util.*;
public final class ServerLevel implements ICubicServerLevel {
    private final CubicServerLevel cubes = new CubicServerLevel(this);
    public CubicServerLevel bcc$cubic() { return cubes; }
    public int getMinSection() { return -4; }
    public int getMaxSection() { return 46; }
    public long getGameTime() { return 1; }
    public ServerLevel getServer() { return this; }
    public boolean isSameThread() { return true; }
    public final List<Player> players = new ArrayList<>();
    public List<Player> players() { return players; }
    public record Player(UUID getUUID,double getX,double getY,double getZ,int getBlockY,
                         boolean isAlive,boolean isRemoved,boolean isInWater,boolean isSpectator) {
        public Velocity getDeltaMovement() { return new Velocity(); }
        public double getEyeY() { return getY+1.6; }
        public Velocity getLookAngle() { var look=new Velocity(); look.x=1; return look; }
    }
    public static final class Velocity { public double x,y,z; }
}""",
    "dev.juyoung.bettercubiclod.TerrainDimensions": """
final class TerrainDimensions {
    static boolean isCubicTerrain(net.minecraft.server.level.ServerLevel l) { return true; }
}""",
    "dev.juyoung.bettercubiclod.SubsurfaceBoundary": """
final class SubsurfaceBoundary {
    long waterTicks,lightChecks;
    void inspect(dev.fallingcloud.bettercubicchunks.server.CubicServerLevel c,long k) {
        throw new AssertionError("Unrequested block inspection");
    }
}""",
    "com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig": """
public class TerrainDiffusionConfig { public static int tileSize() { return 512; } }""",
    "com.github.xandergos.terraindiffusionmc.world.HeightConverter": """
public class HeightConverter {
    public static int convertToMinecraftHeight(short h, int scale, int profile) { return h; }
}""",
    "com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState": """
public record WorldOrogenyRiverState(int scale,int terrainProfile) {
    public static WorldOrogenyRiverState settings() { return new WorldOrogenyRiverState(2,1); }
}""",
    "com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider": """
public class LocalTerrainProvider {
    public static final LocalTerrainProvider TILE = new LocalTerrainProvider();
    public static LocalTerrainProvider peekInstance() { return TILE; }
    public boolean available=true;
    public LocalTerrainProvider peekHeightmap(int z,int x,int endZ,int endX) { return available ? this : null; }
    public short[][] heightmap = new short[512][512];
    public LocalTerrainProvider orogenyWater;
    public int minX,minZ;
    public short[][] surfaceY;
    public boolean contains(int x,int z) {
        return x>=minX && z>=minZ && z-minZ<surfaceY.length && x-minX<surfaceY[z-minZ].length;
    }
}""",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bcc", type=Path, default=ROOT / "build/cubic-bench/bcc"
                        / "bettercubicchunks-neoforge-1.21.1-0.1.10.jar")
    parser.add_argument("--fastutil", type=Path)
    parser.add_argument("--jdk", type=Path)
    args = parser.parse_args()
    if not args.fastutil:
        cache = Path(os.environ.get("GRADLE_USER_HOME") or ROOT / ".gradle") / "caches/modules-2/files-2.1/it.unimi.dsi/fastutil/8.5.12"
        args.fastutil = next(cache.glob("*/fastutil-8.5.12.jar"), None)
    for name, path in [("bcc", args.bcc), ("fastutil", args.fastutil)]:
        if path is None or not path.is_file():
            parser.error(f"Provide --{name} with a local JAR path")

    def tool(name):
        return args.jdk / "bin" / name if args.jdk else name

    with TemporaryDirectory(dir=HERE) as tmp:
        work = Path(tmp)
        sources = [SOURCE / "SubsurfacePrefetch.java", SOURCE / "SubsurfaceStructures.java",
                   HERE / "CubicServerLevel.java", HERE / "UndergroundCheck.java"]
        for full_name, body in STUBS.items():
            package, cls = full_name.rsplit(".", 1)
            source = work / (cls + ".java")
            source.write_text(f"package {package};\n{body}\n", encoding="utf8")
            sources.append(source)
        cp = os.pathsep.join(map(str, [work, args.bcc, args.fastutil]))
        subprocess.run([tool("javac"), "--release", "21", "-proc:none", "-encoding", "UTF-8",
                        "-cp", cp, "-d", work, *sources], check=True)
        subprocess.run([tool("java"), "-ea", "-cp", cp, "UndergroundCheck"], check=True)


if __name__ == "__main__":
    main()
