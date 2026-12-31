from pathlib import Path
import sys,tempfile,shutil,json,os,hashlib
HERE=Path(__file__).resolve().parent.parent
ROOT=HERE.parents[1]
sys.path.insert(0,str(ROOT/'tools/structure_placement'))
import prepare_orogeny as og
from prepare_fixture import prepare
import gzip,struct
addon_jar=HERE/'ready8'/'bettercubiclod-1.0.7-td5-experimental.jar'

def prepare_bcc(stage, dest, **kwargs):
    bccjar,=(HERE/'bcc').glob('*.jar')
    shutil.copy2(bccjar,stage/'mods'/bccjar.name)
    p=stage/'config/bettercubicchunks.json'
    assert not p.exists()
    p.write_text(json.dumps(dict(positionPacking='VANILLA',depthBelowSurface=-1)),encoding='utf8')
    addon='td_bcc_scale2'
    shutil.copytree(HERE/'adapter'/addon,stage/'world/datapacks'/addon)
    path=stage/'world/level.dat'
    raw=gzip.decompress(path.read_bytes())
    kind,start,end,_=og.NBT_FIELDS(raw)['Data','DataPacks','Enabled']
    name=('file/'+addon).encode()
    assert kind==9 and raw[start]==8 and name not in raw
    count=struct.unpack_from('>I',raw,start+1)[0]
    data=raw[:start+1]+struct.pack('>I',count+1)+raw[start+5:end]+struct.pack('>H',len(name))+name+raw[end:]
    assert og.NBT_FIELDS(data)['Data','DataPacks','Enabled'][2]==end+len(name)+2
    path.write_bytes(gzip.compress(data,mtime=0))
    modern=stage/'config/modernfix-mixins.properties'
    assert not any(line.strip().startswith('mixin.perf.optimize_surface_rules') for line in modern.read_text().splitlines())
    with modern.open('ab') as f:
        f.write(b'\nmixin.perf.optimize_surface_rules=false\n')
    shutil.copy2(addon_jar,stage/'mods'/addon_jar.name)
    return prepare(stage,dest,**kwargs)

if __name__=='__main__':
    target,=sys.argv[1:]
    assert target.isalnum() and target.startswith(('TdBench','BclBench'))
    extra=target.startswith('BclBench')
    instance=Path(os.environ['APPDATA'])/'PrismLauncher/instances/1.21.1 neoforge rpg/minecraft'
    original,=(instance/'saves').glob('* (9)')
    out=ROOT/'build/structure-density'
    ref=out/('BclBenchPack64A' if extra else 'cubicbase1')
    template=Path(json.loads((out/'BclBenchPack64A/orogeny-inputs.json').read_bytes())['template']).resolve()
    with tempfile.TemporaryDirectory(dir=HERE/'validation8b') as tmp:
        metadata=Path(tmp)
        (metadata/'data').mkdir()
        for n in ['level.dat','data/terrain_diffusion_world_settings.dat']:
            shutil.copy2(original/n,metadata/n)
        sys.argv=[__file__,str(instance),str(template),str(metadata),target,'--regional']
        if extra:og.prepare=prepare_bcc
        og.main()
        d=out/target
        manifest=d/'orogeny-inputs.json'
        m=json.loads(manifest.read_bytes())
        m['mods']=len(list((d/'mods').glob('*.jar')))
        m['benchmark']='TD5 packed column storage comparison'
        manifest.write_text(json.dumps(m,indent=2))
        read=lambda p:json.loads((p/'input-manifest.json').read_bytes())['sha256']
        hashes,previous=read(d),read(ref)
        if extra:
            del previous['mods/bettercubiclod-1.0.6-td5-experimental.jar']
            previous['mods/'+addon_jar.name]=og.sha256(addon_jar)
        assert previous==hashes, [k for k in set(hashes)|set(previous) if hashes.get(k)!=previous.get(k)]
        print('Matched inputs:',len(hashes))
