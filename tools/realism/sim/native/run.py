"""Generate a new model window with the installed TD assets, without opening a world."""
from __future__ import annotations

from collections import Counter, deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import gzip
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import threading
import time
import zipfile
import zlib

from tools.realism import lab

HERE = Path(__file__).resolve().parent
BASE = lab.SOURCE.parents[1]
SIZES = (32, 48, 64, 128, 256, 512)
PIPELINE = """LocalTerrainProvider CoarseBiomeHints InferenceExecutor DirectionalTileFocus
ExactTerrainSampling ElevationDetail EcologyData EcologyDataCache EcologyRustCodec BiomeClassifier
TerralithBiomeClassifier MacroBiomeContext EcologyClassifier WetlandEcology WetlandTerrain
ShoreClassifier ShoreContext EcologyShowcaseProfile FreshwaterPlanOutline""".split()
RIVER = """DrainagePlanner RiverGeometry SurfaceRiverPlan InfiniteRiverPlanner SurfaceRiverAtlas
SurfaceRiverTiles SurfaceRiverTerrain SurfaceRiverHydraulics SurfaceLakes SurfaceRiverMorphology
SurfaceRiverShore SurfaceRiverChannel SurfaceRiverMouth""".split()
MAIN = 'com.github.xandergos.terraindiffusionmc.world.river.NativeWindow'
ASSETS = ('world_pipeline_config.json', 'pipeline_data.json', 'coarse_model.onnx',
          'base_model.onnx', 'decoder_model_fp16.onnx')
ORT = 'com.microsoft.onnxruntime/onnxruntime_gpu/*/*/onnxruntime_gpu-*.jar'
DLL_PATH = 'ai/onnxruntime/native/win-x64/'
DLLS = ('onnxruntime.dll', 'onnxruntime4j_jni.dll', 'onnxruntime_providers_shared.dll',
        'onnxruntime_providers_cuda.dll')


def _fingerprint(files):
    return hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()


def _sources():
    from tools.realism.sim.forest.run import sources as forest_sources
    from tools.realism.sim.geology.fresh import SOURCE_FILES

    sources = [lab.SOURCE.with_name(n + '.java') for n in lab.FILES + PIPELINE]
    sources += sorted((BASE / 'infinitetensor').glob('*.java'))
    sources += [BASE / 'world/river' / (n + '.java') for n in RIVER]
    sources += [BASE / 'world/HeightConverter.java', BASE / 'world/OceanDepthProfile.java',
                next(lab.STUBS.rglob('ModelAssetManager.java')), *sorted(HERE.glob('*.java'))]
    # Compile shared pipeline and ecology inputs only once, even when used by all three stages.
    return list(dict.fromkeys([*sources, *SOURCE_FILES, *forest_sources(fresh=True)]))


def _source_hash(sources):
    return _fingerprint({f.name: lab.sha(f) for f in sources + [Path(__file__)]})


def _stamp(path):
    stat = path.stat()
    return stat.st_ino, stat.st_size, stat.st_mtime_ns


def _model_state(folder):
    paths = [folder / name for name in ASSETS]
    paths.extend(sorted(p for p in (folder / 'onnx-cache').glob('*.onnx')
                        if p.name.startswith(('base-', 'coarse-'))))
    return tuple((path.name, _stamp(path)) for path in paths)


def _runtime(jar, work):
    """Split the Windows runtime so the native libraries can be staged during javac."""
    if os.name != 'nt' or platform.machine().lower() not in ('amd64', 'x86_64'):
        return jar, None
    with zipfile.ZipFile(jar) as archive:
        if (b'Implementation-Version: 1.20.0' not in archive.read('META-INF/MANIFEST.MF').splitlines()
                or not all(DLL_PATH + name in archive.namelist() for name in DLLS)
                or any(name.upper().endswith('.SF') for name in archive.namelist())):
            return jar, None
        # ORT 1.20 extracts bundled providers *before* checking native.path. Keep
        # the original classes and version manifest, with the DLLs beside the JAR.
        folder = work / 'ort'
        folder.mkdir()
        classes = folder / 'runtime.jar'
        with zipfile.ZipFile(classes, 'x') as target:
            for entry in archive.infolist():
                if not entry.filename.startswith('ai/onnxruntime/native/'):
                    target.writestr(entry, archive.read(entry))
    return classes, folder


