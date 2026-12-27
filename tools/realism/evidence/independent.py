"""Verify the independent biome source in closed game saves and compare shaped terrain inputs."""
from __future__ import annotations

import argparse
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import struct
import sys
import zlib

ROOT = Path(__file__).resolve().parents[3]
sys.path[:0] = [str(ROOT), str(ROOT / 'tools')]
from biome_review.presets import verify_underground
from chunk_profile import independent
from tools.ecology.compare_saved_vegetation import WorldReader, nbt_fields, packed_values
from tools.realism.evidence.lake_extent import HEADER, SIDE, closed, digest, require
from tools.realism.evidence.scan import tops, window


def read(path):
    return json.loads(path.read_bytes())


def compare_inputs(previous, current):
    a, b = [read(folder / 'input-manifest.json') for folder in (previous, current)]
    for key in ('versions', 'seed', 'scale', 'source_files', 'source_world_metadata_sha256',
                'streams_ablation', 'decoder_precision', 'input_overrides', 'shaders_disabled_for_diagnostic'):
        require(a[key] == b[key], 'Unmatched input: ' + key)
    rivers = b['td_surface_rivers'].copy()
    standalone = rivers.pop('independent_biomes')
    removed, companion = standalone['removed'], standalone['companion']
    require(rivers == a['td_surface_rivers'] and rivers['initial_river_cache'] == 'empty',
            'Unmatched surface river generation')
    td = 'mods/' + b['terrain_diffusion_artifact']['source_filename']
    changed = {k for k in a['files'].keys() | b['files'].keys() if a['files'].get(k) != b['files'].get(k)}
    require(changed == set(removed) | {td, companion['file']} and independent.ZIP in removed and len(removed) == 2
            and a['files'][companion['file']] == companion['original']
            and b['files'][companion['file']] == companion['staged']
            and all(k not in b['files'] and a['files'][k] == v for k, v in removed.items())
            and a['active_mod_jars'] == b['active_mod_jars'] + 1, 'Unexpected changes in staged files')
    checks = []
    for folder in (previous, current):
        data = read(folder / 'launch-result.json')
        require(data['source_world_metadata_unchanged'] is True, 'Source world changed')
        report = data['receipt']['biomeVisualReview']
        checks.append(report)
    left, right = checks
    plans = [read(folder / 'biome-visual-review-plan.json') for folder in (previous, current)]
    selection = {s['id'] for s in plans[1]['explicitSites']}
    for k in ('windows', 'explicitSites'):
        require([row for row in plans[0][k] if row['id'] in selection] == plans[1][k], 'Changed camera sites')
    for k in ('seed', 'scale', 'previewProfile', 'panoramaRadius'):
        require(plans[0][k] == plans[1][k], 'Different camera plans: ' + k)
    poses = lambda r: [(s['id'], s['x'], s['z'], [(i['view'], i['camera']) for i in s['images']])
                       for s in r['sites'] if s['id'] in selection]
    require(poses(left) == poses(right) and left['captureLighting'] == right['captureLighting'],
            'The saved cameras or lighting differ')
    verify_underground(plans[1], right)
    return dict(changed=sorted(changed), mods=b['active_mod_jars'], unchangedMods=b['active_mod_jars'] - 2,
                sites=len(right['sites']), lighting=right['captureLighting']), right, plans[1]


def tiles(world):
    root = world / 'data/terrain_diffusion_surface_rivers'
    files = {tuple(map(int, p.parent.name.split('_'))): p for p in root.glob('*/*/input.bin.gz')}
    return HEADER.unpack(gzip.decompress((root / 'infinite.bin.gz').read_bytes())), files


