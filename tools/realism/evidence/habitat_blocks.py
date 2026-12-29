"""Compare matching FULL chunks saved by two closed independent profile 6 runs.

python -X utf8 -B tools/realism/evidence/habitat_blocks.py BASELINE [TRIAL] -o blocks.json

Only the two receipt-verified ticked subsets have both 100-tick checks. Geometry
comes from the final save. Unfinished neighbouring chunks never supply a block.
"""
from __future__ import annotations

import argparse
from array import array
from collections import Counter, defaultdict
from dataclasses import dataclass
import json
from pathlib import Path
import sys

import numpy as np

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.realism.atlas.voxels import nearest, Palette, NAMES, FIRST_CAVE
from tools.realism.atlas.evidence import read_run, check_pair, stable
from tools.realism.biome_census import chunks, source_fingerprint, SavedWorld, tops, require
from tools.realism.evidence.scan import AIR, WET, ICE, MINERALS, terrain

HORIZONTAL = ((1, 0), (0, 1), (-1, 0), (0, -1))
SIDES = tuple((dx, 0, dz) for dx, dz in HORIZONTAL) + ((0, 1, 0), (0, -1, 0))
SEA = {'ocean', 'warm_ocean', 'cold_ocean', 'lukewarm_ocean', 'frozen_ocean'}
SOIL = {'desert', 'steppe', 'dry_grassland', 'beach', 'reed_marsh', 'freshwater_swamp'}


def short(name):
    return name.split(':')[-1].split('/')[-1]


@dataclass(frozen=True, slots=True)
class Cell:
    biome: str
    y: int
    cap: str
    floor: int
    bed: str


def longest(edges):
    """Length of a straight run of parallel changing contacts, in blocks."""
    best = 0
    for x, z, u, v in edges:
        if (x - v, z - u, u, v) in edges:
            continue
        n = 1
        while (x + n*v, z + n*u, u, v) in edges:
            n += 1
        best = max(n, best)
    return best


def contact_span(edges):
    """Longest axis span of a connected contour, including turns.

    Each contact is the shared side of two columns in the horizontal plane.
    Do not join through a four-way checkerboard corner with ambiguous ownership.
    """
    neighbours = defaultdict(list)
    for x, z, u, v in edges:
        a, b = (x+u, z+v), (x+1, z+1)
        neighbours[a].append(b)
        neighbours[b].append(a)
    seen = set()
    longest_span = 0
    for first in neighbours:
        if first in seen or len(neighbours[first]) == 4:
            continue
        low_x = high_x = first[0]
        low_z = high_z = first[1]
        pending = [first]
        while pending:
            p = pending.pop()
            if p in seen:
                continue
            seen.add(p)
            for x, z in neighbours[p]:
                low_x, high_x = min(low_x, x), max(high_x, x)
                low_z, high_z = min(low_z, z), max(high_z, z)
                if len(neighbours[x, z]) != 4:
                    pending.append((x, z))
        longest_span = max(longest_span, high_x-low_x, high_z-low_z)
    return longest_span


def surface(cells):
    edges, shelf, soil, singles = (defaultdict(Counter) for _ in range(4))
    changes = defaultdict(set)
    for (x, z), a in cells.items():
        if a.biome in SOIL and a.y == a.floor:
            soil[a.biome][a.bed] += 1
            ring = [cells.get((x+u, z+v)) for u, v in HORIZONTAL]
            if all(t and t.floor == a.y == t.y for t in ring):
                singles[a.biome]['checked'] += 1
                singles[a.biome]['isolated'] += all(t.bed != a.bed for t in ring)
        for u, v in HORIZONTAL[:2]:
            b = cells.get((x+u, z+v))
            if not b:
                continue
            if (a.biome == b.biome and a.biome in SEA and a.y == b.y == 62
                    and a.cap in WET and b.cap in WET and abs(a.floor-b.floor) == 1
                    and 55 <= min(a.floor, b.floor) and max(a.floor, b.floor) <= 60):
                depth = 62 - max(a.floor, b.floor)
                key = f'{a.biome}/{depth}-{depth+1}'
                shelf[key]['pairs'] += 1
                if a.bed != b.bed:
                    shelf[key]['changes'] += 1
                    changes[key].add((x, z, u, v))
            if a.biome == b.biome or a.floor != a.y or b.floor != b.y or a.y != b.y:
                continue
            l, r = cells.get((x-u, z-v)), cells.get((x+2*u, z+2*v))
            if not (l and r and l.biome == a.biome and r.biome == b.biome
                    and l.floor == l.y == a.y == r.floor == r.y):
                continue
            key = '|'.join(sorted((a.biome, b.biome)))
            edges[key]['pairs'] += 1
            edges[key]['insidePairs'] += 2
            edges[key]['insideChanges'] += int(l.bed != a.bed) + int(b.bed != r.bed)
            if a.bed != b.bed:
                edges[key]['changes'] += 1
                changes[key].add((x, z, u, v))
    for table in (edges, shelf):
        for key, row in table.items():
            row['longestStraight'] = longest(changes[key])
            row['maxContactSpan'] = contact_span(changes[key])
            row.setdefault('changes', 0)
    return dict(soils=soil, fourNeighbours=singles, dryEdges=edges, shelf=shelf)


