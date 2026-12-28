"""Check mineral drops, optional data, and the real production model without a game."""
import argparse
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import zipfile
import zlib

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
MAIN = ROOT / 'common/src/main'
SOURCE = MAIN / 'java/com/github/xandergos/terraindiffusionmc'
NAMESPACE = 'terrain-diffusion-mc'
ASSETS = MAIN / 'resources/assets' / NAMESPACE
DATA = MAIN / 'resources/data'
MINERALS = ('rock_salt', 'native_sulfur', 'gypsum')
AFFINITIES = ('coal', 'copper', 'iron', 'gold', 'lapis', 'redstone', 'diamond', 'zinc', 'emerald')


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def assets():
    pixels = set()
    pickaxe = read(DATA / 'minecraft/tags/block/mineable/pickaxe.json')
    for mineral in MINERALS:
        name = f'{NAMESPACE}:{mineral}'
        model = f'{NAMESPACE}:block/{mineral}'
        assert name in pickaxe['values'] and not pickaxe['replace']
        for locale in ('ko_kr', 'en_us'):
            assert read(ASSETS / f'lang/{locale}.json')[f'block.{NAMESPACE}.{mineral}']
        assert read(ASSETS / f'blockstates/{mineral}.json')['variants']['']['model'] == model
        assert read(ASSETS / f'models/item/{mineral}.json')['parent'] == model
        assert read(ASSETS / f'models/block/{mineral}.json')['textures']['all'] == model
        image = (ASSETS / f'textures/block/{mineral}.png').read_bytes()
        assert image[:8] == bytes.fromhex('89504e470d0a1a0a')
        assert struct.unpack_from('>2I2B', image, 16) == (16, 16, 8, 2)
        raster = zlib.decompress(image[41:41 + struct.unpack_from('>I', image, 33)[0]])
        assert len(raster) == 16 * 49 and raster not in pixels
        pixels.add(raster)
        loot = read(DATA / NAMESPACE / f'loot_table/blocks/{mineral}.json')
        (pool,) = loot['pools']
        assert pool['rolls'] == 1 and pool['entries'] == [{'type': 'minecraft:item', 'name': name}]
        assert pool['conditions'] == [{'condition': 'minecraft:survives_explosion'}]
    for family in AFFINITIES:
        tag = read(DATA / NAMESPACE / f'tags/block/ore_affinities/{family}.json')
        vanilla_or_create, common = tag['values']
        assert common == {'id': f'#c:ores/{family}', 'required': False}
        if family == 'zinc':
            assert vanilla_or_create == {'id': 'create:zinc_ore', 'required': False}
        else:
            assert vanilla_or_create == f'minecraft:{family}_ore'
    print('PASS three distinct mineral blocks, translations, one-for-one loot and nine ore affinities')


def optional_mods(mods):
    create, = mods.glob('create-1*.jar')
    variants, = mods.glob('excavatedvariants-*.jar')
    with zipfile.ZipFile(create) as archive:
        zinc = json.loads(archive.read('data/create/worldgen/configured_feature/zinc_ore.json'))
        assert any(t['target'].get('tag') == 'minecraft:stone_ore_replaceables'
                   and t['state']['Name'] == 'create:zinc_ore' for t in zinc['config']['targets'])
    prefix = 'defaultresources/globaldata/excavated_variants/excavated_variants/'
    with zipfile.ZipFile(variants) as archive:
        for metal in AFFINITIES:
            mod = 'create' if metal == 'zinc' else 'minecraft'
            spec = json.loads(archive.read(f'{prefix}ore/{mod}/{metal}_ore.json'))
            assert f'{mod}:{metal}_ore' in spec['blocks']
        for host in ('minecraft/granite', 'minecraft/andesite', 'minecraft/dripstone', 'create/limestone'):
            spec = json.loads(archive.read(f'{prefix}stone/{host}.json'))
            assert 'excavated_variants:overworld' in spec['types']
            assert spec['block'] == host.replace('/', ':') + ('_block' if host.endswith('dripstone') else '')
    print('PASS installed data', create.name, variants.name, '(registration requires runtime)')


def model():
    homes = [Path(os.environ.get('JAVA_HOME', '')),
             Path(os.environ.get('APPDATA', '')) / 'PrismLauncher/java/java-runtime-delta']
    javac = next((j for h in homes if (j := shutil.which(str(h / 'bin/javac')))), shutil.which('javac'))
    if not javac:
        raise RuntimeError('JDK 21 required')
    with tempfile.TemporaryDirectory(prefix='td-minerals-', dir=HERE) as output:
        files = [SOURCE / f'world/geology/{s}.java' for s in ('GeologyModel', 'RockColumn', 'OreAffinity')]
        subprocess.run([javac, '--release', '21', '-encoding', 'UTF-8', '-d', output, *files,
                        SOURCE / 'pipeline/RealisticTerrain.java', SOURCE / 'pipeline/RegionalStrata.java',
                        HERE / 'MineralTest.java'], check=True)
        subprocess.run([Path(javac).with_name('java'), '-ea', '-cp', output,
                        'com.github.xandergos.terraindiffusionmc.world.geology.MineralTest'], check=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mods', type=Path, help='Also check the installed Create and Excavated Variants jars')
    args = parser.parse_args()
    assets()
    if args.mods:
        optional_mods(args.mods)
    model()
