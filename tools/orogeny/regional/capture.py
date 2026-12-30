"""Capture shared version-4 inputs, with a temporary model/cache copy and no running game."""
import sys,os,tempfile,subprocess as sp,shutil,json
from pathlib import Path
HERE=Path(__file__).resolve().parent
R=HERE.parents[2]
ROOT=R.parents[1]
sys.path.insert(0,str(ROOT))
from tools.realism.sim.native import run as lab
from tools import build_evidence as evidence
baseline=R.parent/'og-contour'
dest=R/'build/regional/raw'
dest.mkdir(exist_ok=True,parents=True)
ns='com.github.xandergos.terraindiffusionmc.pipeline'
build=baseline/'neoforge/build'
mod=next((build/'libs').glob('*1.21.1.jar'))
proof=evidence.verify_release(mod,baseline)
assert proof['sourceFingerprint']=='571b4061ee3cd2dc1a1f06a19de00ec5eeb245eee52309c83c8b098581c32828'
jdk=lab.lab.JAVA/'bin'
with tempfile.TemporaryDirectory(dir=R/'build',prefix='offline-') as tmp:
    work=Path(tmp)
    def source(path,*replacements):
        s=path.read_text(encoding='utf8')
        for a,b in replacements:
            assert s.count(a)>=1,a
            s=s.replace(a,b)
        (work/path.name).write_text(s,encoding='utf8')
    source(lab.HERE/'WorldScaleManager.java',('getCurrentScale() { return 1;', 'getCurrentScale() { return 2;'),('return 6;', 'return 1;'))
    source(lab.HERE/'TerrainDiffusionConfig.java')
    source(next(lab.lab.STUBS.rglob('ModelAssetManager.java')))
    source(next((baseline/'common/src/main/java').rglob('LocalTerrainProvider.java')),
        ('private LocalTerrainProvider(long','LocalTerrainProvider(long'),
        ('private final WorldPipeline pipeline;', 'final WorldPipeline pipeline;'),
        ('private HeightmapData handleUpsampled(', 'HeightmapData handleUpsampled('),
        ('return new HeightmapData(data.heightmap, data.biomeIds, data.terralithBiomeIds,\n                new EcologyData(w, h, biomes, terrain,','Inputs.climate(data,j0,i0,h,w,elevation,slopes,snowRetention,paddedElevation,shore,climate);\n        return new HeightmapData(data.heightmap, data.biomeIds, data.terralithBiomeIds,\n                new EcologyData(w, h, biomes, terrain,'))
    ort=lab.lab.cached(lab.ORT)
    cp=[work,lab._runtime(ort,work)[0],mod,baseline/'common/src/main/resources']
    for p in ('com.google.code.gson/gson/*/*/gson-*.jar','org.slf4j/slf4j-api/*/*/slf4j-api-*.jar','net.java.dev.jna/jna/*/*/jna-*.jar'):
        jar=lab.lab.cached(p);cp.append(shutil.copyfile(jar, work/jar.name))
    cp=os.pathsep.join(map(str,cp))
    sp.run([jdk/'javac.exe','--release','21','-encoding','UTF-8','-proc:none','-cp',cp,'-d',work,*work.glob('*.java'),HERE/'Inputs.java'],check=True)
    print('Compiled',flush=True)
    lab._libraries(ort,work/'ort')
    files=lab._copy_models(lab.lab.MODELS,work)
    lab._prepared_models(lab.lab.MODELS,work,files)
    print('Staged',flush=True)
    sp.run([jdk/'java.exe','-Xmx8g','-ea','-Dfile.encoding=UTF-8',f'-Djava.io.tmpdir={work}',f'-Donnxruntime.native.path={work/"ort"}','-Dtd.ecology.disableRust=true',f'-Dtd.capture.models={work/"models"}','-Dtd.capture.preoptimizedDecoder=true','-cp',cp,ns+'.Inputs',dest],cwd=work,check=True)
    (dest/'inputs.json').write_text(json.dumps(dict(seed=6625205117135903454,scale=2,source=proof['sourceFingerprint'],models=files),indent=2))
