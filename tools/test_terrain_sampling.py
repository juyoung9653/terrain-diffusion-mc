"""Run the real provider/cache/sampling code against a deterministic, non-native pipeline fixture."""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com/github/xandergos/terraindiffusionmc"
# Keep the explorer and Streams fixtures on the same provider dependencies.
PROVIDER_SOURCES = [
    ROOT / "common/src/main/java" / PACKAGE / "pipeline" / (name + ".java")
    for name in """LocalTerrainProvider RealisticTerrain RegionalStrata InferenceExecutor DirectionalTileFocus
        ExactTerrainSampling ElevationDetail EcologyData EcologyDataCache FastNoiseLite LaplacianUtils
        BiomeClassifier TerralithBiomeClassifier MacroBiomeContext BroadEcologyClimate EcologyClassifier
        WetlandEcology WetlandTerrain ShoreClassifier ShoreContext EcologyShowcaseProfile FreshwaterPlanOutline""".split()
] + [ROOT / "common/src/main/java" / PACKAGE / "infinitetensor/FloatTensor.java"]
STUBS = {
"org/slf4j/Logger.java": "package org.slf4j; public interface Logger { default boolean isDebugEnabled(){return false;} default void info(String s,Object... a){} default void debug(String s,Object... a){} default void warn(String s,Object... a){} default void error(String s,Object... a){} }",
"org/slf4j/LoggerFactory.java": "package org.slf4j; public final class LoggerFactory { public static Logger getLogger(Class<?> c){return new Logger(){};} }",
PACKAGE+"/world/WorldScaleManager.java": "package com.github.xandergos.terraindiffusionmc.world; import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider; public final class WorldScaleManager { public static int scale=1,profile=2; public static boolean fastGroundSampling=false,naturalTerrain=true; public static boolean isFastGroundSampling(){return fastGroundSampling;} public static boolean isNaturalTerrain(){return naturalTerrain;} public static int naturalTerrainProfile(){return naturalTerrain?profile:0;} public static int getCurrentScale(){Integer preview=LocalTerrainProvider.previewScale();return preview==null?scale:preview;} public static int clampScale(int s){return Math.max(1,Math.min(6,s));} }",
PACKAGE+"/config/TerrainDiffusionConfig.java": "package com.github.xandergos.terraindiffusionmc.config; public final class TerrainDiffusionConfig { public static int tileSize(){return 256;} public static int explorerPort(){return 0;} public static boolean offloadModels(){return false;} }",
PACKAGE+"/pipeline/WorldPipelineModelConfig.java": "package com.github.xandergos.terraindiffusionmc.pipeline; public final class WorldPipelineModelConfig { public static float nativeResolution(){return 16;} static int latentCompression(){return 8;} }",
PACKAGE+"/pipeline/OnnxModel.java": "package com.github.xandergos.terraindiffusionmc.pipeline; final class OnnxModel { static String getResolvedInferenceProvider(){return \"fixture\";} }",
# This non-native fixture exercises EcologyDataCache's real Java fallback (no JNA or DLL).
PACKAGE+"/pipeline/EcologyRustCodec.java": "package com.github.xandergos.terraindiffusionmc.pipeline; final class EcologyRustCodec { static byte[] tryPack(byte[] raw){return null;} static byte[] unpack(byte[] packed,int size){throw new AssertionError(\"native tile in Java fixture\");} }",
PACKAGE+"/pipeline/PipelineModels.java": "package com.github.xandergos.terraindiffusionmc.pipeline; final class PipelineModels { static void awaitLoad(){} static void stopLoadingAndAwait(){} static PipelineModels getInstance(){return new PipelineModels();} }",
PACKAGE+"/pipeline/CoarseBiomeHints.java": "package com.github.xandergos.terraindiffusionmc.pipeline; import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor; final class CoarseBiomeHints { CoarseBiomeHints(FloatTensor d,int x,int z,int w,int h,int b,float m){} }",
PACKAGE+"/pipeline/WorldPipeline.java": r'''package com.github.xandergos.terraindiffusionmc.pipeline;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
final class WorldPipeline {
    static final AtomicInteger calls = new AtomicInteger();
    static final AtomicInteger cropCalls = new AtomicInteger(), climateCalls = new AtomicInteger();
    static volatile CountDownLatch entered, release;
    static volatile boolean failClimate;
    static volatile boolean wetlandFixture;
    static volatile boolean coldPlateau;
    private long seed;
    private int profile;
    WorldPipeline(long seed, PipelineModels models, int profile) { setSeed(seed, profile); }
    WorldPipeline riverInputs() { return this; }
    void setSeed(long seed, int profile) { this.seed = seed; this.profile = profile; }
    void enableDecoderDiskCache() {}
    void close() {}
    long getTotalComputedWindowCount() { return calls.get(); }
    java.util.Map<String,java.util.Map<String,Long>> windowTelemetry() { return java.util.Map.of(); }
    FloatTensor getCoarseSlice(int a,int b,int c,int d){return new FloatTensor(new int[]{7,c-a,d-b});}
    record CoarseOverview(BroadEcologyClimate climate, FloatTensor raw, int row, int column, int height, int width) { }
    CoarseOverview getCoarseOverview(int i,int j,int ei,int ej,int scale,int lapseHalo,boolean ecology){
        int stride=256, radius=Math.max(lapseHalo,ecology ? BroadEcologyClimate.smoothingRadius(scale,stride) : 0);
        int r0=BroadEcologyClimate.floorCoarse(i,scale,stride)-radius;
        int c0=BroadEcologyClimate.floorCoarse(j,scale,stride)-radius;
        int r1=BroadEcologyClimate.floorCoarse(ei-1,scale,stride)+2+radius;
        int c1=BroadEcologyClimate.floorCoarse(ej-1,scale,stride)+2+radius;
        return new CoarseOverview(ecology ? getBroadEcologyClimate(i,j,ei,ej,scale) : null,
                getCoarseSlice(r0,c0,r1,c1),r0,c0,r1-r0,c1-c0);
    }
    private static float elevation(int z, int x, int requestZ, int requestX,
                                   long seed, int h, int w) {
        if (wetlandFixture) {
            // One globally addressed block-space basin for the active native
            // scale. The rim extends beyond WetlandTerrain's 160-block minimum.
            int scale = Math.max(1, com.github.xandergos.terraindiffusionmc.world.WorldScaleManager.scale);
            int centerX = Math.floorDiv(248, scale), centerZ = Math.floorDiv(-248, scale);
            int dx = x - centerX, dz = z - centerZ;
            float distance = (float)Math.sqrt((double)dx * dx + (double)dz * dz) * scale;
            if (distance <= 128) {
                // The 24-block drainage ring must rise above the basin floor.
                float t = distance / 128f;
                t = t * t * (3 - 2 * t);
                return 32f + 80f * t;
            }
            // The basin minimum is square-shaped, so retain its high rim past
            // every 160-block corner before falling back to adversarial terrain.
            if (distance <= 320) return 112f;
        }
        return (float)(Math.sin(z*.031)*450+Math.cos(x*.047)*280
                + (requestZ % 7) * .13 + (requestX % 11) * .17
                + h * .019 + w * .021 + seed * 10);
    }
    float[][] surface(int i,int j,int ei,int ej,boolean climate,boolean trace) {
        float[][] fields=get(i,j,ei,ej,climate);
        if (profile < 4 || !climate || !trace) return fields;
        float[] packed = new float[(ei-i)*(ej-j)];
        for(int z=i;z<ei;z++) for(int x=j;x<ej;x++) packed[(z-i)*(ej-j)+x-j]=0x100000 | ((x & 15)<<4) | (z & 15);
        return new float[][]{fields[0],fields[1],packed};
    }
    float[][] get(int i,int j,int ei,int ej,boolean climate) {
        calls.incrementAndGet();
        if (climate) climateCalls.incrementAndGet();
        CountDownLatch signal=entered, gate=release;
        if(signal!=null){signal.countDown();try { gate.await(); } catch(InterruptedException e){throw new AssertionError(e);}}
        if(climate && failClimate) throw new IllegalStateException("fixture climate failure");
        int h=ei-i,w=ej-j,n=h*w;
        float[] elevation=new float[n], cl=climate?new float[5*n]:null;
        for(int r=0;r<h;r++) for(int c=0;c<w;c++){
            int k=r*w+c; elevation[k]=elevation(i+r,j+c,i,j,seed,h,w);
            if(climate){cl[k]=15;cl[n+k]=7;cl[2*n+k]=650;cl[3*n+k]=.3f;}
        }
        return new float[][]{elevation,cl};
    }
    RealisticTerrain.Input realismInput(int i,int j,int ei,int ej) {
        int pad = RealisticTerrain.HALO;
        float[][] fields = get(i-pad,j-pad,ei+pad,ej+pad,true);
        int n = fields[0].length;
        return new RealisticTerrain.Input(seed,j,i,ej-j,ei-i,WorldPipelineModelConfig.nativeResolution(),
                fields[0],java.util.Arrays.copyOf(fields[1],n),java.util.Arrays.copyOfRange(fields[1],2*n,3*n),
                profile >= 4,profile >= 5);
    }
    public float[] getElevationCrop(int i1,int j1,int i2,int j2,int cropI1,int cropJ1,int cropI2,int cropJ2) {
        cropCalls.incrementAndGet();
        float[][] full = get(i1,j1,i2,j2,false);
        int h=cropI2-cropI1,w=cropJ2-cropJ1,fullW=j2-j1;
        float[] out=new float[h*w];
        for(int r=0;r<h;r++)System.arraycopy(full[0],(cropI1-i1+r)*fullW+cropJ1-j1,out,r*w,w);
        return out;
    }
    BroadEcologyClimate getBroadEcologyClimate(int i,int j,int ei,int ej,int scale){
        int stride=256, radius=BroadEcologyClimate.smoothingRadius(scale,stride);
        int r0=BroadEcologyClimate.floorCoarse(i,scale,stride)-radius;
        int c0=BroadEcologyClimate.floorCoarse(j,scale,stride)-radius;
        int h=BroadEcologyClimate.floorCoarse(ei-1,scale,stride)+2+radius-r0;
        int w=BroadEcologyClimate.floorCoarse(ej-1,scale,stride)+2+radius-c0;
        float[] e=new float[h*w],t=new float[h*w],p=new float[h*w],v=new float[h*w];
        float rainfall = wetlandFixture ? 1200 : 650;
        java.util.Arrays.fill(e,coldPlateau ? 48 : 12);java.util.Arrays.fill(t,coldPlateau ? -4 : 16);
        java.util.Arrays.fill(p,rainfall);java.util.Arrays.fill(v,.3f);
        return new BroadEcologyClimate(e,t,p,v,r0,c0,h,w,i,j,ei,ej,scale,stride);
    }
}
''',
}

