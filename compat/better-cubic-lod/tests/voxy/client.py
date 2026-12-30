"""Fresh offline Voxy/BCC smoke test. CLI defaults to compiling the probe only."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]/'build/og-regional'
BENCH = ROOT/'build/cubic-bench'
RUNS = BENCH/'voxy4/runs'
sys.path[:0] = [str(ROOT/'tools/optimization_bench'), str(ROOT/'tools')]
import launch
from runtime_inputs import finished_client

JAVAC = launch.PRISM / 'java/java-runtime-delta/bin/javac.exe'
JAVA = launch.PRISM / 'java/temurin-25.0.5.1+2/bin/java.exe'
INST = launch.DEFAULT_INSTANCE
launch.NEO, = (entry['version'] for entry in json.loads((INST.parent/'mmc-pack.json').read_bytes())['components']
               if entry['uid']=='net.neoforged')
VOXY = INST/'mods/voxy-0.2.12-alpha.jar'
VOXY_HASHES = {'5a5eeff49f9348b67b1895ffd7f89a9c937404a171e9ceac66c6833d2e883147',
               '64089027de38682eb2fae092108dc40d7093242d7f30078775bd0039757597f3'}
BCC, = (BENCH/'bcc').glob('*.jar')
CANDIDATES = {
    '1.0.4': (BENCH/'ready5/bettercubiclod-1.0.4-td5-experimental.jar',
              '01da91a41abbc3bec8775d63cdf9c34625b5e80df904bdeb5420aadd268f5b8b'),
    '1.0.5': (BENCH/'ready6/bettercubiclod-1.0.5-td5-experimental.jar',
              '68660db9cfd43545bd9efa2c43d4fd530953c389a58e4a6f2f28cf45599f1edc'),
    '1.0.6': (BENCH/'ready7/bettercubiclod-1.0.6-td5-experimental.jar',
              'fdab2a6729c55253f08fcd9132ea3473bd9aea466dde6bc1b4dcef6cd2d600d1'),
    '1.0.7': (BENCH/'ready8/bettercubiclod-1.0.7-td5-experimental.jar',
              'b5789d8e14acc69c0d30d92f7cf9a65dc829a3fb6c76cdab566f62683224ce26'),
}


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def write(path, value):
    with path.open('x', encoding='utf-8') as f:
        json.dump(value, f, indent=2)


def compile_probe(output):
    require(launch.sha256(VOXY).lower() in VOXY_HASHES,'Voxy changed')
    require(launch.sha256(BCC).lower()=='998eb5483c95927fe633572ce7611b569abb423ccc407caec20ac448e7dddcc2','BCC changed')
    cp = os.pathsep.join([launch.compile_classpath(launch.DEFAULT_LIBRARIES), str(VOXY), str(BCC)])
    with tempfile.TemporaryDirectory(dir=BENCH) as tmp:
        subprocess.run([str(JAVAC), '-encoding', 'UTF-8', '--release', '21', '-proc:none',
            '-cp',cp, '-d',tmp,str(HERE/'VoxySmoke.java')], check=True)
        if output:
            with zipfile.ZipFile(output, 'x', zipfile.ZIP_DEFLATED) as z:
                for p in sorted(Path(tmp).rglob('*.class')):
                    z.writestr(zipfile.ZipInfo(p.relative_to(tmp).as_posix()),p.read_bytes())
                z.writestr(zipfile.ZipInfo('META-INF/neoforge.mods.toml'),'modLoader="javafml"\nloaderVersion="[4,)"\nlicense="MIT"\n[[mods]]\nmodId="bclprobe"\nversion="1.0"\ndisplayName="BCL client check"\n')
    print('Probe compiled',flush=True)


def selected(folder, target, names):
    for name in names:
        require(Path(name).name==name and name not in ('..','.'),'Unexpected pack name')
        p = INST/folder/name
        if not p.exists(): continue
        (target/folder).mkdir(exist_ok=True)
        (shutil.copytree if p.is_dir() else shutil.copy2)(p, target/folder/name)


def stage(target, version):
    require(launch.NEO=='21.1.268' and JAVA.is_file(), 'Missing runtime')
    candidate = version is not None
    extra = []
    if candidate:
        bridge,digest=CANDIDATES[version]
        require(bridge.is_file() and launch.sha256(bridge).lower()==digest,'Wrong candidate')
        extra = [BCC,bridge]
    target.mkdir(parents=True)
    mods = target/'mods'
    mods.mkdir()
    compile_probe(mods/'bclprobe.jar')
    active = sorted((INST/'mods').glob('*.jar'))
    for p in [*active, *(INST/'mods').glob('*.jar.onnx-receipt.properties'), *extra]:
        dest = mods/p.name
        require(not dest.exists(), 'Duplicate mod')
        shutil.copy2(VOXY if p.name==VOXY.name else p,dest)
    for folder in ('config','defaultconfigs','terrain-diffusion-models','purescale_natives','globalresources','datapacks'):
        if (INST/folder).is_dir():
            shutil.copytree(INST/folder,target/folder)
    if candidate:
        modern = target/'config/modernfix-mixins.properties'
        require(not any(line.strip().startswith('mixin.perf.optimize_surface_rules') for line in modern.read_text().splitlines()),'ModernFix changed')
        with modern.open('ab') as f: f.write(b'\nmixin.perf.optimize_surface_rules=false\n')
        write(target/'config/bettercubicchunks.json',dict(positionPacking='VANILLA',depthBelowSurface=-1))
    options = target/'options.txt'
    shutil.copy2(INST/'options.txt',options)
    selected('resourcepacks',target,launch.selected_packs(target))
    shader = next(line.split('=',1)[1] for line in (target/'config/iris.properties').read_text(encoding='utf-8').splitlines() if line.startswith('shaderPack='))
    selected('shaderpacks',target,[shader,shader+'.txt'])
    require((target/'shaderpacks'/shader).is_file(),'Missing selected shader')
    changes = dict(renderDistance='8',simulationDistance='6',fullscreen='false',overrideWidth='854',overrideHeight='480',
                  pauseOnLostFocus='false',onboardAccessibility='false',skipMultiplayerWarning='true')
    lines = [s for s in options.read_text(encoding='utf-8').splitlines() if s.partition(':')[0] not in changes]
    options.write_text('\n'.join([*lines,*(k+':'+v for k,v in changes.items())])+'\n',encoding='utf-8')
    _, native_jars, _ = launch.production_libraries(launch.DEFAULT_LIBRARIES)
    launch.extract_natives(native_jars,target/'natives')
    require(not (target/'saves').exists(), 'New world only')
    hashes={p.relative_to(target).as_posix():launch.sha256(p) for p in target.rglob('*') if p.is_file()}
    for p in [*active,*extra,INST/'config/voxy-config.json',INST/'config/voxy-client.toml']:
        if not p.exists(): continue
        original=VOXY if p.name==VOXY.name else p
        require(launch.sha256(original)==hashes[p.parent.name+'/'+p.name if p.parent.name=='config' else 'mods/'+p.name], 'Staged file differs')
    bridge_hash=hashes['mods/'+bridge.name] if candidate else None
    write(target/'manifest.json',dict(freshWorld=True,seed=6625205117135903454,activeJars=len(active),neoForge=launch.NEO,
        java=JAVA.parents[1].name,collector='rpg-shenandoah',minMb=3072,maxMb=12000,
        optionOverrides=changes,shader=shader,candidate=candidate,bridge=bridge_hash,voxy=hashes['mods/'+VOXY.name]))
    write(target/'input-receipt.json',dict(files_sha256=hashes,probe_jar='bclprobe.jar'))
    print('Prepared',target.name,'installed JARs',len(active),'bridge',bridge_hash,flush=True)


def command(target):
    args = argparse.Namespace(width=854,height=480,timeout=600,java=JAVA,property=[],
        libraries=launch.DEFAULT_LIBRARIES,assets=launch.DEFAULT_ASSETS,
        heap_min_mib=3072,heap_max_mib=12000,collector='rpg-shenandoah')
    return launch.make_command(args,target,target/'natives')


def run(target,version):
    candidate=version is not None
    cmd = command(target)
    if not target.exists():
        stage(target,version)
    else:
        require(not any((target/k).exists() for k in ('launcher.log','process.json','saves','launch-result.json')), 'Already run')
        manifest=json.loads((target/'manifest.json').read_bytes())
        require(manifest['voxy']==launch.sha256(VOXY) and manifest['voxy'] in VOXY_HASHES,'Wrong Voxy build')
        require(manifest['candidate']==candidate and manifest['bridge']==(CANDIDATES[version][1] if candidate else None),
                'Wrong mode or candidate')
        expected=json.loads((target/'input-receipt.json').read_bytes())['files_sha256']
        current={p.relative_to(target).as_posix():launch.sha256(p) for p in target.rglob('*') if p.is_file()
                 and p not in (target/'input-receipt.json',target/'manifest.json')}
        require(current==expected,'Prepared client inputs changed')
    with finished_client(ROOT,target,'launch-result.json'):
        with (target/'launcher.log').open('xb') as f:
            proc = subprocess.Popen(cmd,cwd=target,stdout=f,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW)
            write(target/'process.json',dict(pid=proc.pid))
            for attempt in range(90):
                try:
                    code = proc.wait(timeout=10)
                    break
                except subprocess.TimeoutExpired:
                    # FML pre-loading errors can strand the isolated process on its
                    # error screen before any tick listener can close the client.
                    if any(target.glob('crash-reports/*-fml.txt')) and not any(target.glob('saves/*/level.dat')):
                        proc.terminate()
                        code = proc.wait(timeout=20)
                        break
            else:
                proc.kill()
                write(target/'launch-result.json',dict(exit_code=proc.wait(),timeout=True))
                raise RuntimeError('Client timeout')
        write(target/'launch-result.json',dict(exit_code=code))
        log = (target/'launcher.log').read_text(encoding='utf-8',errors='replace')
        latest = target/'logs/latest.log'
        if latest.exists(): log+='\n'+latest.read_text(encoding='utf-8',errors='replace')
        sample = target/'voxy-sample.json'
        info = json.loads(sample.read_bytes()) if sample.is_file() else {}
        # A caught exception during optional EMI integration is also present in the
        # installed unmodified client. Keep it visible, separate from fatal errors.
        emi = 'java.lang.NoClassDefFoundError: net/satisfy/vinery/core/registry/RecipeTypesRegistry'
        notes = dict(existingEmiVinery=emi in log, photonLodFallback='unsupported Voxy camera' in log)
        fatal = sorted(set(re.findall(r'(?i)/FATAL|AccessDeniedException|IndexOutOfBoundsException|MixinApplyError|InvalidInjectionException|ZipException|NoSuchMethodError|NoClassDefFoundError|Exception in thread|Encountered an unexpected exception',log.replace(emi,''))))
        checks = dict(exit=code==0,clean=not fatal and not any(target.glob('crash-reports/*.txt')),
            accepted=not candidate or 'BCC -> Voxy accepted minecraft:overworld cube' in log,
            closed='BCLTEST disconnected' in log,
            survived=info.get('alive') and not info.get('inWall') and info.get('health',0)>0 and 'BCLTEST death' not in log,
            support=info.get('onGround') and info.get('supportCollision'),
            cubic=info.get('cubic')==candidate and info.get('dimension')==('bettercubiclod' if candidate else 'terrain-diffusion-mc')+':terrain_diffusion_scale_2',
            grid=info.get('samples')==81,far=info.get('farNonAir',0)>0,remote=info.get('unloaded')==81,
            seed=info.get('seed')==6625205117135903454)
        result = dict(status='success' if all(checks.values()) else 'failed',checks=checks,errors=fatal,notes=notes)
        write(target/'voxy-check.json',result)
        print(result,flush=True)
        require(all(checks.values()),'Client did not fully pass')


if __name__ == '__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--run')
    parser.add_argument('--candidate',nargs='?',const='1.0.4',choices=CANDIDATES)
    parser.add_argument('--prepare',action='store_true')
    parser.add_argument('--voxy-jar',type=Path)
    args=parser.parse_args()
    if args.voxy_jar:
        require(args.voxy_jar.name==VOXY.name,'Wrong Voxy filename')
        VOXY=args.voxy_jar.resolve()
    if args.run:
        require(re.fullmatch(r'v[0-9]+',args.run),'Invalid unused run identifier')
        (stage if args.prepare else run)(RUNS/args.run,args.candidate)
    else:
        compile_probe(None)