def compare_heights(previous, current, sites, seed):
    a, old = tiles(previous)
    b, new = tiles(current)
    require(a == b and a[:4] == (0x54445349, 10, int(seed), 1) and a[6:8] == (3, SIDE),
            'Incompatible terrain markers')
    common = new.keys() & old.keys()
    needed = {(x * 16 // SIDE, z * 16 // SIDE) for s in sites for x, z in window(s, 4)}
    require(needed <= common, 'Missing input at a camera site')
    size = 2 * SIDE ** 2
    trace, changed, runoff = hashlib.sha256(), 0, 0
    for key in sorted(common):
        left, right = (gzip.decompress(group[key].read_bytes()) for group in (old, new))
        require(len(left) == len(right) == HEADER.size + size + 4 * (SIDE // 32) ** 2
                and HEADER.unpack_from(left) == HEADER.unpack_from(right) == a[:-2] + key,
                f'Invalid terrain tile at {key}')
        trace.update(left)
        trace.update(right)
        before, after = (v[HEADER.size:HEADER.size + size] for v in (left, right))
        if before != after:
            changed += sum(i != j for i, j in zip(struct.iter_unpack('>h', before), struct.iter_unpack('>h', after)))
        runoff += left[HEADER.size + size:] != right[HEADER.size + size:]
    return dict(matchedTiles=len(common), oldOnly=len(old) - len(common), newOnly=len(new) - len(common),
                columns=SIDE ** 2 * len(common), changedHeight=changed, changedRunoffTiles=runoff,
                inputPairSha256=trace.hexdigest())


def count_cells(raw, fields, counts):
    palettes = {}
    for key, value in fields.items():
        if len(key) == 5 and key[0] == 'sections' and key[2:4] == ('biomes', 'palette'):
            palettes.setdefault(key[:2], {})[int(key[-1])] = value[3]
    require(palettes, 'Missing biome palettes in FULL chunk')
    for prefix, palette in palettes.items():
        require(set(palette) == set(range(len(palette))), 'Incomplete palette')
        field = fields.get(prefix + ('biomes', 'data'))
        indices = packed_values(raw, field, len(palette), 64, 1)
        for i, n in Counter(indices).items():
            counts[palette[i]] += n
    return len(palettes)


def census(world):
    """Count actual quart indices in FULL chunks. Ignore unfinished outer rings."""
    counts, regions = Counter(), {}
    total = sections = empty_files = 0
    for path in sorted((world / 'region').glob('r.*.*.mca')):
        rx, rz = (int(n) for n in path.name.split('.')[1:3])
        data = path.read_bytes()
        regions[path.name] = digest(data)
        if not data:
            # A read-only lookup can leave a zero-byte region with no allocated chunks.
            empty_files += 1
            continue
        require(len(data) >= 8192, f'Truncated region header: {path.name}')
        for index, (allocation,) in enumerate(struct.iter_unpack('>I', data[:4096])):
            if not allocation:
                continue
            start, capacity = (allocation >> 8) << 12, (allocation & 255) << 12
            require(8192 <= start and start + capacity <= len(data) and capacity > 0, 'Bad region offset')
            size, kind = struct.unpack_from('>IB', data, start)
            require(1 < size <= capacity - 4 and kind in (1, 2, 3), 'Unsupported chunk compression')
            payload = data[start + 5:start + 4 + size]
            raw = (gzip.decompress(payload) if kind == 1 else zlib.decompress(payload) if kind == 2 else payload)
            if b'minecraft:full' not in raw:
                continue
            fields = nbt_fields(raw)
            if fields[('Status',)][3] != 'minecraft:full':
                continue
            require((fields[('xPos',)][3], fields[('zPos',)][3]) == (rx * 32 + index % 32, rz * 32 + index // 32),
                    'Unexpected FULL chunk coordinates')
            sections += count_cells(raw, fields, counts)
            total += 1
    require(total and sum(counts.values()) == sections * 64, 'Invalid quart-cell count')
    require(all(digest((world / 'region' / name).read_bytes()) == value for name, value in regions.items()),
            'Region files changed during the census')
    return dict(fullChunks=total, cells=sum(counts.values()), counts=counts,
                emptyRegionFiles=empty_files, regionDigests=regions)


def forest_transitions(previous, current, sites):
    """Follow the former external forests column-for-column, using the final natural surface height."""
    readers = (WorldReader(previous), WorldReader(current))
    replacement = {}
    for site in sites:
        if site['id'] not in ('winter', 'basin'):
            continue
        trees = [Counter(), Counter()]
        moved = {}
        for x, z in sorted(window(site, 4)):
            chunks = [reader.chunk(x, z) for reader in readers]
            require(all(chunks), f'Unfinished comparison chunk at {x},{z}')
            surfaces = [tops(chunk) for chunk in chunks]
            for column, (y, _) in surfaces[0].items():
                dx, dz = column % 16, column // 16
                old = chunks[0].biome(dx, y, dz)
                if old not in ('terralith:wintry_forest', 'terralith:cloud_forest'):
                    continue
                target = surfaces[1].get(column)
                new = chunks[1].biome(dx, target[0], dz) if target else 'unknown'
                moved.setdefault(old, Counter())[new] += 1
            for chunk, count in zip(chunks, trees):
                for section in chunk.sections.values():
                    material = {i: k for i, k in enumerate(section.blocks)
                                if k.endswith(('_log', '_leaves', '_wood')) or k in (
                                    'minecraft:fern', 'minecraft:moss_carpet', 'minecraft:podzol',
                                    'minecraft:coarse_dirt', 'minecraft:large_fern')}
                    if material:
                        for idx, amount in Counter(section.block_values).items():
                            if idx in material:
                                count[material[idx]] += amount
            for reader in readers:
                reader.chunks.clear()
        replacement[site['id']] = dict(formerForest=moved, beforeBlocks=trees[0], afterBlocks=trees[1])
    require(all(reader.unchanged() for reader in readers), 'Regions changed during the comparison')
    return replacement


def check_caves(world, rows):
    reader = WorldReader(world)
    for row in rows:
        x, y, z = (row[k] for k in 'xyz')
        chunk = reader.chunk(x // 16, z // 16)
        require(chunk is not None and chunk.biome(x % 16, y, z % 16) == row['biome']
                and chunk.block(x % 16, y, z % 16) == row['block'], f'Underground site changed on disk: {row}')
    return rows


def inspect(previous, current):
    previous, current = previous.resolve(), current.resolve()
    old_world, before = closed(previous)
    world, after = closed(current)
    inputs, review, plan = compare_inputs(previous, current)
    raw = gzip.decompress((world / 'level.dat').read_bytes())
    saved = independent.verify_level(raw, nbt_fields(raw))
    audit = review['independentBiomes']
    caves = check_caves(world, audit['undergroundSites'])
    heights = compare_heights(old_world, world, plan['explicitSites'], after['seed'])
    population = census(world)
    forests = forest_transitions(old_world, world, plan['explicitSites'])
    population['outsidePalette'] = {k: v for k, v in population['counts'].items() if k not in audit['declared']}
    require(before == closed(previous)[1] and after == closed(current)[1], 'Runs changed during measurement')
    return dict(schema=1, previous=before, current=after, inputs=inputs, saved=saved, biomeSource=audit['source'],
                palette=audit['declared'], caves=caves, terrain=heights, census=population, forests=forests)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('previous', type=Path)
    parser.add_argument('current', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    require(not args.output.exists() and not any(args.output.resolve().is_relative_to(p.resolve())
            for p in (args.previous, args.current)), 'Choose unused output outside both captures')
    result = inspect(args.previous, args.current)
    with args.output.open('x', encoding='utf-8') as out:
        json.dump(result, out, ensure_ascii=False, indent=2, sort_keys=True)
        out.write('\n')
    summary = result['census']
    print('FULL chunks', summary['fullChunks'], 'quart cells', summary['cells'],
          'outside', summary['outsidePalette'], 'terrain', result['terrain'])
    require(not summary['outsidePalette'] and not result['terrain']['changedHeight']
            and not result['terrain']['changedRunoffTiles'], 'Investigate changed terrain or external biomes')


if __name__ == '__main__':
    main()
