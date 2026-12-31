"""Build only the isolated compatibility add-on against the installed TD and Voxy."""
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED
from hashlib import sha256
import argparse
import os, subprocess, json
project=Path(__file__).resolve().parent
root=project.parents[1]
bench=root/'build/cubic-bench'
mods=Path(os.environ['APPDATA'])/'PrismLauncher/instances/1.21.1 neoforge rpg/minecraft/mods'
javac=Path(os.environ['APPDATA'])/'PrismLauncher/java/java-runtime-delta/bin/javac.exe'
md=root/'neoforge/build/moddev'
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--td',type=Path,help='Compile against this TD candidate JAR')
parser.add_argument('--voxy',type=Path,default=mods/'voxy-0.2.12-alpha.jar')
parser.add_argument('--out-dir',type=Path,default=bench/'river6-bcl')
args=parser.parse_args()
bcc,=(bench/'bcc').glob('*.jar')
td=args.td
if td is None:
    td,=mods.glob('NeoForge-terrain-diffusion-mc-*.jar')
voxy=args.voxy
def digest(f): return sha256(f.read_bytes()).hexdigest()
assert digest(bcc)=='998eb5483c95927fe633572ce7611b569abb423ccc407caec20ac448e7dddcc2'
assert digest(voxy) in ('5a5eeff49f9348b67b1895ffd7f89a9c937404a171e9ceac66c6833d2e883147',
                        '64089027de38682eb2fae092108dc40d7093242d7f30078775bd0039757597f3',
                        '84306db749ac3de02c1461d6ec12b7bf24ee88e7f6845514c8e0fa2598e9c33a')
extras,=(Path(os.environ.get('GRADLE_USER_HOME') or root/'.gradle')/'caches/modules-2/files-2.1/io.github.llamalad7/mixinextras-neoforge/0.5.5').rglob('mixinextras-neoforge-0.5.5.jar')
cp=[md/'artifacts/neoforge-21.1.264.jar',bcc,td,voxy,extras]+[Path(f) for f in (md/'serverLegacyClasspath.txt').read_text(encoding='utf8').splitlines() if f]
assert all(f.exists() for f in cp), [str(f) for f in cp if not f.exists()]
sources=sorted((project/'src/main/java').rglob('*.java'))
res=project/'src/main/resources'
version="1.0.7-td5-experimental"
args.out_dir.mkdir(parents=True,exist_ok=True)
out=args.out_dir/('bettercubiclod-'+version+'.jar')
print('TD:',td,digest(td),flush=True)
with TemporaryDirectory(dir=bench) as tf:
    tmp=Path(tf)
    compile_args=tmp/'compile.args'
    compile_args.write_text('-classpath "'+';'.join(f.as_posix() for f in cp)+'"',encoding='utf8')
    classes=tmp/'classes'
    classes.mkdir()
    subprocess.run([javac,'-J-Dfile.encoding=UTF-8','-encoding','UTF-8','-proc:none','--release','21','-d',classes,'@'+str(compile_args),*sources],check=True)
    with ZipFile(tmp/out.name,'w',ZIP_DEFLATED) as jar:
        for base in (classes,res):
            for f in sorted(base.rglob('*')):
                if f.is_file():
                    name=f.relative_to(base).as_posix()
                    data=f.read_bytes()
                    # Preserve the tested dimension data bytes across Git line-ending conversions.
                    if name.startswith('data/') and name.endswith('.json'):
                        data=data.replace(b'\r\n', b'\n').replace(b'\n', b'\r\n')
                    if name=='META-INF/neoforge.mods.toml': data=data.replace(b'${version}',version.encode())
                    if name=='bettercubiclod.mixins.json': data=json.dumps(json.loads(data)).encode()
                    jar.writestr(name,data)
    with ZipFile(tmp/out.name) as jar:
        assert jar.testzip() is None
        conf=json.loads(jar.read('bettercubiclod.mixins.json'))
        for mixin in conf['client']+conf['mixins']:
            assert conf['package'].replace('.','/')+'/'+mixin+'.class' in jar.namelist()
    if out.exists():
        # Preserve the file and SHA-256 used for earlier runs when only ZIP timestamps differ.
        with ZipFile(out) as previous, ZipFile(tmp/out.name) as new:
            identical=previous.namelist()==new.namelist() and all(previous.read(k)==new.read(k) for k in new.namelist())
        if not identical:
            raise FileExistsError('Different build already exists. Select a new output directory.')
        print('All compiled classes and resources match the tested JAR.')
    else:
        (tmp/out.name).replace(out)
print(out, digest(out))
