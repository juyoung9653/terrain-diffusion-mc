"""Run deterministic search checks without starting the game or terrain provider."""
from pathlib import Path
import json
import os
import re
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
COMMON = ROOT / 'common/src/main'
WORLD = COMMON / 'java/com/github/xandergos/terraindiffusionmc/world'


def main():
    homes = [Path(os.environ.get('JAVA_HOME', '')),
             Path(os.environ.get('APPDATA', '')) / 'PrismLauncher/java/java-runtime-delta']
    javac = next((j for h in homes if (j := shutil.which(str(h / 'bin/javac')))), shutil.which('javac'))
    if not javac:
        raise RuntimeError('JDK 21 required')
    with tempfile.TemporaryDirectory(prefix='td-find-', dir=HERE) as out:
        subprocess.run([javac, '--release', '21', '-encoding', 'UTF-8', '-d', out,
                        WORLD / 'geology/GeologyModel.java', WORLD / 'TerrainFindSearch.java',
                        HERE / 'TerrainFindTest.java'], check=True)
        subprocess.run([Path(javac).with_name('java'), '-ea', '-cp', out,
                        'com.github.xandergos.terraindiffusionmc.world.TerrainFindTest'], check=True)
    translations = []
    for lang in ('en_us', 'ko_kr'):
        path = COMMON / 'resources/assets/terrain-diffusion-mc/lang' / (lang + '.json')
        data = json.loads(path.read_text(encoding='utf-8-sig'))
        translations.append({k: v.count('%s') for k, v in data.items() if k.startswith('terrain-diffusion-mc.find.')})
    assert translations[0] == translations[1] and translations[0]['terrain-diffusion-mc.find.found'] == 4
    command = (WORLD / 'TerrainFindCommand.java').read_text(encoding='utf-8')
    survey = (WORLD / 'TerrainFindSurvey.java').read_text(encoding='utf-8')
    assert 'ClickEvent.Action.SUGGEST_COMMAND' in command and 'RUN_COMMAND' not in command
    assert 'getChunkNow(' in command and 'getChunkNow(' not in survey
    assert not re.search(r'\bgetChunk\s*\(|\baddRegionTicket\s*\(|\.join\(', command + survey)
    print('PASS bilingual messages, suggested command and read-only chunk API guards')


if __name__ == '__main__':
    main()
