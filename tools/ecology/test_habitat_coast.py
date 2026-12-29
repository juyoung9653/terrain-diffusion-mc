"""Run the real coastal kernel and sediment placement on fixed columns without a server."""
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.github.xandergos.terraindiffusionmc.world.ecology"
SOURCE = ROOT / "common/src/main/java" / PACKAGE.replace(".", "/")

HARNESS = """
package com.github.xandergos.terraindiffusionmc.world.ecology;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.OceanDepthProfile;
import java.util.*;

class CoastCheck {
    record TerrainDiffusionBiomeSource(int habitatRevision, int boundUndergroundScale, int mode) {
        boolean naturalBiomes(){return true;}
        boolean independentBiomes(){return true;}
        boolean underground(){return true;}
        int undergroundProfileVersion(){return 2;}
        int naturalTerrainProfile(){return 6;}
        String ecologyShowcase(){return "";}
    }
    record ChunkGenerator(TerrainDiffusionBiomeSource getBiomeSource) {
        int getSeaLevel(){return 63;}
    }
    static class TerrainDiffusionBiomeSources {
        static TerrainDiffusionBiomeSource find(TerrainDiffusionBiomeSource s){return s;}
    }
    static class WorldScaleManager {
        static int clampScale(int s){assert 1<=s && s<=6;return s;}
        static int getCurrentScale(){throw new AssertionError();}
    }
    static class WorldPipelineModelConfig {static float nativeResolution(){return 30;}}
    static class NaturalEcology {
        record SurfaceSample(EcologyClassifier.Sample climate,short terrainBiomeId,float elevation){}
        static SurfaceSample surfaceSample(ChunkGenerator generator,int x,int z){
            int mode=generator.getBiomeSource().mode();
            int k=Math.floorMod(x*151+z*61+x*z*13,997);
            if(mode==0 || mode==3 && k%5==0) return null;
            boolean land=mode>=2 && k<420;
            short id=land ? 0 : k%7==0 ? ShoreClassifier.SHINGLE :
                    k%9==0 ? ShoreClassifier.STONY_SHORE : ShoreClassifier.COLD;
            return new SurfaceSample(new EcologyClassifier.Sample(land ? 22 : 0,0,19,1,k/1800f,.8f,k/435f),
                    id,land ? k : -1-k);
        }
    }
    static int samples;
    // HEIGHT
    // CONTEXT

    record BlockPos(int getX,int getY,int getZ) {
        BlockPos above(int n){return new BlockPos(getX,getY+n,getZ);}
        BlockPos above(){return above(1);}
        BlockPos below(){return above(-1);}
        int index(){return (getX & 15) + 16*(getZ & 15);}
    }
    static class FallingBlock {static boolean isFree(BlockState b){return b.isAir();}}
    record BlockState(Object getBlock) {
        BlockState(){this(new Object());}
        BlockState defaultBlockState(){return this;}
        boolean is(Object b){return this==b || getBlock==b;}
        boolean isSource(){return this==Blocks.WATER;}
        boolean isAir(){return this==Blocks.AIR;}
    }
    interface Blocks {
        BlockState SAND=new BlockState(new FallingBlock()),GRAVEL=new BlockState(new FallingBlock()),
                DIRT=new BlockState(),GRASS_BLOCK=new BlockState(),COARSE_DIRT=new BlockState(),
                PODZOL=new BlockState(),MUD=new BlockState(),CLAY=new BlockState(),ICE=new BlockState(),
                SNOW=new BlockState(),WATER=new BlockState(),AIR=new BlockState(),STONE=new BlockState(),
                ANDESITE=new BlockState(),ROOTS=new BlockState(),FLOW=new BlockState();
    }
    enum Biomes {
        COLD_OCEAN,FROZEN_OCEAN,OCEAN,LUKEWARM_OCEAN,WARM_OCEAN,BEACH,SNOWY_BEACH,STONY_SHORE;
        boolean is(Biomes b){return this==b;}
        Optional<Biomes> unwrapKey(){return Optional.empty();}
        Biomes location(){return this;}
        String getNamespace(){return "";}
        String getPath(){return "";}
    }
    static class BuiltInRegistries {
        static BuiltInRegistries BLOCK=new BuiltInRegistries();
        Optional<BlockState> getOptional(String key){return Optional.empty();}
        String getKey(Object b){throw new AssertionError();}
    }
    static final String GRAVEL_BEACH="",IMMERSIVE_WEATHERING_SILT="";
    static class TerrainDiffusionLifecycle {static String MOD_ID="td";}
    static class Heightmap {enum Types {WORLD_SURFACE_WG}}
    static class HabitatTrace {
        static boolean enabled(){return false;}
        static boolean watchesSoil(int x,int z){return false;}
        static boolean watches(int x,int z){return false;}
        static void record(int x,int y,int z,String stage,String detail){throw new AssertionError();}
    }
    enum Guard { OPEN, RESTORED, ICE, SNOW, ROOTS, CURRENT, FLOW, STRUCTURE, UNSUPPORTED }
    record ChunkAccess(boolean current){}
    record SurfaceRiverCurrents(int bedY,int waterY){
        static SurfaceRiverCurrents get(ChunkAccess owner,int x,int z){
            return owner.current() ? new SurfaceRiverCurrents(60,62) : null;
        }
    }
    static class WorldSurfaceRiverState {static int version(WorldGenLevel l){return 9;}}
    static class RestoredSurface {
        static boolean wasAir(WorldGenLevel l,BlockPos p){return l.guard==Guard.RESTORED && p.getY()==63;}
        static boolean wasWater(WorldGenLevel l,BlockPos p){return l.guard==Guard.RESTORED && p.getY()==62;}
    }
    static class EcoSurfaceFeature {
        record StructureProtection(){}
        static List<StructureProtection> structurePieces(WorldGenLevel l,ChunkAccess c,int x,int z){
            return l.guard==Guard.STRUCTURE ? List.of(new StructureProtection()) : List.of();
        }
        static boolean intersectsSedimentProtection(List<StructureProtection> p,BlockPos pos){return false;}
        static boolean intersectsStructureEnvelope(List<StructureProtection> p,BlockPos pos){return !p.isEmpty();}
    }
    static class StreamsWetlandCleanup {
        static boolean clean(WorldGenLevel l,ChunkGenerator g,int x,int z,List<?> pieces){return false;}
    }
    static class WorldGenLevel {
        final long seed;
        final boolean varied;
        final Guard guard;
        final Map<BlockPos,BlockState> writes=new LinkedHashMap<>();
        WorldGenLevel(long seed,boolean varied,Guard guard){this.seed=seed;this.varied=varied;this.guard=guard;}
        WorldGenLevel getLevel(){return this;}
        long getSeed(){return seed;}
        int getHeight(Heightmap.Types t,int x,int z){return 63;}
        ChunkAccess getChunk(int x,int z){return new ChunkAccess(guard==Guard.CURRENT);}
        Biomes getBiome(BlockPos p){return Biomes.COLD_OCEAN;}
        int bed(BlockPos p){return 62-(varied ? p.index()%8 : 2);}
        BlockState getBlockState(BlockPos p){
            if(writes.containsKey(p)) return writes.get(p);
            if(p.getY()==63 && (guard==Guard.RESTORED || guard==Guard.SNOW)) return Blocks.SNOW;
            if(p.getY()==62 && (guard==Guard.RESTORED || guard==Guard.ICE)) return Blocks.ICE;
            if(p.getY()==61 && guard==Guard.ROOTS) return Blocks.ROOTS;
            if(p.getY()<bed(p) && guard==Guard.UNSUPPORTED) return Blocks.AIR;
            if(p.getY()>62) return Blocks.AIR;
            if(p.getY()>bed(p)) return Blocks.WATER;
            if(p.getY()<bed(p)) return varied && p.index()%11==0 ? Blocks.AIR : Blocks.STONE;
            return varied && p.index()%3==0 ? Blocks.GRAVEL : Blocks.SAND;
        }
        BlockState getFluidState(BlockPos p){return guard==Guard.FLOW ? Blocks.FLOW : getBlockState(p);}
        boolean setBlock(BlockPos p,BlockState b,int flags){
            assert p.getY()==bed(p) && flags==2 && !writes.containsKey(p);
            assert !(b.getBlock() instanceof FallingBlock) || !getBlockState(p.below()).isAir();
            writes.put(p,b);
            return true;
        }
    }
    record FeaturePlaceContext<T>(WorldGenLevel level,ChunkGenerator chunkGenerator,BlockPos origin){}
    static class NoneFeatureConfiguration {}
    // FEATURE

    public static void main(String[] args) {
        int fields=0,columns=0,writes=0,saved=0,withMangrove=0;
        var check=new CoastCheck();
        for(long seed:new long[]{0,8984794872968810960L})
        for(int scale=1;scale<=6;scale++) for(int mode=0;mode<4;mode++){
            var contexts=new CoastalContext[3];
            for(int revision=0;revision<=2;revision++)
                contexts[revision]=new CoastalContext(new ChunkGenerator(new TerrainDiffusionBiomeSource(revision,scale,mode)));
            for(int x=-18;x<=17;x++) for(int z=-18;z<=17;z++) {
                var direct=contexts[0].sample(x,z,seed);
                var interpolated=contexts[0].sedimentSample(x,z,seed);
                if(direct.weighted()>0) withMangrove++;
                for(int r=1;r<=2;r++){
                    assert direct.equals(contexts[r].sample(x,z,seed));
                    assert interpolated.equals(contexts[r].sedimentSample(x,z,seed));
                }
                fields++;
            }
            for(int start:new int[]{-32,-16,0,16}){
                Map<BlockPos,BlockState> expected=null;
                int baseline=0;
                for(int r=0;r<=2;r++){
                    var level=new WorldGenLevel(seed,mode!=1,Guard.OPEN);
                    samples=0;
                    boolean changed=check.place(new FeaturePlaceContext<>(level,contexts[r].generator,new BlockPos(start,-64,start)));
                    assert changed==!level.writes.isEmpty();
                    if(mode==1) assert samples==(r==2 ? 256 : 512) : samples;
                    if(r==0){expected=level.writes;baseline=samples;}
                    else assert expected.equals(level.writes);
                    if(r==1) assert samples==baseline;
                    if(r==2){assert samples<=baseline;saved+=baseline-samples;}
                }
                columns+=256;
                writes+=expected.size();
            }
        }
        assert withMangrove>0 && writes>0 && saved>0;
        for(int r=1;r<=2;r++){
            var generator=new ChunkGenerator(new TerrainDiffusionBiomeSource(r,1,1));
            Map<BlockPos,BlockState> open=null;
            for(Guard guard:Guard.values()){
                var level=new WorldGenLevel(0,false,guard);
                check.place(new FeaturePlaceContext<>(level,generator,new BlockPos(-16,-64,0)));
                if(guard==Guard.OPEN){open=level.writes;assert !open.isEmpty();}
                else if(guard==Guard.RESTORED) assert open.equals(level.writes);
                else assert level.writes.isEmpty() : guard;
            }
        }
        System.out.println("fields="+fields+" mangrove="+withMangrove+" columns="+columns+" writes="+writes+" reused="+saved);
    }
}
"""


