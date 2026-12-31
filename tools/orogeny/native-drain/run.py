"""Build or check the optional Windows x64 river kernel, without Minecraft or Gradle."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
from statistics import median
import subprocess
import tempfile
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
BUILD = ROOT / 'build/native-drain'
DLL = BUILD / 'td_facets.dll'
PKG = Path('common/src/main/java/com/github/xandergos/terraindiffusionmc/hydrology')
BASE = '09280af0529b8f47e334679337537170c98a45a0'
ORDER = 'e1b09e11391f3bc75c69dbed58d38f88f1025eaab4eb7c4eda730ef84f42b131'


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def build(t):
    vs = Path(os.environ.get('TD_VCVARS64',
              'C:/Program Files (x86)/Microsoft Visual Studio/2022/BuildTools/VC/Auxiliary/Build/vcvars64.bat'))
    if not vs.is_file():
        raise FileNotFoundError(vs)
    for name in ('facets.cpp', 'steer.h'):
        shutil.copy2(HERE / name, t)
    (t / 'compile.cmd').write_text(
        '@call "%TD_VCVARS64%" >nul\n@if errorlevel 1 exit /b 1\n'
        '@cl.exe /nologo /O2 /std:c++17 /utf-8 /arch:AVX2 /fp:strict /MT /LD facets.cpp /link /OUT:td_facets.dll\n')
    subprocess.run(['cmd.exe', '/d', '/c', 'compile.cmd'], cwd=t, check=True,
                   env=dict(os.environ, TMP=str(t), TEMP=str(t), TD_VCVARS64=str(vs)))
    shutil.copy2(t / DLL.name, DLL)
    print(DLL, sha(DLL))


def dependency(folder, file):
    for root in (Path(os.environ.get('GRADLE_USER_HOME', ROOT / '.gradle')), Path.home() / '.gradle'):
        path = next((root / 'caches/modules-2/files-2.1' / folder).rglob(file), None)
        if path:
            return path.resolve()
    raise FileNotFoundError(file)


def original(name):
    return subprocess.check_output(['git', '-C', ROOT, 'show', BASE + ':' + (PKG / name).as_posix()]).decode('utf8')


def check(t):
    java = Path(os.environ.get('JAVA_HOME', ROOT / '.tmp/research-jdk21')) / 'bin'
    jna = dependency('net.java.dev.jna/jna/5.14.0', 'jna-5.14.0.jar')
    slf = dependency('org.slf4j/slf4j-api/2.0.9', 'slf4j-api-2.0.9.jar')
    with ZipFile(slf) as archive:
        for entry in archive.namelist():
            if entry.startswith('org/slf4j/') and entry.endswith('.class'):
                archive.extract(entry, t)
    base = t / 'OriginalDrainage.java'
    base.write_text(original('DrainageNetwork.java').replace('DrainageNetwork', 'OriginalDrainage'), 'utf8')
    twin = t / 'OriginalRiverMap.java'
    twin.write_text(original('RiverMap.java').replace('RiverMap', 'OriginalRiverMap')
                    .replace('DrainageNetwork', 'OriginalDrainage'), 'utf8')
    sources = [base, twin, *(ROOT / PKG).glob('*.java'), ROOT / PKG.parent / 'pipeline/FastNoiseLite.java',
               *HERE.glob('*.java')]
    mock = t / 'mock'
    mock.mkdir()
    (mock / 'Native.java').write_text('package com.sun.jna; public class Native { '
        'public static void register(Class<?> cl, String s) { throw new AssertionError("test-native-error"); } }')
    for out, src in [(t, sources), (mock, [mock / 'Native.java'])]:
        subprocess.run([java / 'javac.exe', '-J-XX:ActiveProcessorCount=2', '-proc:none',
                        '-encoding', 'UTF-8', '-d', out, '-cp', out, *src], cwd=t, check=True)
    result = {'base': BASE, 'sha256': {f.name: sha(f) for f in
              [*sources, DLL, jna, slf, HERE / 'facets.cpp', HERE / 'steer.h']}}
    flag = '-Dtd.river.facetsDll='

    def run(name, main, flags, lib=jna, args=()):
        cp = os.pathsep.join(map(str, [t, lib])) if lib else str(t)
        proc = subprocess.run([java / 'java.exe', '-XX:ActiveProcessorCount=2', '-Xmx760m',
                '-Djava.io.tmpdir=' + str(t), *flags, '-cp', cp,
                'com.github.xandergos.terraindiffusionmc.hydrology.' + main, *args],
                cwd=t, capture_output=True, timeout=100)
        (BUILD / (name + '.log')).write_bytes(proc.stdout + b'\n' + proc.stderr)
        if proc.returncode:
            print(proc.stderr.decode(errors='replace')[-1500:])
        proc.check_returncode()
        lines = proc.stdout.decode().splitlines()
        if not lines or not lines[-1].startswith('PASS '):
            raise RuntimeError('Missing success marker for ' + name)
        return lines

    bad = t / 'invalid.dll'
    bad.write_bytes(b'not a portable executable')
    for name, flags, lib in [
            ('off', [], jna), ('missing', [flag + str(t / 'missing.dll')], jna),
            ('invalid', [flag + str(bad)], jna), ('relative', [flag + 'abc.dll'], jna),
            ('digest', [flag + str(DLL), '-Dtd.river.facetsSha256=ffff'], jna),
            ('nojna', [flag + str(DLL)], None), ('fatal', [flag + str(DLL)], mock)]:
        lines = run(name, 'FallbackCheck', flags, lib, [name])
        if lines[-1] != 'PASS ' + name:
            raise RuntimeError(name)
        result.setdefault('fallback', []).append(name)
    flags = [flag + str(DLL), '-Dtd.river.facetsSha256=' + sha(DLL)]
    lines = run('network', 'DrainCheck', flags)
    if not lines[0].startswith('EXACT '):
        raise RuntimeError('Missing exact result')
    result['networkComparison'] = lines[0]
    for i, shape in enumerate(['slope', 'basin', 'shore', 'ocean']):
        for key, index in [('network', -2), ('withDischarge', -1)]:
            samples = [[int(s.split()[index]) for s in lines if s.startswith(f'TIME {i} {mode} ')] for mode in (0, 1)]
            if not all(len(group) == 6 for group in samples):
                raise RuntimeError('Missing network timing')
            result.setdefault(shape, {})[key] = dict(medianMs=[median(group)/1e6 for group in samples], ns=samples)
    lines = run('maps', 'MapCheck', flags)
    samples = [[int(s.split()[-1]) for s in lines if s.startswith('MAP ') and int(s.split()[2]) == mode]
               for mode in (0, 1)]
    if lines[-1] != 'PASS 30654608 ' + ORDER or not all(len(group) == 8 for group in samples):
        raise RuntimeError('Region order, river output or map timing differs')
    result['maps'] = dict(order=lines[-4:], medianMs=[median(group)/1e6 for group in samples], ns=samples)
    (BUILD / 'results.json').write_text(json.dumps(result, indent=2), encoding='utf8')
    print(result['networkComparison'], result['maps']['medianMs'], 'PASS')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build', action='store_true')
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    if not args.build and not args.check:
        parser.error('Specify --build and/or --check')
    BUILD.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=BUILD) as folder:
        if args.build:
            build(Path(folder))
        if args.check:
            check(Path(folder))
