"""Patch only the two storage classes of the tested Voxy graphics build."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
BENCH = ROOT / 'build/og-regional/build/cubic-bench'
PRISM = Path(os.environ['APPDATA']) / 'PrismLauncher'
MODS = PRISM / 'instances/1.21.1 neoforge rpg/minecraft/mods'
NAME = 'voxy-0.2.12-alpha.jar'
BASE = '5a5eeff49f9348b67b1895ffd7f89a9c937404a171e9ceac66c6833d2e883147'
PREFIX = 'me/cortex/voxy/common/config/'
CLASSES = (PREFIX+'compressors/ZSTDCompressor', PREFIX+'storage/rocksdb/RocksDBStorageBackend')


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def build(source, base, output):
    if digest(base) != BASE:
        raise ValueError('Expected the tested Voxy graphics build as input')
    java = source / 'src/main/java'
    sources = [java / (c+'.java') for c in CLASSES]
    output.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=output) as tmp:
        work = Path(tmp)
        classes = work / 'classes'
        classes.mkdir()
        zstd = work / 'zstd.jar'
        with ZipFile(base) as old:
            zstd.write_bytes(old.read('META-INF/jarjar/lwjgl-zstd-3.3.3.jar'))
        libs = PRISM / 'libraries'
        cp = [base, zstd, libs/'org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar',
              libs/'it/unimi/dsi/fastutil/8.5.12/fastutil-8.5.12.jar',
              MODS/'terrain-diffusion-external-voxy-rocksdbjni-10.2.1.jar']
        subprocess.run([PRISM/'java/java-runtime-delta/bin/javac.exe', '-encoding', 'UTF-8',
                        '--release', '21', '-proc:none', '-cp', os.pathsep.join(map(str,cp)),
                        '-d', classes, *sources], check=True, cwd=work)
        compiled = {f.relative_to(classes).as_posix(): f.read_bytes() for f in classes.rglob('*.class')}
        with ZipFile(base) as old, ZipFile(work/NAME,'x') as out:
            if not compiled.keys() <= set(old.namelist()) or not all(c+'.class' in compiled for c in CLASSES):
                raise ValueError('Unexpected Voxy storage class layout')
            for entry in old.infolist():
                name = entry.filename
                data = compiled[name] if name in compiled else old.read(entry)
                out.writestr(entry, data)
        with ZipFile(base) as old, ZipFile(work/NAME) as new:
            if new.testzip() or old.namelist()!=new.namelist():
                raise ValueError('Invalid package')
            changed = [n for n in new.namelist() if new.read(n)!=old.read(n)]
            if not all(c+'.class' in changed for c in CLASSES) or not set(changed)<=compiled.keys():
                raise ValueError('Incorrect storage patch')
        info = dict(original=BASE, sha256=digest(work/NAME), changed=changed,
                    sources={p.relative_to(java).as_posix():digest(p) for p in sources})
        dest = output/NAME
        if dest.exists() and digest(dest)!=info['sha256']:
            raise FileExistsError('Choose a new output directory for a different build')
        if not dest.exists():
            (work/NAME).rename(dest)
        (output/'voxy-build.json').write_text(json.dumps(info,indent=2),encoding='utf8')
        print(dest,info)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--source',type=Path,default=ROOT.parent/'Voxy-Neoforge.-1.21.1')
    cli.add_argument('--base',type=Path,default=MODS/NAME)
    cli.add_argument('--output',type=Path,default=BENCH/'voxy-storage')
    args = cli.parse_args()
    build(args.source.resolve(), args.base.resolve(), args.output.resolve())
