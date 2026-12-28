"""Compare a new river window to a completed profile-6 survey, without loading a model."""
import argparse
import json
from pathlib import Path

import numpy as np

from tools.realism.preview.profile_blocks import SavedWorld, read_chunk, _extract, _kind
from tools.realism.sim.fresh import digest, frame_digest
from tools.realism.sim.native.run import SIZES
from tools.realism.sim.viewer import decode
from tools.realism.sim.water.run import _reference, _saved_water, require


def _default_frame(data):
    """Verify the same canonical frame as fresh.snapshot, independent of palette order."""
    scene, cols, settings = data['scenes']['seed'], data['columns'], data['settings']
    n = scene['size']
    require(data['schema'] == 1 and data['profile'] == 6 and data['scale'] == 1 and settings['rivers']
            and n in SIZES and settings['size'] == n and scene['y0'] == -64
            and (scene['x0'], scene['z0']) == tuple((settings[axis] - n//2)//16*16 for axis in ('x', 'z')),
            '기본 화면의 설정이나 좌표가 다릅니다.')
    require(all(len(cols[k]) == n*n for k in ('water', 'ground', 'riverGround', 'bed', 'waterKind'))
            and len(scene['biomeIds']) == n*n and digest([cols, scene['biomeIds']]) == data['terrainSha256'],
            '저장한 지표 자료가 변경되었거나 빠졌습니다.')
    palette = data['blocks']
    require(0 < len(palette) <= 65536 and palette[0][0] == 'minecraft:air', '블록 목록이 잘못되었습니다.')
    frame = decode(scene, 1, np.arange(len(palette), dtype=np.uint16))
    require(frame_digest(frame, palette) == data['blocksSha256'], '기본 화면의 블록이 변경되었습니다.')
    return frame


def _final_scene(data, world):
    """Measure only complete saved chunks and only the default rendered frame."""
    frame = _default_frame(data)
    scene, cols = data['scenes']['seed'], data['columns']
    x0, z0, n, low = (scene[k] for k in ('x0', 'z0', 'size', 'y0'))
    ground, water = cols['ground'], cols['water']
    names = [name for name, _ in data['blocks']]
    labels = ('leaves', 'logs', 'plants')
    codes = {kind: i + 1 for i, kind in enumerate(labels)}
    kinds = np.array([codes.get(_kind(name), 0) for name in names], dtype=np.uint8)
    require(all(type(y) is int and low <= y <= scene['y1']
                and (w is None or type(w) is int and y < w <= scene['y1'])
                for y, w in zip(ground, water, strict=True)), '지표 또는 수면이 화면 범위와 다릅니다.')
    reader = SavedWorld(world)
    chunks = dict(requested=(n//16)**2, checked=0, missing=[], unfinished=[])
    surface = dict(total=0, heightDifferent=0, materialDifferent=0, different=0)
    pools = dict(total=0, different=0, savedOnly=0)
    vegetation = {k: dict(saved=0, predicted=0, common=0) for k in labels}
    vegetation_blocks = {k: dict(saved=0, predicted=0, samePosition=0, common=0) for k in labels}
    levels = np.arange(low, scene['y1'] + 1)[:, None]
    for cz in range(z0//16, (z0+n)//16):
        for cx in range(x0//16, (x0+n)//16):
            # The Anvil reader distinguishes an empty slot from a broken allocation.
            if not reader._chunk(cx, cz):
                if (cx, cz) in reader.missing_chunks:
                    chunks['missing'].append([cx, cz])
                else:
                    status = reader.non_full_chunks.get((cx, cz))
                    require(status, f'저장한 청크의 상태를 확인할 수 없습니다. {cx}, {cz}')
                    chunks['unfinished'].append([cx, cz, status])
                continue
            chunk = read_chunk(reader, cx, cz)
            palette = {}
            live = _extract({(cx, cz): chunk}, cx*16, cz*16, 16, palette)
            materials = list(palette)
            chunks['checked'] += 1
            start = cx*16 - x0 + (cz*16 - z0)*n
            indices = [start + local%16 + local//16*n for local in range(256)]
            pools['savedOnly'] += sum(water[indices[j]] is None for j in live['water'][::3])
            for local, i in enumerate(indices):
                y, w = ground[i], water[i]
                dy = y != live['ground'][local]
                dm = names[frame[y-low, i]] != materials[live['material'][local]]
                surface['total'] += 1
                surface['heightDifferent'] += dy
                surface['materialDifferent'] += dm
                surface['different'] += dy or dm
                if w is None:
                    continue
                require(all(level >> 4 in chunk.sections for level in range(y+1, w+2)),
                        f'저장된 물기둥의 높이 자료가 불완전합니다. {cx}, {cz}')
                pools['total'] += 1
                # The top of the serialized scene is trimmed to its highest occupied block.
                for level in range(y+1, w+2):
                    saved = chunk.block(local%16, level, local//16)
                    predicted = names[frame[level-low, i]] if level <= scene['y1'] else 'minecraft:air'
                    expected_water = level <= w
                    if (dy or (saved == 'minecraft:water') != expected_water
                            or (predicted == 'minecraft:water') != expected_water):
                        pools['different'] += 1
                        break
            # Keep column overlap for old reports. A match in 3D also requires
            # the correct Y and block name. Only compare fully saved chunks.
            cells = frame[:, indices]
            categories = kinds[cells]
            categories[levels <= np.asarray([ground[i] for i in indices])] = 0
            for kind, code in codes.items():
                triples = live[kind]
                saved = {(i, y): materials[b] for i, y, b in zip(
                    triples[::3], triples[1::3], triples[2::3], strict=True)}
                rows, columns = np.nonzero(categories == code)
                predicted = {(int(i), low + int(y)): names[cells[y, i]] for y, i in zip(rows, columns)}
                common = saved.keys() & predicted.keys()
                counts = vegetation_blocks[kind]
                counts['saved'] += len(saved)
                counts['predicted'] += len(predicted)
                counts['samePosition'] += len(common)
                counts['common'] += sum(saved[v] == predicted[v] for v in common)
                actual_xz = {i for i, _ in saved}
                preview_xz = {i for i, _ in predicted}
                vegetation[kind]['saved'] += len(actual_xz)
                vegetation[kind]['predicted'] += len(preview_xz)
                vegetation[kind]['common'] += len(actual_xz & preview_xz)
    require(reader.stable(), '대조하는 동안 저장 월드가 변경되었습니다.')
    surface['missing'] = n*n - surface['total']
    pools['missing'] = sum(w is not None for w in water) - pools['total']
    coverage = 'unavailable' if not chunks['checked'] else 'partial' if surface['missing'] else 'complete'
    return dict(coverage=coverage, chunks=chunks, surface=surface, water=pools,
                vegetation=vegetation, vegetationBlocks=vegetation_blocks)


def compare(field, run):
    snapshot = field if field.get('mode') == 'seed' else None
    if field.get('mode') == 'seed':
        scene = field['scenes']['seed']
        columns = field['columns']
        require(field['metrics']['terrain'].get('rivers'), '강과 호수를 포함해 생성한 결과가 필요합니다.')
        field = dict(seed=int(field['seed']), x0=scene['x0'], z0=scene['z0'], size=field['settings']['size'],
                     metrics=field['metrics']['terrain'], ground=columns['riverGround'], water=columns['water'],
                     waterKind=columns['waterKind'], bed=columns['bed'])
    metrics = field['metrics']
    require(metrics.get('rivers'), '강과 호수를 포함해 생성한 결과가 필요합니다.')
    report, saved, tiles = _reference(run)
    require((field['seed'], metrics['scale'], metrics['naturalProfile'], metrics['riverVersion']) ==
            (saved['seed'], saved['scale'], saved['naturalProfile'], saved['version']),
            '시드·배율·설정·강 버전이 일치하는 자료가 필요합니다.')
    inputs = json.loads((run / 'input-manifest.json').read_bytes())['sha256']
    models = metrics['modelSha256']
    require(models and all(inputs.get('terrain-diffusion-models/' + name) == sha
                           for name, sha in models.items()), '저장 월드와 모델이 다릅니다.')
    generated = metrics['riverInputSha256']
    require(generated and len(generated) == metrics['river']['tilesGenerated'], '지형 입력 기록이 빠졌습니다.')
    actual = {tuple(map(int, k.split('_'))): value for k, value in generated.items()}
    missing = sorted(actual.keys() - tiles.keys())
    different = sorted(k for k in actual.keys() & tiles.keys() if actual[k] != tiles[k])
    x, z, n = field['x0'], field['z0'], field['size']
    centers = {'window': (x + n // 2, z + n // 2)}
    water = _saved_water(run / 'world', centers, n, {'window': field})['window']
    positions = {(x + i % n, z + i // n): i for i in range(n * n)}
    expected = {(p['x'], p['z']): (p['bed'], p['water']) for p in saved['samples']
                if (p['x'], p['z']) in positions}
    predicted = {pos: (field['ground'][i], field['water'][i]) for pos, i in positions.items()
                 if field['waterKind'][i] == 'river' and [pos[0] >> 4, pos[1] >> 4] in saved['sites']}
    union = expected.keys() | predicted.keys()
    mismatches = sorted(pos for pos in union if expected.get(pos) != predicted.get(pos))
    result = dict(seed=str(field['seed']), x0=x, z0=z, size=n, sourceSha256=metrics['sourceSha256'],
                freshReceiptSha256=report['freshReceiptSha256'], matchedModels=len(models),
                tiles=dict(total=len(actual), missing=missing, different=different),
                riverMarkers=dict(total=len(union), different=mismatches), savedWaterColumns=water,
                waterKinds=metrics['waterKinds'])
    if snapshot is not None:
        result['finalScene'] = _final_scene(snapshot, run / 'world')
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('field', type=Path)
    parser.add_argument('--run', type=Path, default=Path('build/structure-density/p6-final-6a'))
    options = parser.parse_args()
    print(json.dumps(compare(json.loads(options.field.read_bytes()), options.run), indent=2, ensure_ascii=False))