class Volume:
    """The palette stores block and shape once. The saved quart owns cave labels."""

    def __init__(self, reader, info):
        self.palette = Palette()
        self.low, self.height = info['minY'], info['height']
        self.volumes, self.quarts, self.surfaces = {}, {}, {}
        for key, chunk in chunks(reader):
            if chunk is None:
                continue
            blocks, quart = self.palette.decode(chunk, self.low, self.height)
            self.volumes[key], self.quarts[key] = blocks, quart
            cx, cz = key
            for col, (y, cap) in tops(chunk).items():
                x, z = col % 16, col // 16
                bed, floor = cap, y
                while floor > self.low and (bed in WET | ICE or not terrain(bed)):
                    floor -= 1
                    bed = chunk.block(x, floor, z)
                self.surfaces[16*cx+x, 16*cz+z] = (y, cap, floor, bed)
        require(self.volumes and len(self.surfaces) == len(self.volumes)*256, '완성 청크 지표가 비어 있습니다.')
        require(reader.stable(), '검사 중 저장 파일이 바뀌었습니다.')
        coords = np.array([(x, value[0], z) for (x, z), value in self.surfaces.items()], dtype=np.int64)
        selected = nearest(int(info['seed']), *coords.T).T
        self.cells = {}
        for (pos, value), (qx, qy, qz) in zip(self.surfaces.items(), selected, strict=True):
            quart = self.quarts.get((qx//4, qz//4))
            if quart is not None:
                code = quart[min(max(qy-self.low//4, 0), len(quart)-1), qz%4, qx%4]
                self.cells[pos] = Cell(short(NAMES[code][0]), *value)
        del self.surfaces

    def block(self, x, y, z):
        data = self.volumes.get((x//16, z//16))
        if data is None or not self.low <= y < self.low + self.height:
            return None
        return self.palette.blocks[data[y-self.low, z%16, x%16]][0]

    def linked_to_geode(self, common, dark_air):
        """Exclude dark air in the same dry chamber as an amethyst shell.

        Follow face neighbours through other biomes up to Y=8. A partial shell
        beyond a missing chunk remains unknown. Do not label these cells dry
        geological passages merely because they are far from the crystal wall.
        """
        keys = sorted(common)
        offsets = {key: i*self.height*256 for i, key in enumerate(keys)}
        visited = bytearray(len(keys)*self.height*32)
        linked = set()

        def mark(x, y, z):
            base = offsets.get((x//16, z//16))
            if base is None or not self.low <= y <= min(8, self.low+self.height-1):
                return
            i = base + (y-self.low)*256 + z%16*16 + x%16
            if not visited[i//8] & (1 << (i%8)):
                visited[i//8] |= 1 << (i%8)
                queue.append(i)

        for start in dark_air:
            queue = array('I')
            mark(*start)
            has_shell = False
            selected = []
            for i in queue:
                chunk, cell = divmod(i, self.height*256)
                cx, cz = keys[chunk]
                x, y, z = cx*16+cell%16, self.low+cell//256, cz*16+cell//16%16
                if (x, y, z) in dark_air:
                    selected.append((x, y, z))
                for dx, dy, dz in SIDES:
                    p = x+dx, y+dy, z+dz
                    if (p[0]//16, p[2]//16) not in common:
                        continue
                    value = self.block(*p)
                    if value in AIR:
                        mark(*p)
                    elif value in ('minecraft:amethyst_block', 'minecraft:budding_amethyst'):
                        has_shell = True
            if has_shell:
                linked.update(selected)
        return linked

    def caves(self, common):
        names = [k for k, shape in self.palette.blocks]
        air = np.array([k in AIR for k in names])
        water = np.array([k in WET for k in names])
        mineral = np.array([k in MINERALS | ICE or k == 'minecraft:pointed_dripstone' for k in names])
        amethyst = np.array(['amethyst' in name for name in names])
        floors = np.array([self.palette.solid[i] and not shape and name not in ICE
                           for i, (name, shape) in enumerate(self.palette.blocks)])
        openings, faces = defaultdict(Counter), defaultdict(Counter)
        sites, walk, geode, dark_air = [], {}, set(), set()
        for cx, cz in common:
            blocks, q = self.volumes[cx, cz], self.quarts[cx, cz]
            for y, z, x in np.argwhere(amethyst[blocks]):
                geode.add((cx*16+int(x), self.low+int(y), cz*16+int(z)))
            if not np.any(q >= FIRST_CAVE):
                continue
            foot = air[blocks]
            valid = foot[1:-1] & foot[2:] & floors[blocks[:-2]]
            for y, z, x in np.argwhere(valid):
                y, z, x = int(y)+1, int(z), int(x)
                code = q[y//4, z//4, x//4]
                if code >= FIRST_CAVE:
                    walk[cx*16+x, self.low+y, cz*16+z] = short(NAMES[code][0])
            for y, z, x in np.argwhere(mineral[blocks]):
                code = q[y//4, z//4, x//4]
                if code >= FIRST_CAVE:
                    sites.append((cx*16+int(x), self.low+int(y), cz*16+int(z),
                                  short(NAMES[code][0]), names[blocks[y, z, x]]))
            for code in np.unique(q):
                if code < FIRST_CAVE:
                    continue
                mask = (q == code).repeat(4, 0).repeat(4, 1).repeat(4, 2)
                row = openings[short(NAMES[code][0])]
                row['air'] += int(np.count_nonzero(foot & mask))
                row['wet'] += int(np.count_nonzero(water[blocks[mask]]))
                if NAMES[code][0] == 'minecraft:deep_dark':
                    dark_air.update((cx*16+int(x), self.low+int(y), cz*16+int(z))
                                    for y, z, x in np.argwhere(foot & mask))
        # Local exclusion only. No whole connected cave is classified as a geode.
        # A six-block buffer around the observed amethyst shell also discards
        # adjoining passages. Record the excluded count for each biome.
        near = set(geode)
        for _ in range(6):
            near.update((x+dx, y+dy, z+dz) for x, y, z in tuple(near) for dx, dy, dz in SIDES)
        linked = self.linked_to_geode(common, dark_air)
        if dark_air:
            openings['deep_dark']['airLinkedToGeode'] = len(linked)
        near.update(linked)
        for p in near:
            if p in walk:
                openings[walk.pop(p)]['nearAmethystFloors'] += 1
            x, y, z = p
            key = x//16, z//16
            if key not in common or not self.low <= y < self.low + self.height:
                continue
            code = self.quarts[key][(y-self.low)//4, z%16//4, x%16//4]
            if code >= FIRST_CAVE:
                value = self.block(x, y, z)
                row = openings[short(NAMES[code][0])]
                row['nearAmethystAir'] += value in AIR
                row['nearAmethystWet'] += value in WET
        for row in openings.values():
            row['airOutsideBuffer'] = row['air'] - row['nearAmethystAir']
            row['wetOutsideBuffer'] = row['wet'] - row['nearAmethystWet']
        for x, y, z, biome, name in sites:
            row = faces[biome + '/' + short(name)]
            row['blocks'] += 1
            air_faces = wet_faces = accessible = 0
            for dx, dy, dz in SIDES:
                a, b, c = x+dx, y+dy, z+dz
                value = self.block(a, b, c) if (a//16, c//16) in common else None
                row['unknownFaces'] += value is None
                air_faces += value in AIR
                wet_faces += value in WET
                if not dy and ((a, b, c) in walk or (a, b-1, c) in walk):
                    accessible += 1
            row['airBlocks'] += air_faces > 0
            row['wetBlocks'] += wet_faces > 0
            row['bothBlocks'] += air_faces > 0 and wet_faces > 0
            row['besideStandingRoom'] += accessible > 0
            if name == 'minecraft:pointed_dripstone':
                for delta, side in ((1, 'above'), (-1, 'below')):
                    other = self.block(x, y+delta, z)
                    row[side + 'Rock'] += bool(other and terrain(other) and other not in WET)
        return dict(openings=openings, mineralFaces=faces, walk=passages(walk, self.block))


def passages(walk, block):
    """Two sweeps give a witnessed lower bound on the graph diameter in steps."""
    # The queue holds compact indices. Each search uses one bit per recorded floor.
    points = list(walk)
    index = {p: i for i, p in enumerate(points)}
    visited = bytearray((len(points)+7)//8)
    queue = array('I', [0]) * len(points)
    links, spans = Counter(), Counter()

    def seen(i):
        return visited[i//8] & (1 << (i%8))

    def sweep(start, count):
        queue[0] = start
        visited[start//8] |= 1 << (start%8)
        cursor, end, steps = 0, 1, -1
        while cursor < end:
            steps += 1
            stop = end
            while cursor < stop:
                i = queue[cursor]
                cursor += 1
                x, y, z = points[i]
                for dx, dz in HORIZONTAL:
                    for dy in (0, 1, -1):
                        p = x+dx, y+dy, z+dz
                        j = index.get(p)
                        if j is None:
                            continue
                        if dy > 0 and block(x, y+2, z) not in AIR:
                            continue
                        if dy < 0 and block(x+dx, y+1, z+dz) not in AIR:
                            continue
                        if count and i < j:
                            links['|'.join(sorted((walk[points[i]], walk[p])))] += 1
                        if not seen(j):
                            queue[end] = j
                            end += 1
                            visited[j//8] |= 1 << (j%8)
        return end, queue[end-1], steps

    components = 0
    longest_route = None
    for i in range(len(points)):
        if seen(i):
            continue
        components += 1
        n, far, _ = sweep(i, True)
        if n < 2:
            continue
        for k in range(n):
            j = queue[k]
            visited[j//8] &= ~(1 << (j%8))
        length, other, steps = sweep(far, False)
        require(n == length, '같은 통로를 거꾸로 걸을 수 없습니다.')
        if longest_route is None or steps > longest_route['steps']:
            longest_route = dict(start=points[far], end=points[other], steps=steps)
        for biome in {walk[points[queue[k]]] for k in range(n)}:
            spans[biome] = max(spans[biome], steps)
    return dict(floors=Counter(walk.values()), components=components, links=links,
                witnessed=longest_route, longestComponentTouching=spans)


def inspect(runs):
    common = set.intersection(*(set(v.volumes) for v in runs))
    require(common, '같은 완성 청크가 없습니다.')
    coords = set.intersection(*(set(v.cells) for v in runs))
    rows = []
    for v in runs:
        cells = {pos: v.cells[pos] for pos in coords}
        rows.append(dict(full=len(v.volumes), surface=surface(cells), cave=v.caves(common)))
    report = dict(commonChunks=len(common), commonColumns=len(coords), results=rows)
    if len(runs) == 2:
        before, after = runs
        changes = defaultdict(Counter)
        examples = {}
        for pos in sorted(coords):
            a, b = before.cells[pos], after.cells[pos]
            row = changes[a.biome]
            row['checked'] += 1
            row['labelChanged'] += a.biome != b.biome
            row['bedHeightChanged'] += a.floor != b.floor
            if a.bed != b.bed:
                pair = short(a.bed) + '->' + short(b.bed)
                row[pair] += 1
                examples.setdefault(a.biome + '/' + pair, [pos[0], a.floor, pos[1], b.floor])
        report.update(bedTransitions=changes, examples=examples)
    return report


def analyze(paths, first_revision=0):
    require(type(first_revision) is int and first_revision in (0, 1, 2) and first_revision + len(paths) <= 3,
            "설정 6의 유효한 연속 시험값을 지정하세요.")
    fingerprint = source_fingerprint(ROOT)
    admitted = [read_run(path, 6, fingerprint, revision) for revision, path in enumerate(paths, first_revision)]
    if len(admitted) == 2:
        check_pair(*admitted)
    readers = [SavedWorld(run.path / 'world') for run in admitted]
    volumes, records = [], []
    for revision, (run, reader) in enumerate(zip(admitted, readers, strict=True), first_revision):
        volume = Volume(reader, run.info)
        require(run.ticked <= volume.volumes.keys(), '100틱 확인한 청크가 누락됐습니다.')
        volumes.append(volume)
        records.append(dict(run.info, revision=revision, ticked=sorted(run.ticked),
                            freshScope=run.inputs[3], restartScope=run.inputs[4],
                            inputHashes=run.inputs[0], hashes=reader.hashes))
    report = inspect(volumes)
    for run, reader in zip(admitted, readers, strict=True):
        stable(run, reader)
    require(source_fingerprint(ROOT) == fingerprint, '검사 중 모드 소스가 바뀌었습니다.')
    report.update(runs=records, source=fingerprint)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('--first-revision', type=int, choices=(0, 1, 2), default=0)
    parser.add_argument('trial', type=Path, nargs='?')
    parser.add_argument('-o', '--output', type=Path, required=True)
    args = parser.parse_args()
    paths = [p.resolve() for p in (args.baseline, args.trial) if p is not None]
    require(all(not args.output.resolve().is_relative_to(p) for p in paths), '서버 시험 폴더 밖에 저장하세요.')
    report = analyze(paths, args.first_revision)
    with args.output.open('x', encoding='utf8') as out:
        json.dump(report, out, ensure_ascii=False, indent=2)
    print(args.output, '공통 완성 청크', report['commonChunks'], '공통 지표 열', report['commonColumns'])


if __name__ == '__main__':
    main()