def run_cases():
    runner = runpy.run_path(str(ROOT / "tools/realism/run_fast_checks.py"))
    java, javac = runner["jdk_tools"]()
    height = (SOURCE.parent / "HeightConverter.java").read_text(encoding="utf-8")
    context = (SOURCE / "CoastalContext.java").read_text(encoding="utf-8")
    feature = (SOURCE / "EcoCoastalSedimentFeature.java").read_text(encoding="utf-8")
    # Keep the production method bodies. Count calls only in this disposable copy.
    context = context[context.index("final class CoastalContext"):].replace(
        "com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource", "TerrainDiffusionBiomeSource")
    start = context.index("{", context.index("Sample sedimentSample(")) + 1
    context = context[:start] + "samples++;" + context[start:]
    feature = feature[feature.index("public boolean place("):feature.rindex("}")].replace(
        "net.minecraft.world.level.block.FallingBlock", "FallingBlock")
    code = HARNESS.replace("// HEIGHT", "static " + height[height.index("public class HeightConverter"):])
    code = code.replace("// CONTEXT", "static " + context).replace("// FEATURE", feature)
    with tempfile.TemporaryDirectory() as folder:
        file = Path(folder) / "CoastCheck.java"
        file.write_text(code, encoding="utf-8")
        subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-proc:none", "-cp", folder,
                        "-sourcepath", runner["SOURCE_PATH"], "-d", folder, file], cwd=folder, check=True)
        result = subprocess.run([java, "-ea", "-cp", folder, PACKAGE + ".CoastCheck"],
                                cwd=folder, stdout=subprocess.PIPE, text=True, check=True)
        return result.stdout.strip()


class HabitatCoastTest(unittest.TestCase):
    def test_identical_samples_and_sediment_writes(self):
        self.assertIn("columns=49152", run_cases())


if __name__ == "__main__":
    unittest.main()