def _check_river_pipeline(java_home, run):
    # The provider fixture replaces WorldPipeline. Compile the actual window and
    # crop path separately with a model whose output depends on batch position.
    src = ROOT / "common/src/main/java" / PACKAGE
    with tempfile.TemporaryDirectory(prefix="td-river-order-") as work:
        sources = sorted((src / "infinitetensor").glob("*.java"))
        for name in ("WorldPipeline", "RealisticTerrain", "RegionalStrata", "RealisticTerrainClimate", "MountainRelief", "EDMScheduler", "GaussianNoisePatch", "PortableRng",
                     "LaplacianUtils", "ExactLaplacianCrop", "BroadEcologyClimate"):
            sources.append(src / "pipeline" / (name + ".java"))
        for name in ("org/slf4j/Logger.java", "org/slf4j/LoggerFactory.java",
                     PACKAGE + "/config/TerrainDiffusionConfig.java"):
            path = Path(work) / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(STUBS[name], encoding="utf-8")
            sources.append(path)
        sources.append(ROOT / "tools/terrain_sampling/RiverPipelineOrderTest.java")
        run([str(java_home / "bin/javac.exe"), "--release", "21", "-encoding", "UTF-8",
             "-d", work, *map(str, sources)])
        run([str(java_home / "bin/java.exe"), "-ea", "-Xmx224m", "-cp", work,
             PACKAGE.replace("/", ".") + ".pipeline.RiverPipelineOrderTest"])


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--java-home",type=Path,default=Path("C:/Program Files/Java/jdk-21"))
    parser.add_argument("--work-dir", type=Path, default=ROOT/"build/chunk-performance/provider-tests")
    parser.add_argument("--gson", type=Path, help="Also test the explorer HTTP routes with the game's Gson JAR")
    parser.add_argument("--benchmark",action="store_true",help="Also compare warmed provider lookup with recent-tile cache disabled/enabled in separate JVMs")
    args=parser.parse_args()
    target=args.work_dir
    generated=target/"fixture-src"
    receipt=target/"validation.txt"
    target.mkdir(parents=True,exist_ok=True)
    def run(command):
        completed=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
        with receipt.open("a",encoding="utf-8") as log:
            log.write("$ "+" ".join(map(str,command))+"\n")
            log.write(completed.stdout)
        print(completed.stdout,end="")
        completed.check_returncode()
    receipt.write_text("",encoding="utf-8")
    _check_river_pipeline(args.java_home, run)
    sources=[]
    for name,text in STUBS.items():
        path=generated/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(text,encoding="utf-8");sources.append(path)
    sources.extend(PROVIDER_SOURCES)
    sources.append(ROOT/"tools/terrain_sampling/LocalTerrainProviderCacheTest.java")
    sources.append(ROOT/"tools/terrain_sampling/StreamsSamplingTest.java")
    sources.append(ROOT/"tools/terrain_sampling/StreamsMarineSamplingTest.java")
    sources.append(ROOT/"tools/terrain_sampling/GroundCacheAdmissionTest.java")
    sources.append(ROOT/"tools/terrain_sampling/EcologyDataCacheTest.java")
    sources.append(ROOT/"tools/terrain_sampling/DirectionalTileFocusTest.java")
    for name in ("StreamsInferenceBinding", "StreamsSamplerPriority", "StreamsMarineSampling"):
        sources.append(ROOT/"neoforge/src/main/java"/PACKAGE/"compat/streams"/(name+".java"))
    for name in ("MacroBiomeContextTest","ExactTerrainSamplingTest","InferenceExecutorTest"):
        sources.append(ROOT/"common/src/test/java"/PACKAGE/"pipeline"/(name+".java"))
    compile_options = []
    if args.gson:
        if not args.gson.is_file(): parser.error(f"missing Gson JAR: {args.gson}")
        compile_options = ["-cp", str(args.gson)]
        sources.extend(sorted((ROOT/"common/src/main/java"/PACKAGE/"explorer").glob("*.java")))
        sources.append(ROOT/"tools/terrain_sampling/ExplorerSeedTest.java")
    run([str(args.java_home/"bin/javac.exe"),"--release","21","-encoding","UTF-8",*compile_options,"-d",str(target),*map(str,sources)])
    if args.gson:
        run([str(args.java_home/"bin/java.exe"),"-cp",os.pathsep.join(map(str, (target, args.gson))),
             "com.github.xandergos.terraindiffusionmc.pipeline.ExplorerSeedTest"])
    for name in ("InferenceExecutorTest","DirectionalTileFocusTest","ExactTerrainSamplingTest","MacroBiomeContextTest","EcologyDataCacheTest","LocalTerrainProviderCacheTest","StreamsSamplingTest","StreamsMarineSamplingTest","GroundCacheAdmissionTest"):
        run([str(args.java_home/"bin/java.exe"),"-cp",os.pathsep.join((str(target),str(ROOT/"common/src/main/resources"))),"com.github.xandergos.terraindiffusionmc.pipeline."+name])
    run([str(args.java_home/"bin/java.exe"),"-Dtd.inference.requestTelemetry=true",
         "-cp",os.pathsep.join((str(target),str(ROOT/"common/src/main/resources"))),
         "com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProviderCacheTest"])
    if args.benchmark:
        for enabled in ("false", "true"):
            run([str(args.java_home/"bin/java.exe"),"-Dtd.inference.recentTileCache="+enabled,
                            "-cp",os.pathsep.join((str(target),str(ROOT/"common/src/main/resources"))),
                            "com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProviderCacheTest","benchmark"])

if __name__=="__main__":main()
