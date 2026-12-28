"""Compare the same tagged river reaches on frozen v3 server inputs, without running Minecraft."""
import argparse
import csv
import gzip
import json
import math
import os
from pathlib import Path
from statistics import mean
import struct
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE.parent))
from verify_saved import digest, fingerprint, longest_reach, require, terrain

WORLD = ROOT / 'common/src/main/java/com/github/xandergos/terraindiffusionmc/world'
FIXTURES = {'v3wide6': (191, 101), 'v3final': (173, 34)}
STAGES = ('DrainagePlanner', 'RiverGeometry', 'SurfaceRiverPlan', 'InfiniteRiverPlanner', 'SurfaceRiverAtlas',
          'SurfaceRiverTiles', 'SurfaceRiverTerrain', 'SurfaceRiverHydraulics')


def compile_probe(work, src, jdk, version, *, extra_sources=(), use_release=True):
    gson = next((ROOT / '.gradle/caches/modules-2/files-2.1/com.google.code.gson/gson').glob('2.10.1/*/gson-2.10.1.jar'))
    sources = [src / 'river' / (name + '.java') for name in STAGES]
    lakes = src / 'river' / 'SurfaceLakes.java'
    if lakes.is_file():
        sources.append(lakes)
    else:
        require(version < 10, 'version 10 needs SurfaceLakes.java')
    morphology = src / 'river' / 'SurfaceRiverMorphology.java'
    if morphology.is_file():
        sources.append(morphology)
    else:
        require(version < 5, 'version 5 or newer needs SurfaceRiverMorphology.java')
    shore = src / 'river' / 'SurfaceRiverShore.java'
    if shore.is_file():
        sources.append(shore)
    else:
        require(version < 6, 'version 6 needs SurfaceRiverShore.java')
    channel = src / 'river' / 'SurfaceRiverChannel.java'
    if channel.is_file():
        sources.append(channel)
    else:
        require(version < 7, 'version 7 needs SurfaceRiverChannel.java')
    mouth = src / 'river' / 'SurfaceRiverMouth.java'
    if mouth.is_file():
        sources.append(mouth)
    else:
        require(version < 8, 'version 8 or newer needs SurfaceRiverMouth.java')
    sources += [src / 'HeightConverter.java', src / 'OceanDepthProfile.java', HERE / 'WidthReview.java',
                *extra_sources]
    # Keep the production height math. Replace only the global game/config accessors.
    require('return Math.max(MIN_SCALE, Math.min(MAX_SCALE, configuredScale));' in
            (src / 'WorldScaleManager.java').read_text(encoding='utf-8'), 'unexpected scale clamp')
    stubs = {
        'WorldScaleManager': """package com.github.xandergos.terraindiffusionmc.world;
            public class WorldScaleManager {
                static int clampScale(int s) { return Math.max(1, Math.min(6, s)); }
                static int getCurrentScale() { throw new AssertionError(); }
            }""",
        'WorldPipelineModelConfig': """package com.github.xandergos.terraindiffusionmc.pipeline;
            public class WorldPipelineModelConfig { public static float nativeResolution(){ return 30f; } }""",
        'Flow': """package com.github.xandergos.terraindiffusionmc.world.river;
            final class Flow {
                static double confinement(SurfaceRiverPlan.Sample s) { return 1; }
                static double speed(SurfaceRiverPlan.Sample s, int depth) {
                    return SurfaceRiverHydraulics.speedV2(s.slope(), depth, s.column().halfWidth(),
                            s.scale(), s.normalizedOffset(), s.bend());
                }
            }"""}
    if version >= 5:
        stubs['Flow'] = """package com.github.xandergos.terraindiffusionmc.world.river;
            final class Flow {
                static double confinement(SurfaceRiverPlan.Sample s) { return s.confinement(); }
                static double speed(SurfaceRiverPlan.Sample s, int depth) {
                    return SurfaceRiverHydraulics.speedV5(s);
                }
            }"""
    elif version == 4:
        stubs['Flow'] = stubs['Flow'].replace('return 1;', 'return s.confinement();').replace(
            'return SurfaceRiverHydraulics.speedV2',
            '''if (s.confinement() > 1)
                        return SurfaceRiverHydraulics.speedV4(s.slope(), depth, s.column().halfWidth(),
                                s.scale(), s.normalizedOffset(), s.bend(), s.confinement());
                    return SurfaceRiverHydraulics.speedV2''')
    for name, text in stubs.items():
        f = work / (name + '.java')
        f.write_text(text, encoding='utf-8')
        sources.append(f)
    suffix = '.exe' if os.name == 'nt' else ''
    # Parallel simulator probes avoid opening the same ct.sym archive on Windows.
    target = ['--release', '21'] if use_release else ['-source', '21', '-target', '21']
    subprocess.run([jdk / ('javac' + suffix), *target, '-proc:none', '-encoding', 'UTF-8',
                    '-d', work, '-classpath', gson, *sources], check=True)
    return ([jdk / ('java' + suffix), '-ea', '-Xmx320m', '-XX:ActiveProcessorCount=2', '-cp',
             os.pathsep.join(map(str, (work, gson))), 'com.github.xandergos.terraindiffusionmc.world.river.WidthReview'],
            {f.name: digest(f.read_bytes()) for f in sources + [Path(__file__)]})


