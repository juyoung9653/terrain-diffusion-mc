from pathlib import Path
import argparse,json,os,sys,hashlib
from functools import partial
HERE=Path(__file__).resolve().parent.parent
ROOT=HERE.parents[1]
sys.path[:0]=[str(ROOT/'tools/structure_placement'),str(ROOT/'tools')]
from run_orogeny import inspect_fixture
from probe_suite import Job,environment,gradle_command,prepared_run,run_suite
from build_evidence import sha256,source_fingerprint

def check(condition,why):
    if not condition: raise ValueError(why)

def inspect(run,extra):
    inspect_fixture(run)
    hashes=json.loads((run/'input-manifest.json').read_bytes())['sha256']
    base=json.loads((ROOT/'build/structure-density/regional1/input-manifest.json').read_bytes())['sha256']
    changed=sorted(k for k in set(hashes)|set(base) if hashes.get(k)!=base.get(k))
    if not extra: check(not changed,changed)
    if extra:
        print('Matched except:',changed)
        from prepare import addon_jar
        previous=json.loads((ROOT/'build/structure-density/BclBenchPack64A/input-manifest.json').read_bytes())['sha256']
        del previous['mods/bettercubiclod-1.0.6-td5-experimental.jar']
        previous['mods/'+addon_jar.name]=sha256(addon_jar)
        check(hashes==previous,'unexpected changes')
        check(all('bettercubicchunks' in k or k.startswith('world/datapacks/') or k in ('world/level.dat','config/modernfix-mixins.properties','mods/'+addon_jar.name) for k in changed),changed)
    check(source_fingerprint(ROOT)=='0dd0d5ffb1e674facabf9bbdcf64ea788d6e9b0292ae38996135f6ac80337d25','Wrong production sources')

def verify(path,extra,surface):
    r=json.loads(path.read_bytes())
    check(r['status']=='success' and r['seed']==6625205117135903454 and r['scale']==2
        and r['profile']['version']==5 and not r['streams'] and r['structures'] and r['bcc']==extra,'profile')
    check(r['warmFull']==16 and r['measureFull']==64 and r['measureNanos']>0
        and r['warmNanos']>0 and [b['x'] for b in r['batches']]==list(range(60,70)),'not measured')
    check(extra or (r['warmInitiallyFull']==0 and r['measureInitiallyFull']==0),'hot start')
    rows=json.loads((path.parent/'cubic-surface.json').read_bytes())
    check(len(rows)==r['surfaceCount']==16384 and {(q['x'],q['z']) for q in rows}=={(x,z) for x in range(992,1120) for z in range(-1216,-1088)},'wrong surface')
    check((path.parent/'cubic-sections.bin.gz').stat().st_size>0,'missing measured sections')
    if extra:
        check(r['measuredFullCubes']==396 and r['observedSurfaceStates'][-1]==496,'incomplete')
        check(r['generationBatchHeight']==4 and r['initialMeasuredFullCubes']==0,'unexpected vertical batch or warm start')
        cubes=path.parent/'cubes'
        columns=path.parent/'region'
        check(r.get('columnReopen')==dict(columns=64,edited=8,standard=1),'missing storage reopen checks')
        check((columns/'bcl-columns-v1.marker').is_file() and any(columns.glob('*.bclc')),'missing packed columns')
        check(all(p.suffix in ('.marker','.bclc') for p in columns.iterdir()),'unexpected mixed or unflushed column data')
        check(any(cubes.glob('*.bcl4')) and not any(cubes.glob('*.pending')),'packed save incomplete')
        check(not any(cubes.glob('*.mcr3d')),'unexpected legacy save')
        check((cubes/'bcl-packed-v1.marker').read_bytes()==b'BCL4:2:4','wrong packed group shape')
        for region in cubes.glob('*.bcl4'):
            with region.open('rb') as f:
                header=f.read(16)
            check(header[:8]==b'BCL4\x00\x00\x00\x02' and int.from_bytes(header[12:16],'big')==4,'unexpected packed region')
    if not surface:
        check(set(r['structureStarts'])>={'apotheosis:tower_main','terralith:underground/old_refinery'},'missing starts')
        check((path.parent/'cubic-details.bin.gz').stat().st_size>0,'missing detail')
        if extra:check(r['preserved'] and r['descentFull']>0 and r['structureFull']>0 and r['detailLoaded']==[0,0,0] and r['towerCubes']>0 and r['refineryCubes']>0,'missing generation')
    return 'success'

def main():
    p=argparse.ArgumentParser()
    p.add_argument('name')
    p.add_argument('--bcc',action='store_true')
    p.add_argument('--surface',action='store_true')
    args=p.parse_args()
    run=prepared_run(ROOT,'structure-density',f'build/structure-density/{args.name}','input-manifest.json')
    options=['-I','build/cubic-bench/validation8b/probe.gradle',f'-PtdStructureProbeDir={run}']
    inputs=[Path(__file__),HERE/'validation8b/probe.gradle',HERE/'validation8b/java',HERE/'validation8b/prepare.py',ROOT/'tools/structure_placement/run_orogeny.py',
        ROOT/'tools/structure_placement/prepare_orogeny.py',ROOT/'tools/structure_placement/prepare_fixture.py',
        ROOT/'tools/probe_suite.py',ROOT/'tools/build_evidence.py']
    if args.bcc:
        options.append('-PtdCubicExtras=true')
        inputs.extend([HERE/'validation8b/cubes',HERE/'bcc',HERE/'ready8'])
    if args.surface:options.append('-PtdSurfaceOnly=true')
    job=Job(run,gradle_command(ROOT,options,False,neoforge_version='21.1.264'),
                run/'world/cubic-bench.json',partial(verify,extra=args.bcc,surface=args.surface),
                prepare=partial(inspect,run,args.bcc),diagnostic_inputs=tuple(inputs))
    env=environment(str(Path(os.environ['APPDATA'])/'PrismLauncher/java/java-runtime-delta'),str(os.environ.get('GRADLE_USER_HOME') or ROOT/'.gradle'))
    return run_suite(ROOT,'structure-density',[job],env,force=True)

if __name__=='__main__': raise SystemExit(main())
