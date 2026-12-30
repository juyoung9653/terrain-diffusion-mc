"""Stage ungenerated Orogeny worlds using dedicated workspace world metadata."""
from pathlib import Path
import argparse
import gzip
import json
import shutil
import tempfile

from prepare_fixture import prepare
from prepare_controlled_beach_fixture import NBT_FIELDS
from build_evidence import sha256

ROOT = Path(__file__).resolve().parents[2]
SEED = -4246927325587241764
REGIONAL_SEED = 6625205117135903454


def stage_world(world, target, seed=SEED, expected_scale=5):
    raw = gzip.decompress((world / 'level.dat').read_bytes())
    fields = NBT_FIELDS(raw)
    edits = []
    if ('Data','Player') in fields:
        _, start, end, _ = fields['Data','Player']
        header = b'\x0a\x00\x06Player'
        if raw[start-len(header):start] != header:
            raise ValueError('Unexpected player tag')
        edits.append((start-len(header), end, b''))
    kind, start, end, _ = fields['Data','initialized']
    if kind != 1:
        raise ValueError('Expected byte initialized')
    edits.append((start, end, bytes(1)))
    for start, end, payload in sorted(edits, reverse=True):
        raw = raw[:start] + payload + raw[end:]
    final = NBT_FIELDS(raw)
    if (('Data','Player') in final or final['Data','initialized'][3] != 0
            or final['Data','WorldGenSettings','seed'][3] != seed
            or final['Data','WorldGenSettings','generate_features'][3] != 1):
        raise ValueError('Expected uninitialized TD world with original structure settings and seed')
    (target/'data').mkdir(parents=True)
    (target/'level.dat').write_bytes(gzip.compress(raw,mtime=0))
    file = Path('data/terrain_diffusion_world_settings.dat')
    scale = NBT_FIELDS(gzip.decompress((world/file).read_bytes()))
    # The world settings codec omits the default scale (two).
    if scale.get(('data','scale'),(0,0,0,2))[3] != expected_scale or not scale['data','explicit_scale'][3]:
        raise ValueError(f'Expected an explicit scale of {expected_scale}')
    shutil.copy2(world/file, target/file)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('instance', type=Path)
    parser.add_argument('template', type=Path)
    parser.add_argument('metadata', type=Path)
    parser.add_argument('runs',nargs='+')
    parser.add_argument('--regional',action='store_true',help='Use the scale-two regional river controls')
    args=parser.parse_args()
    seed,scale=(REGIONAL_SEED,2) if args.regional else (SEED,5)
    for src in (args.template,args.metadata):
        if not any(src.resolve().is_relative_to(p/'build') for p in (ROOT, ROOT.parents[1])):
            raise ValueError('Use only workspace templates')
    out=ROOT/'build/structure-density'
    out.mkdir(parents=True,exist_ok=True)
    if any((out/run).exists() for run in args.runs):
        raise FileExistsError('Choose new unrun fixture names')
    with tempfile.TemporaryDirectory(dir=ROOT/'build',prefix='stage-og-') as tmp:
        stage=Path(tmp)
        stage_world(args.metadata,stage/'world',seed,scale)
        for folder in ('terrain-diffusion-models','defaultconfigs','config'):
            shutil.copytree(args.template/folder,stage/folder,
                            ignore=shutil.ignore_patterns('streamsreflowing*','reflowing*'))
        for f in ('terrain-diffusion-mc.properties','terrain-diffusion-structures.json','terrain_slabs.json',
                  'td-rpg-worldgen/terrain-diffusion-terralith-1.21.1.zip'):
            shutil.copy2(args.instance/'config'/f,stage/'config'/f)
        shutil.copy2(args.template/'eula.txt',stage/'eula.txt')
        props=(args.template/'server.properties').read_text(encoding='latin-1').splitlines()
        settings={'level-seed':str(seed),'server-port':'0','server-ip':'127.0.0.1','max-players':'1'}
        (stage/'server.properties').write_text('\n'.join(
            line.split('=',1)[0]+'='+settings[line.split('=',1)[0]] if line.split('=',1)[0] in settings else line
            for line in props)+'\n',encoding='latin-1')
        manifest=json.loads((args.template/'input-manifest.json').read_bytes())
        expected={Path(k).name for k in manifest['sha256'] if k.startswith('mods/')
                  and 'streamsreflowing' not in k.lower() and not k.startswith('mods/relics-')}
        # Keep dedicated-server-compatible mods, updated relics, gameplay and worldgen additions.
        extras=('realmrpg_skeletons-', 'rpg-terrain-', 'relics-', 'desert_ruins-',
                'explore_ruins_aether-', 'giant_ruined_portals-', 'Remnantia-', 'reliquified_lenders_cataclysm-',
                'reliquified-lenders-cataclysm-new-relics-fix-', 'villager-food-')
        actual={f.name:f for f in (args.instance/'mods').glob('*.jar')}
        if not expected.issubset(actual):
            raise ValueError(expected-set(actual))
        selected={f for f in expected if not f.startswith('IMBlocker-')}|{f for f in actual if f.startswith(extras)}
        (stage/'mods').mkdir()
        for name in sorted(selected):
            shutil.copy2(actual[name],stage/'mods'/name)
            if sha256(actual[name]) != sha256(stage/'mods'/name):
                raise ValueError(name)
        print('Dedicated server JARs', len(selected))
        reference=None
        for run in args.runs:
            dest=out/run
            print(prepare(stage,dest,center='0,0',radius=1), flush=True)
            m=json.loads((dest/'input-manifest.json').read_bytes())
            if reference and m['sha256']!=reference:
                raise ValueError('A/B inputs differ')
            reference=m['sha256']
            (dest/'orogeny-inputs.json').write_text(json.dumps(dict(
                seed=seed,scale=scale,mods=len(selected),omitted=sorted(set(actual)-selected),
                template=str(args.template),metadata=str(args.metadata),cache=m['cacheMode']),indent=2))


if __name__=='__main__':
    main()
