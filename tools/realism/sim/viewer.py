"""Self-contained scene export and an optional comparison with a previous offline run."""
import base64
import json
from pathlib import Path

import numpy as np

from tools.realism.atlas.voxels import encode
from tools.realism.preview.blocks import require
from tools.realism.sim.native.run import SIZES

HERE = Path(__file__).resolve().parent
ATLAS = HERE.parent / 'atlas'


def decode(scene, frame, ids):
    size, depth = scene['size'], scene['y1'] - scene['y0'] + 1
    require(type(size) is int and 0 < size <= max(SIZES) and type(depth) is int and 0 < depth <= 464,
            '이전 모의 결과의 범위가 잘못되었습니다.')
    count = depth * size**2
    runs = np.frombuffer(base64.b64decode(scene['data'][frame], validate=True), dtype='<u2').reshape(-1, 2)
    require(runs[:, 1].sum() == count and (runs[:, 1] > 0).all()
            and runs[:, 0].max() < len(ids), '이전 모의 결과의 블록 수가 맞지 않습니다.')
    return np.repeat(ids[runs[:, 0]], runs[:, 1]).reshape(-1, scene['size']**2)


def add_previous(data, prev, palette):
    for key in ('schema', 'seed', 'profile', 'scale', 'manifest', 'reference'):
        require(prev[key] == data[key], f'이전 실험의 기준이 다릅니다. {key}')
    ids = np.array([palette.code(*block) for block in prev['blocks']], dtype=np.uint16)
    require(ids[0] == 0, '이전 실험의 공기 번호가 다릅니다.')
    current_ids = np.arange(len(palette.blocks), dtype=np.uint16)
    data['previous'] = dict(settings=prev['settings'], source=prev['source'])
    for name, group in data.get('groups', {}).items():
        require(name in prev['groups'], f'이전 실험에 {name} 자료가 없습니다.')
        other = prev['groups'][name]
        if name == 'terrain':
            require(group['inputs'] == other['inputs'], '저장해 둔 지형 입력이 다릅니다.')
        for key in ('terrainSha256', 'climateSha256', 'regionSha256'):
            require(group['metrics'].get(key) == other['metrics'].get(key), '실험의 기준 자료가 다릅니다.')
    for key, scene in data['scenes'].items():
        old = prev['scenes'].get(key)
        require(old and all(old[k] == scene[k] for k in ('group', 'size', 'x0', 'z0')),
                f'이전 실험에 같은 좌표와 크기의 장면이 없습니다. {key}')
        lo, hi = min(scene['y0'], old['y0']), max(scene['y1'], old['y1'])
        require(hi - lo < 464, '이전 실험의 높이 범위가 다릅니다.')

        def aligned(s, frame, table):
            return np.pad(decode(s, frame, table), ((s['y0']-lo, hi-s['y1']), (0, 0)))

        # Align changing min/max heights. Below the cropped height field the
        # schematic ground continues, unlike real saved block samples.
        frames = [aligned(scene, i, current_ids) for i in range(len(scene['data']))]
        prior = aligned(old, 1, ids)
        if scene['group'] in ('terrain', 'water'):
            fill = palette.code('sim:ground')
            for frame in frames[:2]:
                frame[:scene['y0']-lo] = fill
            prior[:old['y0']-lo] = fill
        scene['changed'] = int(np.count_nonzero(prior != frames[1]))
        if 'biomeIds' in scene:
            scene['priorBiomes'] = [scene['biomeNames'].index(old['biomeNames'][i]) for i in old['biomeIds']]
        scene['data'] = [encode(frame) for frame in frames + [prior]]
        scene['labels'].append('이전 실험')
        scene['floors'].append(old['floors'][1])
        if scene['cut'] == scene['y1']:
            scene['cut'] = hi
        scene.update(y0=lo, y1=hi)


def renderer(seed=False):
    # Both viewers share palette and controls. Large seed windows have their own
    # slice decoder and renderer, so only the replay needs to adapt the atlas draw loop.
    src = (ATLAS / 'atlas.js').read_text(encoding='utf-8')

    def section(start, end):
        i = src.index(start)
        return src[i:src.index(end, i)]

    common = (section("'use strict';", 'const label=[') + section('const press=', 'const title=')
              + section('function button(', 'function menu()') + (HERE / 'view.js').read_text(encoding='utf-8'))
    if seed:
        return (common + (HERE / 'seed.js').read_text(encoding='utf-8')
                + (HERE / 'seed_draw.js').read_text(encoding='utf-8') + '\ninit();')
    draw = section('function schedule()', 'const initial=Number(')
    for old, new in (
        ('const shade=t.shades;', 'const shade=highlight(i,t);'),
        ("'설정 5 '+m[0].label+'　/　설정 6 '+m[1].label", "m[0].label+' → '+m[1].label"),
        ('const m=volumes.map(a=>palette[a[i]]);', 'const m=[volumes[base],volumes[candidate]].map(a=>palette[a[i]]);'),
        ("$('hint').title=m.map", "showBiome(i); $('hint').title=m.map"),
        ('1-ver', 'ver===base?candidate:base'),
        ("$('v5').onclick=()=>setVersion(0);", ''),
        ("$('v6').onclick=()=>setVersion(1);", ''),
        ('(s.cave?10:19)', 'Math.max(12,s.y1-s.y0)'),
    ):
        require(draw.count(old) == 1, f'3D 뷰어 연결 부분을 확인하세요. {old}')
        draw = draw.replace(old, new)
    return common + draw + '\ninit();'


def page(data, *, live=False, payload=None, generation=0):
    template = (HERE / 'view.html').read_text(encoding='utf-8')
    payload = payload or json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(',', ':'))
    style = (ATLAS / 'atlas.css').read_text(encoding='utf-8')
    seed = live or data.get('mode') == 'seed'
    script = renderer(seed) if data else ''
    panel = ''
    if seed:
        style += (HERE / 'seed.css').read_text(encoding='utf-8')
        panel = (HERE / 'seed.html').read_text(encoding='utf-8')
        template = template.replace('지형 실험실', '새 시드 실험실' if live else '시드 생성 결과')
    if live:
        script += '\n' + (HERE / 'studio.js').read_text(encoding='utf-8')
    mode = ('seed' if seed else 'replay') + (' live' if live else '') + ('' if data else ' empty')
    return (template.replace('/*STYLE*/', style).replace('/*SCRIPT*/', script)
            .replace('<!--PANEL-->', panel).replace('/*MODE*/', mode).replace('/*GENERATION*/', str(generation))
            .replace('/*DATA*/', payload.replace('<', r'\u003c')))


def export(data, out):
    out.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(',', ':'))
    html = page(data, payload=payload)
    (out / 'result.json').write_text(payload, encoding='utf-8')
    (out / 'index.html').write_text(html, encoding='utf-8')