def frozen_route(saved):
    reach = longest_reach(saved)
    area = {(p['x'], p['z']) for p in saved['order']}
    step = saved['tileSize']
    links = {s['source']: s for s, c in zip(saved['plan'], saved['curves'], strict=True)
             if all((int(a['x']//step), int(a['z']//step)) in area for a in c)}
    node, = [k for k, s in links.items() if (s['x1'], s['water1'], s['z1']) == reach['fromXYZ']]
    route = []
    while node in links:
        route.append(dict(source=node, target=links[node]['target']))
        node = links[node]['target']
    require(len(route) == reach['segments'], 'ambiguous reference mainstem')
    return route


def summary(values):
    if not values:
        return None
    ordered = sorted(values)
    return dict(min=min(values), mean=mean(values), p95=ordered[math.ceil(.95*len(ordered))-1], max=max(values))


def sections(rows, key):
    def valid(r):
        return key == 'planned' or not r['clipped' + key.title()]

    def location(pair):
        a, b = pair
        return dict(delta=b[key]-a[key], startXZ=[a['x'], a['z']], endXZ=[b['x'], b['z']],
                    startWidth=a[key], endWidth=b[key], startDistance=a['distance'])

    stats = summary([r[key] for r in rows if valid(r)])
    stats.update(start=rows[0][key] if valid(rows[0]) else None, end=rows[-1][key] if valid(rows[-1]) else None,
                 clipped=sum(not valid(r) for r in rows))
    last = next(r for r in reversed(rows) if valid(r))
    stats['lastComplete'] = dict(width=last[key], beforeEnd=rows[-1]['distance']-last['distance'])
    length = rows[-1]['distance']
    stats['thirds'] = [mean(r[key] for r in rows[:-1] if valid(r) and i <= 3*r['distance']/length < i+1)
                       for i in range(3)]
    for n in (32, 64):
        # Exclude the last (fractional) interval so every pair covers exactly n native pixels.
        pairs = [(a, b) for a, b in zip(rows[:-1], rows[n:-1]) if valid(a) and valid(b)]
        pairs.sort(key=lambda p: p[1][key]-p[0][key])
        stats[str(n)] = dict(count=len(pairs), fastest=location(pairs[-1]), narrowing=location(pairs[0]),
                             p95=location(pairs[math.ceil(.95*len(pairs))-1]))
    return stats


def evaluate(data, route, scale, destination):
    curves = {(p['source'], p['target']): c for p, c in zip(data['plan'], data['curves'], strict=True)}
    chain = [curves[r['source'], r['target']] for r in route]
    jumps = []
    for previous, following in zip(chain, chain[1:]):
        a, b = previous[-1], following[0]
        require(all(a[k] == b[k] for k in ('x', 'z', 'water')), 'disconnected chain')
        if abs(a['width'] - b['width']) > 1e-8:
            jumps.append(dict(x=b['x'], z=b['z'], delta=2*(b['width']-a['width'])))
    rows, centers = data['sections'], data['centers']
    incoming = {}
    for seg in data['plan']:
        incoming[seg['target']] = incoming.get(seg['target'], 0) + 1
    confluences = []
    along = 0.
    for edge, curve in zip(route, chain, strict=True):
        if incoming.get(edge['source'], 0) > 1:
            confluences.append(dict(distance=along, x=curve[0]['x'], z=curve[0]['z']))
        along += math.fsum(math.hypot(b['x']-a['x'], b['z']-a['z']) for a, b in zip(curve, curve[1:]))
    require(abs(along-rows[-1]['distance']) < 1e-6, 'distance mismatch')
    for label, series in [('sections', rows), ('centers', centers)]:
        with (destination / f'{scale}-{label}.csv').open('w', newline='', encoding='utf-8') as f:
            writer = csv.DictWriter(f, fieldnames=list(series[0]))
            writer.writeheader()
            writer.writerows(series)
    steps = [(a, b) for a, b in zip(centers, centers[1:]) if a['depth'] and b['depth']]
    drops = [a['water'] - b['water'] for a, b in steps]
    seams = [a['water'] - b['water'] for a, b in steps if b['seam']]
    location = [(p['x'], p['water'], p['z']) for c in chain for p in c]
    return dict(scale=scale, longest=longest_reach(data), count=len(route), length=rows[-1]['distance'],
                geometryWithoutWidth=fingerprint(location),
                confluences=confluences, confined=sum(r['confinement'] > 1 for r in rows),
                waterY=[centers[0]['water'], centers[-1]['water']], nodeJumps=jumps,
                planned=sections(rows, 'planned'), main=sections(rows, 'main'), total=sections(rows, 'total'),
                branchAffected=sum(r['main'] + 1e-8 < r['total'] for r in rows),
                centerColumns=len(centers), dry=sum(not c['depth'] for c in centers),
                disconnected=sum(not c['linked'] for c in centers), rises=sum(d < 0 for d in drops),
                dropsOverOne=sum(d > 1 for d in drops), maxDrop=max(drops), seamDrops=seams,
                seams=sum(c['seam'] for c in centers),
                seamProblems=sum(b['seam'] and (not b['linked'] or a['water'] - b['water'] not in (0, 1))
                                 for a, b in zip(centers, centers[1:])),
                depth=summary([c['depth'] for c in centers]), speed=summary([c['speed'] for c in centers]),
                lakeCenters=sum(c['lake'] for c in centers),
                zeroFlow=sum(c['speed'] == 0 and not c['lake'] for c in centers),
                nonForward=sum(not c['downstream'] and not c['lake'] for c in centers))


def survey(command, directory, output, fixture, version, scales):
    run = ROOT / 'build/structure-density' / ('tdsurf-dec25-' + fixture)
    fresh = run / 'world/surface-fresh.json'
    saved = json.loads(fresh.read_bytes())
    require(saved['success'] and saved['phase'] == 'fresh' and saved['version'] == 3, 'need successful v3 inputs')
    tiles = terrain(run, saved)
    route = frozen_route(saved)
    require((len(tiles), len(route)) == FIXTURES[fixture], 'unexpected input extent')
    terrain_dir = run / 'world/data/terrain_diffusion_surface_rivers'
    inputs = {p.relative_to(terrain_dir): gzip.decompress(p.read_bytes())
              for p in [terrain_dir / 'infinite.bin.gz', *terrain_dir.glob('*/*/input.bin.gz')]}
    profile, resolution = struct.unpack_from('>ii', inputs[Path('infinite.bin.gz')], 20)
    require(resolution == 30, 'unexpected native resolution')
    cfg = directory / 'request.json'
    # This is a controlled replay on the exact old heights, never a profile-3 world generation claim.
    natural = 3 if version == 10 else saved['naturalProfile']
    cfg.write_text(json.dumps(dict(seed=saved['seed'], profile=profile, naturalProfile=natural,
                                   checkScale=saved['scale'] if version == 3 else 0, samples=saved['samples'],
                                   resolution=resolution, order=saved['order'], route=route)), encoding='utf-8')
    result = dict(fixture=run.name, freshSha256=digest(fresh.read_bytes()), tiles=len(tiles),
                  terrainFingerprint=fingerprint(sorted(tiles.items())), route=route, scales=[])
    if version == 10:
        result.update(inputNaturalProfile=saved['naturalProfile'], replayNaturalProfile=natural,
                      scope='v10 planning on frozen v3 heights, not generated blocks')
    src = directory / fixture
    dest = output / fixture
    dest.mkdir(parents=True)
    for scale in scales:
        for name, raw in inputs.items():
            path = src / name
            path.parent.mkdir(parents=True, exist_ok=True)
            copy = bytearray(raw)
            struct.pack_into('>i', copy, 4, version)
            struct.pack_into('>i', copy, 16, scale)
            if version == 10:
                struct.pack_into('>i', copy, 28, natural)
            path.write_bytes(gzip.compress(copy, compresslevel=0))
        tmp = directory / 'measurements.json'
        subprocess.run([*command, cfg, str(scale), src, tmp], check=True)
        data = json.loads(tmp.read_bytes())
        if version == 3 and scale == saved['scale']:
            require(all(data[k] == saved[k] for k in ('plan', 'curves', 'tileSize', 'sharedCurves')),
                    'v3 replay did not reproduce saved plan')
            result['matchesSavedPlan'] = True
            result['matchedSavedSamples'] = len(saved['samples'])
        m = evaluate(data, route, scale, dest)
        result['scales'].append(m)
        print(f"{fixture} {scale}x length={m['length']:.2f} node jumps={len(m['nodeJumps'])} "
              f"main +32 max={m['main']['32']['fastest']['delta']:.2f} "
              f"p95={m['main']['32']['p95']['delta']:.2f} dry={m['dry']} seams={m['seamProblems']}", flush=True)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, default=WORLD, help='Java world/ directory')
    parser.add_argument('--version', choices=range(3, 11), type=int, required=True)
    parser.add_argument('--out', required=True, type=Path, help='new directory for summary and CSVs')
    parser.add_argument('--java-home', type=Path, default=Path(os.getenv('APPDATA', '.'))/'PrismLauncher/java/java-runtime-delta')
    parser.add_argument('--fixture', choices=FIXTURES, action='append')
    parser.add_argument('--scale', type=int, choices=range(1, 7), action='append')
    args = parser.parse_args()
    args.out.mkdir(parents=True)
    with tempfile.TemporaryDirectory(prefix='td-river-width-') as tmp:
        work = Path(tmp)
        command, hashes = compile_probe(work, args.source, args.java_home / 'bin', args.version)
        result = dict(version=args.version, sourceSha256=hashes, surveys={})
        for fixture in args.fixture or FIXTURES:
            result['surveys'][fixture] = survey(command, work, args.out, fixture, args.version,
                                                args.scale or range(1, 7))
            (args.out/'summary.json').write_text(json.dumps(result, indent=2), encoding='utf-8')


if __name__ == '__main__':
    main()
