"""Exercise the production freeze loop with deterministic biome, chunk and current inputs."""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SNOW = (ROOT / 'common/src/main/java/com/github/xandergos/terraindiffusionmc'
        / 'compat/snow/NaturalSnowCover.java')
FILTER = (ROOT / 'neoforge/src/main/java/com/github/xandergos/terraindiffusionmc'
          / 'mixin/NaturalSnowBiomeFilterMixin.java')

# Compile the generation-only methods in isolation. No world, mod installation or Gradle needed.
HARNESS = """
import java.util.*;

class FreezeCheck {
    static class BlockPos {
        int x, y, z;
        BlockPos(int x,int y,int z){this.x=x;this.y=y;this.z=z;}
        int getX(){return x;} int getY(){return y;} int getZ(){return z;}
        int index(){return (x & 15) + (z & 15) * 16;}
        BlockPos above(){return new BlockPos(x,y+1,z);}
        static class MutableBlockPos extends BlockPos {
            MutableBlockPos(){super(0,0,0);}
            void set(int x,int y,int z){this.x=x;this.y=y;this.z=z;}
        }
    }
    enum Blocks {
        WATER, ICE, OTHER, SNOW, SAND, GRAVEL;
        Blocks defaultBlockState(){return this;}
    }
    static class SnowLayerBlock {static int LAYERS=0;}
    record BlockState(Blocks type,boolean isSource,int layers) {
        BlockState(Blocks type,boolean source){this(type,source,0);}
        int getValue(int prop){return layers;}
        boolean is(Blocks b){return b==type;}
        BlockState getFluidState(){return this;}
    }
    record Current(int bedY,int waterY,double flowX,double flowZ) {}
    static class ChunkAccess {
        final Current[] currents = new Current[256];
        BlockState water=new BlockState(Blocks.WATER,true);
        BlockState getBlockState(BlockPos pos){return water;}
    }
    static class SurfaceRiverCurrents {
        static Current get(ChunkAccess owner,int x,int z){return owner.currents[x+16*z];}
    }
    static class Level {static int OVERWORLD=0;}
    static class TerrainDiffusionConfig {static int tileSize(){return 128;}}
    static class NaturalEcology {
        static int habitatRevision(ChunkGenerator g){return g.revision;}
        static void surfaceSample(ChunkGenerator g,int x,int z){}
    }
    static class HabitatTrace {
        static boolean enabled(){return false;}
        static boolean watches(int x,int z){return false;}
        static void record(int x,int y,int z,String stage,String detail){}
    }
    static class Registries {static int PLACED_FEATURE=1;}
    static class MiscOverworldPlacements {static int FREEZE_TOP_LAYER=1;}
    static class Heightmap {enum Types {MOTION_BLOCKING, MOTION_BLOCKING_NO_LEAVES}}
    static class BiomeFilter {static int biome(){return 1;}}
    enum Feature {
        FREEZE_TOP_LAYER, OTHER;
        Feature value(){return this;}
        Feature feature(){return this;}
    }
    record PlacedFeature(Feature feature,List<Integer> placement){}
    static class ChunkGenerator {\n        int getSeaLevel(){return 63;}
        int revision=1, reads;
        boolean allowed;
        ChunkGenerator getBiomeGenerationSettings(WorldGenLevel biome){reads++;return this;}
        boolean hasFeature(PlacedFeature placed){return allowed;}
    }
    static class WorldGenLevel {
        final ChunkAccess owner=new ChunkAccess();
        final ChunkGenerator gen=new ChunkGenerator();
        final BitSet frozen=new BitSet();
        int x=-32,z=-16,dim,chunkReads,originReads;
        boolean cold=true;
        PlacedFeature registered=new PlacedFeature(Feature.FREEZE_TOP_LAYER,List.of(1));
        WorldGenLevel getLevel(){return this;}
        String unwrapKey(){return "fixture";}
        ChunkGenerator generator(){return gen;}
        WorldGenLevel getChunkSource(){return this;}
        ChunkGenerator getGenerator(){return gen;}
        int getMinBuildHeight(){return -64;}
        int dimension(){return dim;}
        WorldGenLevel getCenter(){return this;}
        int getMinBlockX(){return x;}
        int getMinBlockZ(){return z;}
        int getHeight(Heightmap.Types t,int x,int z){return 63;}
        WorldGenLevel getBiome(BlockPos p){if(p.getY()==-64) originReads++;return this;}
        WorldGenLevel value(){return this;}
        boolean shouldFreeze(WorldGenLevel level,BlockPos p,boolean edge){return cold;}
        ChunkAccess getChunk(BlockPos p){chunkReads++;return owner;}
        WorldGenLevel registryAccess(){return this;}
        WorldGenLevel registryOrThrow(int id){return this;}
        PlacedFeature get(int id){return registered;}
        BlockState cap;
        BlockState getBlockState(BlockPos p){
            if(cap!=null) return cap;
            return frozen.get(p.index()) ? new BlockState(Blocks.ICE,false) : owner.getBlockState(p);
        }
        boolean setBlock(BlockPos p,Blocks state,int flags){
            assert state==Blocks.ICE && flags==2 && p.y==62 && !frozen.get(p.index());
            frozen.set(p.index());
            return true;
        }
    }
    static class WorldGenRegion extends WorldGenLevel implements RestoredSurface.Holder {
        RestoredSurface surface;
        public RestoredSurface terrainDiffusion$surface(){return surface;}
        public void terrainDiffusion$setSurface(RestoredSurface s){surface=s;}
    }

    // PRODUCTION

    static boolean filter(WorldGenLevel context,PlacedFeature placed,BlockPos origin,boolean allowed){
        // FILTER
    }

    public static void main(String[] args){
        Current moving=new Current(60,62,0,1);
        for(int revision=0;revision<=2;revision++) for(int mode=0;mode<17;mode++){
            WorldGenLevel level=mode==5 ? new WorldGenLevel() : new WorldGenRegion();
            level.gen.revision=revision;
            BlockPos origin=new BlockPos(level.x,-64,level.z);
            Arrays.fill(level.owner.currents,moving);
            switch(mode){
                case 0 -> {
                    level.owner.currents[0]=null;
                    level.owner.currents[1]=new Current(60,62,0,0);
                    level.owner.currents[2]=new Current(62,63,1,0);
                    level.owner.currents[3]=new Current(60,61,1,0);
                    level.owner.currents[4]=new Current(60,63,-1,0);
                }
                case 1 -> level.gen.allowed=true;
                case 2 -> level.owner.currents[255]=null;
                case 3 -> level.owner.currents[255]=new Current(61,62,1,0);
                case 4 -> level.dim=1;
                case 6 -> origin.y++;
                case 7 -> origin.x++;
                case 8 -> origin.z++;
                case 9 -> level.registered=new PlacedFeature(Feature.OTHER,List.of(1));
                case 10 -> level.registered=new PlacedFeature(Feature.FREEZE_TOP_LAYER,List.of(1,1));
                case 11 -> level.registered=null;
                case 12 -> level.cold=false;
                case 13,14,15 -> {
                    Arrays.fill(level.owner.currents,null);
                    if(mode==13) level.owner.water=new BlockState(Blocks.WATER,false);
                    if(mode==14) level.owner.water=new BlockState(Blocks.OTHER,true);
                }
            }
            if(mode==16) freeze(level,origin); else freeze(level,level.gen,origin);
            int count=switch(mode){
                case 0 -> revision==0 ? 256 : 4;
                case 2 -> revision==0 ? 256 : 1;
                case 3 -> revision==0 ? 256 : 0;
                case 12 -> 0;
                case 13,14 -> revision==0 ? 256 : 0;
                default -> 256;
            };
            assert level.frozen.cardinality()==count : mode;
            if(revision>0 && mode==0) assert level.frozen.equals(BitSet.valueOf(new long[]{15}));
            assert level.chunkReads<=1;
            int lookups=revision==0 ? 0 : switch(mode){case 0,1,2,3,13,14 -> 1; default -> 0;};
            assert level.originReads==lookups && level.gen.reads==lookups : mode;
        }
        for(int revision=0;revision<=2;revision++) for(int mode=0;mode<5;mode++){
            var region=new WorldGenRegion();
            region.gen.revision=revision;
            region.gen.allowed=mode!=1;
            var origin=new BlockPos(region.x,mode==2 ? -63 : -64,region.z);
            var placed=mode==3 ? new PlacedFeature(Feature.FREEZE_TOP_LAYER,List.of(1)) : region.registered;
            boolean retry=revision>0 && mode==0;
            assert filter(region,placed,origin,mode==4)==(mode==4 || retry);
            assert (RestoredSurface.claim(region,region.gen,origin)!=null)==retry;
        }
        var regionA=new WorldGenRegion();
        var regionB=new WorldGenRegion();
        var originA=new BlockPos(regionA.x,-64,regionA.z);
        var copy=new BlockPos(regionA.x,-64,regionA.z);
        assert RestoredSurface.prepare(regionB,originA,regionB.gen);
        assert RestoredSurface.claim(regionB,regionB.gen,copy)==null;
        assert RestoredSurface.claim(regionB,regionB.gen,originA)==null;
        assert RestoredSurface.prepare(regionA,originA,regionA.gen);
        var cover=RestoredSurface.claim(regionA,regionA.gen,originA);
        assert cover!=null && RestoredSurface.claim(regionA,regionA.gen,originA)==null;
        assert !RestoredSurface.prepare(regionA,originA,regionA.gen);
        var ice=new BlockPos(regionA.x+15,62,regionA.z+15);
        var snow=new BlockPos(regionA.x+15,63,regionA.z+15);
        regionA.cap=new BlockState(Blocks.ICE,false);
        assert !RestoredSurface.wasWater(regionA,ice);
        regionA.owner.currents[0]=moving;
        freeze(regionA,regionA.gen,originA,cover);
        assert regionA.originReads==0 && regionA.chunkReads==1 && regionA.frozen.cardinality()==255;
        assert !RestoredSurface.wasWater(regionA,new BlockPos(regionA.x,62,regionA.z));
        assert RestoredSurface.wasWater(regionA,ice);
        assert !RestoredSurface.wasWater(regionA,new BlockPos(ice.x+16,62,ice.z));
        assert !RestoredSurface.wasWater(regionA,snow);
        regionB.cap=regionA.cap;
        assert !RestoredSurface.wasWater(regionB,ice);
        regionA.cap=new BlockState(Blocks.WATER,true);
        assert !RestoredSurface.wasWater(regionA,ice);
        regionA.cap=new BlockState(Blocks.SNOW,false,1);
        assert !RestoredSurface.wasAir(regionA,snow);
        cover.covered(snow,new BlockState(Blocks.OTHER,false),1);
        assert !RestoredSurface.wasAir(regionA,snow);
        cover.covered(snow,new BlockState(Blocks.ICE,false),1);
        assert RestoredSurface.wasAir(regionA,snow);
        assert !RestoredSurface.wasAir(regionA,snow.above());
        assert !RestoredSurface.wasAir(regionA,new BlockPos(snow.x-16,63,snow.z));
        regionA.cap=new BlockState(Blocks.SNOW,false,2);
        assert !RestoredSurface.wasAir(regionA,snow);
        for(int y=62;y<=71;y++){
            var pos=new BlockPos(regionA.x+1,y,regionA.z);
            cover.covered(pos,new BlockState(Blocks.GRAVEL,false),2);
            assert RestoredSurface.wasAir(regionA,pos)==(y>=63 && y<=70);
        }
        var high=new BlockPos(regionA.x+1,131,regionA.z);
        cover.covered(high,new BlockState(Blocks.GRAVEL,false),2);
        assert !RestoredSurface.wasAir(regionA,high);
        // Optional saved current rows from a previously matched pair of worlds.
        var groups=new HashMap<String,WorldGenRegion>();
        var data=new Scanner(System.in);
        int total=0;
        while(data.hasNextInt()){
            int cx=data.nextInt(),cz=data.nextInt(),idx=data.nextInt(),bed=data.nextInt();
            int water=data.nextInt(),vx=data.nextInt(),vz=data.nextInt();
            assert water==62 && bed<water && (vx!=0 || vz!=0);
            var region=groups.computeIfAbsent(cx+","+cz,k->new WorldGenRegion());
            region.x=cx*16;region.z=cz*16;
            assert region.owner.currents[idx]==null;
            region.owner.currents[idx]=new Current(bed,water,vx/127.,vz/127.);
            total++;
        }
        for(var saved:groups.values()) for(int revision=1;revision<=2;revision++){
            var region=new WorldGenRegion();
            region.x=saved.x;region.z=saved.z;region.gen.revision=revision;
            System.arraycopy(saved.owner.currents,0,region.owner.currents,0,256);
            var origin=new BlockPos(region.x,-64,region.z);
            assert RestoredSurface.prepare(region,origin,region.gen);
            freeze(region,region.gen,origin,RestoredSurface.claim(region,region.gen,origin));
            for(int i=0;i<256;i++) assert region.frozen.get(i)==(region.owner.currents[i]==null);
            assert region.originReads==0 && region.chunkReads==1;
        }
        System.out.println("cases=51 filters=15 savedCurrents="+total+" chunks="+groups.size());
    }
}
"""


