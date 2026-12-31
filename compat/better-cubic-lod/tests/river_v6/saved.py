"""Read saved BCL4 surface blocks and BCLC water-current columns after the game exits."""

from collections import Counter
from pathlib import Path
from runpy import run_path
import gzip
import math
import sys

HERE = Path(__file__).resolve().parent
WORKSPACE = next(parent for parent in HERE.parents if (parent / 'compat/better-cubic-lod/tests/storage/inspect_packed.py').is_file())
sys.path.insert(0, str(WORKSPACE / 'compat/better-cubic-lod/tests/storage'))
import inspect_packed as cubes
import packed_columns as columns

NbtReader = run_path(str(WORKSPACE / 'tools/structure_placement/inspect_template.py'))['NbtReader']
CURRENT = 'terrain_diffusion_surface_currents'
GRASS_BED = {'minecraft:grass_block', 'terrain_slabs:grass_slab'}


def read_nbt(path):
    return NbtReader(gzip.decompress(path.read_bytes())).root()


def signed(value, bits):
    sign = 1 << (bits - 1)
    return (value ^ sign) - sign


def read_currents(world, wanted):
    root = world / 'region'
    files = columns.packed_regions(root)
    if not files:
        raise ValueError('The inspected save has no packed columns')
    coords = {(x // 32, z // 32) for x, z in wanted}
    result = {}
    for path in files:
        if columns.region_coords(path) not in coords:
            continue
        for _, _, group in columns.groups(path):
            for position in wanted & group.keys():
                raw = group[position][1]
                columns.column_status(raw, position)
                saved = NbtReader(raw).root().get(CURRENT, [])
                result[position] = {v >> 48: (signed(v & 65535, 16), signed((v >> 16) & 65535, 16),
                                             signed((v >> 32) & 255, 8) / 127, signed((v >> 40) & 255, 8) / 127)
                                    for v in saved}
                if len(result[position]) != len(saved):
                    raise ValueError(f'Duplicate saved current position in chunk {position}')
    if wanted - result.keys():
        raise ValueError(f'Missing saved columns: {sorted(wanted - result.keys())}')
    return result


def read_sections(world, wanted):
    root = world / 'cubes'
    marker = (root / 'bcl-packed-v1.marker').read_bytes().strip()
    if marker != b'BCL4:2:4' or any(root.glob('*.pending')) or any(root.glob('*.saving')):
        raise ValueError('Wrong cube marker or unfinished writes')
    version, width = cubes.FORMATS[marker]
    result = {}
    for rx, ry, rz in sorted({(x // 16, y // 16, z // 16) for x, y, z in wanted}):
        path = root / f'r.{rx}.{ry}.{rz}.bcl4'
        for group, _, _ in cubes.groups(path, version, width):
            for (cx, cz), y, raw in group.values():
                key = cx, y, cz
                if key not in wanted:
                    continue
                data = NbtReader(raw).root()
                if data.get('status') != 5 or key in result:
                    raise ValueError(f'Unexpected saved cube status or duplicate cube at {key}')
                result[key] = data
    if wanted - result.keys():
        raise ValueError(f'Missing saved cube sections: {sorted(wanted - result.keys())}')
    return result


def palette(data, index, minimum_bits):
    values = data['palette']
    packed = data.get('data')
    if not packed:
        return values[0]
    bits = max(minimum_bits, (len(values) - 1).bit_length())
    size = 64 // bits
    return values[(packed[index // size] >> ((index % size) * bits)) & ((1 << bits) - 1)]


def block(sections, x, y, z):
    section = sections[x // 16, y // 16, z // 16]
    index = (y % 16) * 256 + (z % 16) * 16 + x % 16
    return palette(section['block_states'], index, 4)


def biome(sections, x, y, z):
    section = sections[x // 16, y // 16, z // 16]
    index = (y % 16 // 4) * 16 + (z % 16 // 4) * 4 + x % 16 // 4
    return palette(section['biomes'], index, 1)


def is_water(state):
    return (state['Name'] in {'minecraft:water', 'minecraft:bubble_column', 'minecraft:kelp', 'minecraft:kelp_plant',
                             'minecraft:seagrass', 'minecraft:tall_seagrass'}
            or state.get('Properties', {}).get('waterlogged') == 'true')


def verify_saved(world, after):
    wet, dry = after['water'], after['land']
    chunk_keys = {(row['x'] // 16, row['z'] // 16) for row in wet + dry}
    section_keys = {(row['x'] // 16, y // 16, row['z'] // 16)
                    for row in wet for y in range(row['bed'], row['top'] + 1)}
    section_keys.update((row['x'] // 16, y // 16, row['z'] // 16) for row in dry
                        for y in (row['y'], row['y'] + 1))
    records = read_currents(world, chunk_keys)
    states = read_sections(world, section_keys)
    stats = {'bed': Counter(), 'depth': Counter(), 'surface': Counter(), 'biome': Counter(),
             'waterColumns': len(wet), 'dryColumns': len(dry), 'missingCurrents': after['missingCurrents']}
    submerged_slabs = {}
    verified_flows = 0
    for row in wet:
        x, z, bed_y, top_y = (row[key] for key in ('x', 'z', 'bed', 'top'))
        saved = records[x // 16, z // 16].get(x % 16 + (z % 16) * 16)
        if saved is None or saved[:2] != (bed_y, top_y) or any(
                not math.isclose(axis, row[name], abs_tol=1e-9) for axis, name in zip(saved[2:], ('flowX', 'flowZ'))):
            raise ValueError(f'Current changed on disk at {x},{z}: {saved}')
        if 'liveFlowX' in row:
            if any(not math.isclose(axis, row[name], abs_tol=1e-9)
                   for axis, name in zip(saved[2:], ('liveFlowX', 'liveFlowZ'))):
                raise ValueError(f'Live surface flow differs from the saved current at {x},{z}: {saved}')
            verified_flows += 1
        bed = block(states, x, bed_y, z)
        top = block(states, x, top_y, z)
        bed_biome = biome(states, x, bed_y, z)
        if 'liveFlowX' in row and (bed['Name'] in GRASS_BED or top['Name'] in GRASS_BED):
            raise ValueError(f'Grass exposed to saved flowing river water at {x},{z}')
        if (bed['Name'] != row['bedBlock'] or top['Name'] != row['surfaceBlock'] or bed_biome != row['bedBiome']
                or any(not is_water(block(states, x, y, z)) for y in range(bed_y + 1, top_y + 1))):
            raise ValueError(f'Saved water or bed differs from the server sample at {x},{z}')
        stats['bed'][bed['Name']] += 1
        stats['depth'][top_y - bed_y] += 1
        stats['biome'][bed_biome] += 1
        stats['surface'][top['Name']] += 1
        if 'underwaterSlabs' in after:
            for y in range(bed_y + 1, top_y):
                state = block(states, x, y, z)
                props = state.get('Properties', {})
                if props.get('type') == 'bottom' and props.get('waterlogged') == 'true':
                    if state['Name'] in GRASS_BED:
                        raise ValueError(f'Saved submerged grass slab at {x},{y},{z}')
                    submerged_slabs[x, y, z] = (state['Name'], top_y, props.get('generated') == 'true')
    for row in dry:
        x, y, z = (row[key] for key in ('x', 'y', 'z'))
        if (block(states, x, y, z)['Name'] != row['block'] or is_water(block(states, x, y + 1, z))
                or (x % 16 + (z % 16) * 16) in records[x // 16, z // 16]):
            raise ValueError(f'Dry control changed on disk at {x},{y},{z}')
    if 'underwaterSlabs' in after:
        live_slabs = {(s['x'], s['y'], s['z']): (s['block'], s['waterY'], s['generated'])
                      for s in after['underwaterSlabs'] if s['source'] and s['y'] < s['waterY']}
        if len(live_slabs) != len(after['underwaterSlabs']) or live_slabs != submerged_slabs:
            raise ValueError('Saved submerged slabs differ from the live source-water slabs')
        for slab in after['underwaterSlabs']:
            x, z = slab['x'], slab['z']
            saved = records[x // 16, z // 16].get(x % 16 + (z % 16) * 16)
            if saved is None or any(not math.isclose(axis, slab[name], abs_tol=1e-9)
                                    for axis, name in zip(saved[2:], ('liveFlowX', 'liveFlowZ'))):
                raise ValueError(f'Live slab flow differs from the saved current at {x},{slab["y"]},{z}: {saved}')
        stats['underwaterSlabs'] = Counter(name for name, _, _ in submerged_slabs.values())
        stats['matchingLiveSlabFlows'] = len(live_slabs)
    if verified_flows:
        stats['matchingLiveSurfaceFlows'] = verified_flows
        stats['exposedGrassBedBlocks'] = 0
    return stats