def _libraries(jar, folder):
    with zipfile.ZipFile(jar) as archive:
        for name in DLLS:
            info = archive.getinfo(DLL_PATH + name)
            path = folder / name
            with archive.open(info) as src, path.open('xb') as dst:
                shutil.copyfileobj(src, dst, length=1 << 20)
            # Verify the written DLL before loading it. A sequential read here also
            # avoids the long first CUDA library load on the Windows test machine.
            crc = 0
            with path.open('rb') as check:
                while block := check.read(1 << 20):
                    crc = zlib.crc32(block, crc)
                if check.tell() != info.file_size or crc != info.CRC:
                    raise RuntimeError(f'지형 계산 라이브러리가 올바르게 복사되지 않았습니다. {name}')


def _compile(work):
    java = lab.JAVA / 'bin'
    jars = [lab.cached(p) for p in (
        ORT, 'com.google.code.gson/gson/*/*/gson-*.jar', 'org.slf4j/slf4j-api/*/*/slf4j-api-*.jar',
        'net.java.dev.jna/jna/*/*/jna-*.jar')]
    sources = _sources()
    code_hash = _source_hash(sources)
    ort = jars[0]
    jars[0], folder = _runtime(ort, work)
    options = [f'-Donnxruntime.native.path={folder}'] if folder else []
    with ThreadPoolExecutor(1) as pool:
        runtime = pool.submit(_libraries, ort, folder) if folder else None
        # javac's ZIP filesystem can fail while closing archives inside a protected Gradle cache.
        deps = [shutil.copyfile(jar, work / jar.name) for jar in jars[1:]]
        cp = os.pathsep.join(map(str, [work, jars[0], *deps, lab.ROOT / 'common/src/main/resources']))
        result = subprocess.run([java / 'javac.exe', '-J-XX:TieredStopAtLevel=1', '-source', '21', '-target', '21',
                                 '-proc:none', '-encoding', 'UTF-8', '-cp', cp, '-d', work, *sources],
                                cwd=work, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if result.returncode or b'AccessDeniedException' in result.stdout or b'jdk.zipfs' in result.stdout:
            raise RuntimeError(f'지형 코드 준비 오류 ({result.returncode})\n{result.stdout.decode(errors="replace")[-2200:]}')
        if runtime:
            runtime.result()
    return [java / 'java.exe', *options, '-Xmx6g', '-ea', '-Dfile.encoding=UTF-8', f'-Djava.io.tmpdir={work}',
            '-Dtd.inference.parallelSeedChannels=true', '-Dtd.inference.prefetchBaseSource=true',
            '-Dtd.ecology.disableRust=true', f'-Dtd.capture.models={work / "models"}',
            '-Dtd.capture.preoptimizedDecoder=true', '-cp', cp, MAIN], code_hash


def _copy_asset(source, destination):
    """Hash the exact immutable chunks being written, with at most one update in flight."""
    before = _stamp(source)
    digest = hashlib.sha256()
    with source.open('rb') as src, destination.open('xb') as dst, ThreadPoolExecutor(1) as pool:
        pending = None
        while block := src.read(4 << 20):
            if pending:
                pending.result()
            pending = pool.submit(digest.update, block)
            dst.write(block)
        if pending:
            pending.result()
    if before != _stamp(source) or destination.stat().st_size != before[1]:
        raise RuntimeError(f'복사 중 모델 파일이 달라졌습니다. {source.name}')
    return digest.hexdigest()


def _copy_models(source, work):
    target = work / 'models'
    target.mkdir()
    files = {}
    for name in ASSETS:
        path = source / name
        destination = target / ('decoder_model.onnx' if name == 'decoder_model_fp16.onnx' else name)
        files[name] = _copy_asset(path, destination)
    return files


def _prepared_models(source, work, files):
    """Mirror only the two cache keys OnnxModel would use for these exact copied inputs."""
    with zipfile.ZipFile(lab.cached(ORT)) as runtime:
        lines = runtime.read('META-INF/MANIFEST.MF').decode().splitlines()
    version = next((line.split(': ', 1)[1] for line in lines if line.startswith('Implementation-Version: ')), None)
    prepared = {}
    if not version or not all(c.isalnum() or c in '.-_' for c in version):
        return prepared
    for stage in ('coarse', 'base'):
        name = f"{stage}-{version}-{files[stage + '_model.onnx'][:16]}.onnx"
        src = source / 'onnx-cache' / name
        if not src.is_file():
            continue
        dst = work / 'models/onnx-cache' / name
        dst.parent.mkdir(exist_ok=True)
        prepared[name] = _copy_asset(src, dst)
    return prepared


def _origin(seed, x, z, size):
    if type(seed) is not int or not -(1 << 63) <= seed < (1 << 63):
        raise ValueError('시드는 부호가 있는 64비트 정수여야 합니다.')
    if type(size) is not int or size not in SIZES:
        raise ValueError('한 변을 ' + ', '.join(map(str, SIZES)) + ' 중에서 지정해 주세요.')
    if any(type(c) is not int or abs(c) > 29_999_900 for c in (x, z)):
        raise ValueError('마인크래프트 월드 안의 정수 좌표를 입력해 주세요.')
    origin = tuple((c - size // 2) // 16 * 16 for c in (x, z))
    if any(c < -29_999_984 or c + size > 29_999_984 for c in origin):
        raise ValueError('선택한 범위가 월드 경계를 넘습니다. 크기를 줄이거나 중심을 안쪽으로 옮겨 주세요.')
    return origin


class WarmSession:
    """One serialized inference process. Each generate() has a fresh preview and private tiles."""

    def __init__(self, models: Path | None = None):
        self.models = (lab.MODELS if models is None else Path(models)).resolve()
        self._guard = threading.Lock()
        self._proc = None
        self._resources = ExitStack()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()

    @property
    def classes(self) -> Path | None:
        """Session-owned bytecode. Per-request data never lives in the class path."""
        proc = self._proc
        return self._work if proc is not None and proc.returncode is None else None

    def _open(self, report):
        for name in ASSETS:
            if not (self.models / name).is_file():
                raise FileNotFoundError(f'설치된 지형 모델을 찾을 수 없습니다. {self.models / name}')
        self._resources.enter_context(lab.exclusive_lock(lab.ROOT))
        self._work = Path(self._resources.enter_context(tempfile.TemporaryDirectory(prefix='td-new-seed-')))
        report('지형 계산 코드를 준비하고 모델을 임시 폴더에 복사하는 중입니다.')
        self._model_state = _model_state(self.models)
        with ThreadPoolExecutor(1) as pool:
            compiler = pool.submit(_compile, self._work)
            self._files = _copy_models(self.models, self._work)
            self._prepared = _prepared_models(self.models, self._work, self._files)
            command, self._code_hash = compiler.result()
        if not self._unchanged():
            raise RuntimeError('준비하는 동안 지형 코드나 모델이 바뀌었습니다. 다시 실행해 주세요.')
        self._proc = subprocess.Popen(command, cwd=self._work, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                      stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')

    def _unchanged(self):
        return self._model_state == _model_state(self.models) and self._code_hash == _source_hash(_sources())

    def _stop(self, *, failed=False):
        proc, self._proc = self._proc, None
        if proc is not None:
            # EOF lets Java drain inference and close the native models before removing their files.
            output, _ = proc.communicate()
            if not failed and (proc.returncode or 'AccessDeniedException' in output):
                raise RuntimeError(f'지형 계산 종료 오류 ({proc.returncode})\n{output[-2200:]}')

    def _release(self):
        try:
            self._stop()
        finally:
            self._resources.close()

    def close(self):
        with self._guard:
            self._release()

    def _exchange(self, folder, command, report):
        proc = self._proc
        proc.stdin.write(command + '\n')
        proc.stdin.flush()
        log = deque(maxlen=35)
        for raw in proc.stdout:
            line = raw.strip()
            if line == 'TD_WINDOW_READY ' + folder.name:
                break
            log.append(line)
            if line == 'LOAD':
                report('지형 모델을 불러오는 중입니다.')
            elif line.startswith('TERRAIN '):
                report(f'지형과 기후를 계산하는 중입니다. {line.split()[-1]}번째 구역')
            elif line.startswith('RIVER '):
                report(f'강과 호수 주변의 지형을 계산하는 중입니다. {line.split()[-1]}번째 구역')
            elif 'AccessDeniedException' in line:
                raise RuntimeError(line)
        else:
            raise RuntimeError('지형 모델 실행 중 오류가 발생했습니다.\n' + '\n'.join(log))

    def stage(self, name, payload, densities=()):
        """Reuse the window JVM. Each stage has private, short-lived input and output files."""
        if name not in ('BLOCKS', 'FOREST') or (name == 'BLOCKS') != (len(densities) == 0):
            raise ValueError('지형 계산 단계가 잘못되었습니다.')
        if len(densities) > 4 or any(type(d) not in (float, int) or not 0 <= d <= 2 for d in densities):
            raise ValueError('나무 밀도는 0~2배로 지정하세요.')
        with self._guard:
            if self._proc is None:
                raise RuntimeError('지형 계산을 먼저 실행하세요.')
            try:
                with tempfile.TemporaryDirectory(prefix='request-', dir=self._work) as temp:
                    folder = Path(temp)
                    (folder / 'input.bin').write_bytes(payload)
                    command = ' '.join([name, folder.name, *map(str, densities)])
                    try:
                        self._exchange(folder, command, lambda _: None)
                    except BaseException:
                        self._stop(failed=True)
                        raise
                    return (folder / 'result.bin').read_bytes()
            except BaseException:
                self._release()
                raise

    def _request(self, folder, seed, x0, z0, size, rivers, report):
        self._exchange(folder, f'{seed} {x0} {z0} {size} {str(rivers).lower()} {folder.name}', report)
        data = json.loads((folder / 'window.json').read_bytes())
        if (data['seed'], data['x0'], data['z0'], data['size'], data['metrics']['rivers']) != (seed, x0, z0, size, rivers):
            raise ValueError('새 시드 결과의 좌표나 설정이 다릅니다.')
        if rivers:
            data['metrics']['riverInputSha256'] = {
                p.parent.name: hashlib.sha256(gzip.decompress(p.read_bytes())).hexdigest()
                for p in sorted((folder / 'rivers').glob('*/*/input.bin.gz'))}
        return data

    def generate(self, seed: int, x: int, z: int, size: int, *, rivers: bool = False,
                 models: Path | None = None, progress=None, margin: int = 0) -> dict:
        """Return the visible square plus an optional full chunk of plant neighbours on each side."""
        x0, z0 = _origin(seed, x, z, size)
        if type(margin) is not int or margin not in (0, 16):
            raise ValueError('식물 계산에 쓸 주변 범위는 0칸 또는 16칸입니다.')
        x0, z0, size = x0 - margin, z0 - margin, size + 2 * margin
        if models is not None and Path(models).resolve() != self.models:
            raise ValueError('다른 지형 모델은 새 세션에서 사용해 주세요.')
        if (self.models / 'conditioning' / f'{seed}.tdcm').exists():
            raise ValueError('이 시드는 별도 지형 조건 지도를 사용합니다. 현재 새 시드 보기에서는 지원하지 않습니다.')
        report = progress if progress is not None else lambda _: None
        with self._guard:
            started = time.perf_counter()
            try:
                if self._proc is not None and not self._unchanged():
                    report('지형 코드나 모델이 변경되어 새로 준비합니다.')
                    self._release()
                reused = self._proc is not None
                if not reused:
                    self._open(report)
                launch = time.perf_counter()
                with tempfile.TemporaryDirectory(prefix='request-', dir=self._work) as temp:
                    try:
                        data = self._request(Path(temp), seed, x0, z0, size, rivers, report)
                    except BaseException:
                        # Drain any in-flight work before the request's directory is cleaned up.
                        self._stop(failed=True)
                        raise
                data['metrics'].update(modelSha256=dict(self._files), sourceSha256=self._code_hash,
                                       preparedModelSha256=dict(self._prepared), reusedModels=reused,
                                       inferenceSeconds=round(time.perf_counter() - launch, 3),
                                       seconds=round(time.perf_counter() - started, 3),
                                       waterKinds=dict(Counter(data['waterKind'])))
                return data
            except BaseException:
                self._release()
                raise


def generate(seed: int, x: int, z: int, size: int, *, rivers: bool = False, models: Path | None = None,
             progress=None, margin: int = 0) -> dict:
    """Generate a chunk-aligned square. All arrays have X as the fastest varying dimension."""
    with WarmSession(models) as session:
        return session.generate(seed, x, z, size, rivers=rivers, progress=progress, margin=margin)