def run_cases(rows: str = '') -> str:
    source = SNOW.read_text(encoding='utf-8')
    start = source.index('public static void freeze(')
    end = source.index('/** Skip every leaf', start)
    cover = SNOW.with_name('RestoredSurface.java').read_text(encoding='utf-8')
    cover = cover[cover.index('public final class RestoredSurface'):].replace('public final class', 'static final class')
    mixin = FILTER.read_text(encoding='utf-8')
    body = mixin[mixin.index('if (allowed &&'):mixin.index('return result;') + len('return result;')]
    harness = HARNESS.replace('// FILTER', body.replace('NaturalSnowCover.', ''))
    java = shutil.which('java')
    for home in (Path(os.environ.get('JAVA_HOME', '')), ROOT / '.tmp/research-jdk21'):
        if exe := shutil.which('java', path=str(home / 'bin')):
            java = exe
            break
    if not java:
        raise RuntimeError('A JDK 21 installation is required')
    with tempfile.TemporaryDirectory() as tmp:
        file = Path(tmp) / 'FreezeCheck.java'
        file.write_text(harness.replace('// PRODUCTION', cover + source[start:end]), encoding='utf-8')
        result = subprocess.run([java, '-ea', '--source', '21', str(file)], input=rows,
                                text=True, stdout=subprocess.PIPE, check=True, cwd=tmp)
        return result.stdout.strip()


class HabitatFreezeTest(unittest.TestCase):
    def test_flow_and_original_placement(self):
        self.assertEqual(run_cases(), 'cases=51 filters=15 savedCurrents=0 chunks=0')


if __name__ == '__main__':
    unittest.main()
