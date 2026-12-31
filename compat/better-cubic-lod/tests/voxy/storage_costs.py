"""Offline test of captured Voxy records. Only temporary database copies are opened."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import statistics
import subprocess
import tempfile
import zipfile

from client import BENCH, HERE, INST, JAVAC, RUNS, VOXY, launch


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def files(directory):
    return {str(p.relative_to(directory)): digest(p) for p in directory.rglob('*') if p.is_file()}


def setup(path, jar, name, *additional_sources):
    rocks, = (INST / 'mods').glob('terrain-diffusion-external-voxy-rocksdbjni-10.2.1.jar')
    libs = launch.DEFAULT_LIBRARIES
    lwjgl = libs / 'org/lwjgl'
    with zipfile.ZipFile(jar) as archive:
        (path / 'zstd.jar').write_bytes(archive.read('META-INF/jarjar/lwjgl-zstd-3.3.3.jar'))
        (path / 'lwjgl_zstd.dll').write_bytes(archive.read('lwjgl_zstd.dll'))
    with zipfile.ZipFile(lwjgl / 'lwjgl-natives-windows/3.3.3/lwjgl-natives-windows-3.3.3.jar') as archive:
        (path / 'lwjgl.dll').write_bytes(archive.read(next(k for k in archive.namelist() if k.endswith('lwjgl.dll'))))
    cp = os.pathsep.join(map(str, [rocks, lwjgl / 'lwjgl/3.3.3/lwjgl-3.3.3.jar',
                                   libs / 'it/unimi/dsi/fastutil/8.5.12/fastutil-8.5.12.jar',
                                   path / 'zstd.jar', path, jar]))
    subprocess.run([JAVAC, '-proc:none', '--release', '21', '-cp', cp, '-d', path,
                    HERE / (name + '.java'), *additional_sources], check=True, cwd=path)
    return [JAVAC.with_name('java.exe'), '-Djava.library.path=' + str(path), '-Djava.io.tmpdir=' + str(path),
            '-cp', cp, name]


def sources():
    for run in ('v5', 'v3'):
        if json.loads((RUNS / run / 'voxy-check.json').read_bytes())['status'] != 'success':
            raise ValueError('Missing successful capture for ' + run)
        db, = (RUNS / run / 'saves/BclVoxyFresh/voxy').glob('*/storage')
        yield run, db


def measure():
    dbs = dict(sources())
    before = {k: files(v) for k, v in dbs.items()}
    rows = []
    with tempfile.TemporaryDirectory(dir=BENCH) as tmp:
        path = Path(tmp)
        cmd = setup(path, VOXY, 'StorageCosts')
        for name, db in dbs.items():
            shutil.copytree(db, path / name)
        with subprocess.Popen([*cmd, *dbs], stdout=subprocess.PIPE, text=True, cwd=path) as proc:
            for line in proc.stdout:
                print(line.rstrip(), flush=True)
                run, part, *fields = line.split()
                keys = ('round', 'level', 'frames', 'bytes', 'encodeNs', 'decodeNs', 'identical')
                rows.append(dict(run=run, part=part, **dict(zip(keys, map(int, fields), strict=True))))
            if proc.wait():
                raise RuntimeError('Measurement failed')
    if before != {k: files(v) for k, v in dbs.items()}:
        raise ValueError('Original inputs changed')
    summary = []
    for run in dbs:
        for part in ('lod1+', 'lod0'):
            for level in ([1] if part == 'lod1+' else []) + [6, 9, 12, 15, 19]:
                group = [r for r in rows if (r['run'], r['part'], r['level']) == (run, part, level)]
                if len(group) != 3 or len({r['bytes'] for r in group}) != 1 or not group[0]['frames']:
                    raise ValueError('Missing or inconsistent results')
                if level == (6 if part == 'lod0' else 1) and any(r['identical'] != r['frames'] for r in group):
                    raise ValueError('Settings do not reproduce the source frames')
                summary.append(dict(run=run, part=part, level=level, frames=group[0]['frames'],
                                    bytes=group[0]['bytes'],
                                    encodeMs=statistics.median(r['encodeNs'] for r in group) / 1e6,
                                    decodeMs=statistics.median(r['decodeNs'] for r in group) / 1e6))
    return dict(voxySha256=digest(VOXY), inputs=before, summary=summary, rounds=rows)


if __name__ == '__main__':
    report = measure()
    with tempfile.NamedTemporaryFile(mode='w', prefix='voxy-costs-', suffix='.json', dir=BENCH, delete=False) as f:
        json.dump(report, f, indent=2)
        print(f.name)
