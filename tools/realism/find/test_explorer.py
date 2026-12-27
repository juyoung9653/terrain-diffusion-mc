"""Compile the existing non-native fixture in isolation. Start no game or model."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.test_terrain_sampling import STUBS, PACKAGE


def main():
    homes = [Path(os.environ.get('JAVA_HOME', '')),
             Path(os.environ.get('APPDATA', '')) / 'PrismLauncher/java/java-runtime-delta']
    javac = next((j for h in homes if (j := shutil.which(str(h / 'bin/javac')))), shutil.which('javac'))
    if not javac:
        raise RuntimeError('JDK 21 required')
    cache = ROOT / '.gradle/caches/modules-2/files-2.1/com.google.code.gson/gson'
    gson = next(cache.rglob('gson-2.10.1.jar'))
    src = ROOT / 'common/src/main/java' / PACKAGE
    with tempfile.TemporaryDirectory(prefix='td-places-', dir=HERE) as out:
        files = []
        for relative, text in STUBS.items():
            path = Path(out) / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding='utf8')
            files.append(path)
        pipeline = ('LocalTerrainProvider InferenceExecutor DirectionalTileFocus ExactTerrainSampling ElevationDetail '
                    'EcologyData EcologyDataCache FastNoiseLite LaplacianUtils BiomeClassifier TerralithBiomeClassifier '
                    'MacroBiomeContext BroadEcologyClimate EcologyClassifier WetlandEcology WetlandTerrain ShoreClassifier '
                    'ShoreContext EcologyShowcaseProfile FreshwaterPlanOutline')
        files.extend(src / 'pipeline' / (name + '.java') for name in pipeline.split())
        files.extend((src / 'explorer').glob('*.java'))
        files.extend([src / 'infinitetensor/FloatTensor.java', HERE / 'ExplorerMarkersTest.java',
                      ROOT / 'tools/terrain_sampling/ExplorerSeedTest.java'])
        subprocess.run([javac, '--release', '21', '-encoding', 'UTF-8', '-d', out, '-cp', gson, *files], check=True)
        for test in ('ExplorerMarkersTest', 'ExplorerSeedTest'):
            subprocess.run([Path(javac).with_name('java'), '-ea', '-cp', os.pathsep.join((out, str(gson))),
                            PACKAGE.replace('/', '.') + '.pipeline.' + test], check=True, timeout=60)
    subprocess.run(['node', HERE / 'test_places.js'], check=True)


if __name__ == '__main__':
    main()
