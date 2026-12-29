"""Run the actual coral guard against fixed water columns, without starting Minecraft."""
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = Path("src/main/java/com/github/xandergos/terraindiffusionmc")
GUARD = ROOT / "neoforge" / PACKAGE / "compat/ecology/SubmergedPlantPlacementGuard.java"
POLICY = ROOT / "common" / PACKAGE / "world/ecology/SubmergedPlantPolicy.java"

HARNESS = """
import com.github.xandergos.terraindiffusionmc.world.ecology.SubmergedPlantPolicy;
import java.util.concurrent.atomic.LongAdder;

class CoralGuardCheck {
    static final LongAdder NON_NATURAL_TERRAIN=new LongAdder(), REJECTED=new LongAdder(), ALLOWED=new LongAdder();
    static class HabitatTrace {
        static boolean watches(int x,int z){return false;}
        static void record(int x,int y,int z,String stage,String detail){throw new AssertionError();}
    }
    record TerrainDiffusionBiomeSource(boolean naturalBiomes,int habitatRevision,String ecologyShowcase) {}
    static class TerrainDiffusionBiomeSources {
        static TerrainDiffusionBiomeSource find(TerrainDiffusionBiomeSource s){return s;}
    }
    static class NaturalEcology {
        record SurfaceSample(int biomeId,int elevation) {
            SurfaceSample climate(){return this;}
        }
        static SurfaceSample surfaceSample(WorldGenLevel l,int x,int z){return l.surface;}
    }
    static boolean warmOceanHabitat(boolean warm){return warm;}
    static class BlockPos {
        int y;
        BlockPos(int y){this.y=y;}
        int getX(){return -17;}
        int getZ(){return 40;}
        int getY(){return y;}
        BlockPos above(int dy){return new BlockPos(y+dy);}
        MutableBlockPos mutable(){return new MutableBlockPos(y);}
        static class MutableBlockPos extends BlockPos {
            MutableBlockPos(int y){super(y);}
            MutableBlockPos move(int dx,int dy,int dz){y+=dy;return this;}
        }
    }
    enum FluidTags {
        WATER, WATERLOGGED, EMPTY;
        boolean is(FluidTags t){assert t==WATER;return this!=EMPTY;}
    }
    static class WorldGenLevel {
        TerrainDiffusionBiomeSource source;
        NaturalEcology.SurfaceSample surface;
        boolean warm=true, loaded=true;
        long bits;
        int reads;
        WorldGenLevel getLevel(){return this;}
        WorldGenLevel getChunkSource(){return this;}
        WorldGenLevel getGenerator(){return this;}
        TerrainDiffusionBiomeSource getBiomeSource(){return source;}
        boolean hasChunkAt(BlockPos p){return loaded;}
        int getMinBuildHeight(){return -64;}
        boolean getBiome(BlockPos p){return warm;}
        FluidTags getFluidState(BlockPos p){
            reads++;
            int dy=p.getY()-51;
            assert dy>=0 && dy<32;
            return (bits & (1L<<dy))==0 ? FluidTags.EMPTY :
                    (dy&1)==1 ? FluidTags.WATERLOGGED : FluidTags.WATER;
        }
    }

    // PRODUCTION

    public static void main(String[] args) {
        var level=new WorldGenLevel();
        var anchor=new BlockPos(51);
        int cases=0;
        for(int mode=0; mode<9; mode++) {
            level.warm=mode!=1;
            level.loaded=mode!=6;
            level.surface=switch(mode) {
                case 2 -> new NaturalEcology.SurfaceSample(1,-3);
                case 3 -> new NaturalEcology.SurfaceSample(0,0);
                case 4,5 -> null;
                default -> new NaturalEcology.SurfaceSample(0,-10);
            };
            for(int bits=0;bits<=256;bits++) {
                level.bits=bits==256 ? 0xffffffffL : bits;
                int depth=Math.min(32,Long.numberOfTrailingZeros(~level.bits));
                boolean foreign=mode>=7;
                boolean cell=foreign || ((mode==0 || mode==5) && depth>=3);
                boolean expected=cell && depth>=4;
                int baseReads=foreign || !level.loaded ? 0 : Math.min(depth+1,3);
                for(int revision=0;revision<=2;revision++) {
                    level.source=mode==8 ? null : new TerrainDiffusionBiomeSource(
                            mode!=7,revision,mode==5 ? "showcase" : "");
                    level.reads=0;
                    assert allowsCoral(level,anchor)==cell;
                    assert level.reads==baseReads;
                    level.reads=0;
                    assert allowsCoralAnchor(level,anchor)==expected;
                    int extra=!cell ? 0 : foreign || revision==0 ? Math.min(depth+1,32) : 1;
                    assert level.reads==baseReads+extra : mode+" "+bits+" "+revision+" "+level.reads;
                    cases++;
                }
            }
        }
        System.out.println("guardCases="+cases);
    }
}
"""


class HabitatCoralTest(unittest.TestCase):
    def test_anchor_and_cell_water_reads(self):
        java, javac = runpy.run_path(str(ROOT / "tools/realism/run_fast_checks.py"))["jdk_tools"]()
        source = GUARD.read_text(encoding="utf-8")
        start = source.index("public static boolean allowsCoral(")
        end = source.index("public static boolean allowsCoralMushroom(", start)
        maximum = next(s for s in source.splitlines() if "private static final int MAX_DEPTH_READ =" in s)
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "CoralGuardCheck.java"
            file.write_text(HARNESS.replace("// PRODUCTION", maximum + "\n" + source[start:end]), encoding="utf-8")
            subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-proc:none",
                            "-cp", folder, "-d", folder, POLICY, file], cwd=folder, check=True)
            result = subprocess.run([java, "-ea", "-cp", folder, "CoralGuardCheck"],
                                    cwd=folder, stdout=subprocess.PIPE, text=True, check=True)
        self.assertEqual(result.stdout.strip(), "guardCases=6939")


if __name__ == "__main__":
    unittest.main()
