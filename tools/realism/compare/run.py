"""저장된 시험 월드의 설정 5와 6을 3D 블록으로 비교합니다. 촬영은 별도 명령으로 실행합니다."""
import argparse
import gzip
import json
import math
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'tools'))
from chunk_profile import run as client

WORK = ROOT / 'build/realism/compare'
PROFILES = (1, 3)
sha = client.launch.sha256


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def write(path, data):
    with path.open('x', encoding='utf-8') as out:
        json.dump(data, out, ensure_ascii=False, indent=2)
        out.write('\n')


def camera(x, y, z, target, radius):
    require(isinstance(target, list) and len(target) == 3 and all(
        type(v) in (int, float) and math.isfinite(v) for v in [x, y, z, *target]), 'Invalid camera or target')
    dx, dy, dz = target[0] - x, target[1] - (y + 1.62), target[2] - z
    require(max(abs(target[0] // 16 - x // 16), abs(target[2] // 16 - z // 16)) <= radius,
            f'Target {target} outside guaranteed client radius at {x},{z}')
    require(dx or dz, 'Target is vertically aligned with camera')
    return dict(x=x, y=y, z=z, yaw=math.degrees(math.atan2(-dx, dz)),
                pitch=-math.degrees(math.atan2(dy, math.hypot(dx, dz))))


def layout(sites, radius):
    require(isinstance(sites, list) and 1 <= len(sites) <= 64 and 2 <= radius <= 16,
            'Use 1..64 sites and radius 2..16')
    windows, explicit, seen = {}, [], set()
    for row in sites:
        key, x, z = row['id'], row['x'], row['z']
        require(isinstance(key, str) and re.fullmatch(r'[a-z0-9_-]{1,60}', key)
                and type(x) is int and type(z) is int and (x, z) not in seen
                and row['aerialY'] > row['sideY'], f'Invalid or duplicate site {key}')
        seen.add((x, z))
        left, top = x // 16 * 16, z // 16 * 16
        windows.setdefault((left, top), dict(id=key, minX=left, maxX=left + 15, minZ=top, maxZ=top + 15))
        side = camera(x + .5, row['sideY'], z + .5, row['target'], radius)
        # Aim down at the middle of the slope unless the site specifies a separate aerial subject.
        midpoint = [(side[k] + v) / 2 for k, v in zip(('x', 'y', 'z'), row['target'])]
        aerial = camera(x + 16.5, row['aerialY'], z + 16.5, row.get('aerialTarget', midpoint), radius)
        explicit.append(dict(id=key, x=x, z=z, fixedCamera=side, fixedAerialCamera=aerial))
    return dict(schema=1, playerPhotos=True, panoramaRadius=radius, maxSites=len(sites),
                windows=list(windows.values()), explicitSites=explicit)


def required_biomes(args, profile, site_count):
    specific = getattr(args, f'required_biome_{profile}')
    ids = list(dict.fromkeys([*args.required_biome, *specific]))
    require(ids, f'Profile {profile} requires --required-biome or --required-biome-{profile}')
    require(all(re.fullmatch(r'[a-z0-9_.-]+:[a-z0-9_./-]+', key) for key in ids),
            'Use complete biome IDs, including the namespace')
    require(len(ids) <= site_count, f'Profile {profile} has more required biomes than photo sites')
    return ids


def inputs(jar, world):
    fingerprint = client.source_fingerprint(ROOT)
    artifact = sha(jar)
    stamp = read(Path(str(jar) + '.validation.json'))
    require(stamp.get('kind') == 'validated-neoforge-build' and stamp.get('modSha256') == artifact
            and stamp.get('sourceFingerprint') == fingerprint, 'Build sidecar, sources or selected JAR differ')
    saves = client.launch.DEFAULT_INSTANCE / 'saves'
    source = (saves / world).resolve()
    require(source.parent == saves.resolve() and source.name == world, 'Select an installed world by name')
    parser = client.helper()
    fields = parser.nbt_fields(gzip.decompress((source / 'level.dat').read_bytes()))
    client._profile_edit(fields, 1)
    require(fields.get(client.BIOME_PROFILE, (1,))[-1] == 1, 'The installed source must use profile 1')
    settings = parser.nbt_fields(gzip.decompress((source / 'data/terrain_diffusion_world_settings.dat').read_bytes()))
    return dict(jar=str(jar), world=world, sourceFingerprint=fingerprint, artifactSha256=artifact,
                captureToolFingerprint=client.capture_tool_fingerprint(ROOT),
                sourceMetadata={p: sha(source / p) for p in client.WORLD_METADATA if (source / p).is_file()},
                seed=fields[('Data', 'WorldGenSettings', 'seed')][-1], scale=settings.get(('data', 'scale'), (2,))[-1])


def fixture(name, profile):
    return client.WORK / client.launch.safe_name(f'{name}-p{profile}')


def plan_path(folder, profile):
    return folder / f'profile-{profile}.json'


def freeze(args, folder):
    sites = read(args.sites)
    common = layout(sites, args.radius)
    cave_sites = getattr(args, 'independent_biomes', None)
    profiles = (getattr(args, "independent_profile", 6),) if cave_sites else PROFILES
    required = {p: required_biomes(args, p, len(sites)) for p in profiles}
    data = inputs(args.td_jar.resolve(), args.world)
    common.update({k: data[k] for k in ('sourceFingerprint', 'artifactSha256', 'seed', 'scale')})
    if cave_sites:
        common['undergroundSites'] = read(cave_sites)
        data['independent'] = {'caves': str(cave_sites.resolve()), 'sha256': sha(cave_sites),
                               'companion': client._independent_companion(client.launch.DEFAULT_INSTANCE,
                                                                          args.independent_companion)}
    plans = {}
    for profile in profiles:
        target = fixture(args.name, profile)
        require(not target.exists() and not client.reuse.pending(target).exists(), f'Fixture already exists: {target}')
        plan = dict(common, previewProfile=profile, requiredBiomes=required[profile])
        client._validate_native_biome_plan(plan)
        client.verify_preset_plan(plan, {}, target, ROOT, client.changed_biome_resource_ids(ROOT))
        plans[profile] = plan
    folder.mkdir(parents=True)
    for profile, plan in plans.items():
        write(plan_path(folder, profile), plan)
    write(folder / 'inputs.json', dict(inputs=data, sites=sites,
          planHashes={str(p): sha(plan_path(folder, p)) for p in profiles}))
    print(folder, data['seed'], data['scale'], args.radius, len(sites))


def check_manifest(target, data, profile):
    m = read(target / 'input-manifest.json')
    client.reuse.identity(m)
    setup = m['td_surface_rivers']
    require(m['versions']['net.neoforged'] == client.PREVIEW_NEO and setup['source_biome_profile'] == 1
            and setup['biome_profile'] == profile and setup['initial_river_cache'] == 'empty'
            and setup.get('independent_biomes', {}).get('companion') == data.get('independent', {}).get('companion')
            and m['source_world_metadata_sha256'] == data['sourceMetadata']
            and m['terrain_diffusion_artifact']['sha256'] == data['artifactSha256']
            and m['seed'] == data['seed'] and m['scale'] == data['scale']
            and not m['shaders_disabled_for_diagnostic'], f'Wrong fixture for profile {profile}')
    return m


def shared_inputs(manifest):
    rivers = dict(manifest['td_surface_rivers'])
    # The same JAR reads identical heights and runoff in both profiles. Only
    # profile 3 adds the lake pass, persisted as v10. Check the actual marker
    # against the unmodified fixture in check_result.
    if rivers.pop('biome_profile') == 3 and rivers.get('version') == 10:
        rivers['version'] = 9
    return {k: manifest[k] for k in ('versions', 'source_world', 'source_world_metadata_sha256', 'seed', 'scale',
            'files', 'source_files', 'terrain_diffusion_artifact', 'decoder_precision', 'streams_cache',
            'streams_ablation', 'input_overrides')} | {
        'rivers': rivers}


def check_pair(name, data):
    left, right = [check_manifest(fixture(name, p), data, p) for p in PROFILES]
    require(shared_inputs(left) == shared_inputs(right)
            and left['fresh_level_dat_sha256'] != right['fresh_level_dat_sha256'],
            'Comparison inputs differ or both fresh level.dat files are identical')


def check_result(target, data, profile, path):
    m = check_manifest(target, data, profile)
    process = read(target / 'process.json')
    receipt, result = read(target / 'receipt.json'), read(target / 'launch-result.json')
    plan = read(path)
    staged = target / 'biome-visual-review-plan.json'
    require(result['passed'] is True and result['exit_code'] == 0 and result['timed_out'] is False
            and result['source_world_metadata_unchanged'] is True and receipt == result['receipt']
            and receipt['status'] == 'success' and receipt['biomeVisualReviewSaveFlushed'] is True
            and sha(path) == sha(staged) == process['biome_review_plan_sha256']
            and process['td_surface_rivers'] == m['td_surface_rivers'] and not process['restart']
            and process['biome_capture_tool_fingerprint'] == data['captureToolFingerprint']
            and process['biome_review_diagnostic_jar_sha256'] == process['diagnostic_sha256']
            and result['td_surface_rivers'] == client._td_surface_receipt(target, m)
            and result['td_surface_rivers']['natural_profile'] == profile, f'Mismatched receipt for {target.name}')
    evidence = dict(data=plan, source_fingerprint=data['sourceFingerprint'], artifact_sha256=data['artifactSha256'],
                    capture_tool_fingerprint=data['captureToolFingerprint'], diagnostic_jar_sha256=process['diagnostic_sha256'])
    require(client._biome_visual_review_captured(receipt, target, evidence), f'Invalid photos for {target.name}')
    review = receipt['biomeVisualReview']
    require(review['requiredBiomes'] == plan['requiredBiomes']
            and set(review['requiredBiomes']).issubset({s['biome'] for s in review['sites']}),
            f'Required control biome missing for profile {profile}')
    require(review['seed'] == data['seed'] and review['scale'] == data['scale']
            and review['captureLighting'] == dict(dayTime=6000, daylightCycleFrozen=True, weatherCycleFrozen=True,
                                                  raining=False, thundering=False), 'Wrong seed, scale or lighting')
    for log in ('latest.log', 'launcher.log'):
        with (target / 'logs' / log).open(encoding='utf-8', errors='replace') as lines:
            require(not any('AccessDeniedException' in line for line in lines), f'AccessDeniedException in {target}/{log}')
    return review


def pairs(reviews):
    for first, second in zip(*(r['sites'] for r in reviews), strict=True):
        require(first['id'] == second['id'], 'Site order differs')
        for view, left, right in zip(('aerial', 'side'), first['images'], second['images'], strict=True):
            require(view == left['view'] == right['view']
                    and all(left[k] == right[k] for k in ('camera', 'effectiveRenderDistance', 'fov', 'clientChunkRadius')),
                    f"Camera settings differ for {first['id']} / {view}")
            yield dict(id=first['id'], view=view, camera=left['camera'], fov=left['fov'],
                       effectiveRenderDistance=left['effectiveRenderDistance'], radius=left['clientChunkRadius'],
                       photos=[dict(profile=p, biome=site['biome'], path=image['path'], sha256=sha(Path(image['path'])))
                               for p, site, image in zip(PROFILES, (first, second), (left, right))])


def execute(args, folder, data):
    profile = args.profile
    path = plan_path(folder, profile)
    target = fixture(args.name, profile)
    cmd = [sys.executable, '-X', 'utf8', '-B', str(ROOT / 'tools/chunk_profile/run.py'),
           args.action, target.name, '--biome-review-plan', str(path)]
    if args.action == 'prepare':
        require(not target.exists(), f'Fixture already exists: {target}')
        cmd.extend(['--world', data['world'], '--td-jar', data['jar'], '--td-surface-rivers',
                    '--without-streams', '--realism-preview', '--preview-profile', str(profile)])
        if data.get('independent'):
            cmd.extend(['--independent-biomes', '--independent-companion', data['independent']['companion']['path']])
    else:
        check_manifest(target, data, profile)
        client._verify_td_surface_inputs(target, read(target / 'input-manifest.json'))
        if not data.get('independent') and all(fixture(args.name, p).exists() for p in PROFILES):
            check_pair(args.name, data)
        first = read(path)['explicitSites'][0]
        cmd.extend(['--side', '1', '--chunk-x', str(first['x'] // 16), '--chunk-z', str(first['z'] // 16),
                    '--settle', '0' if data.get('independent') else '45',
                    '--timeout', str(args.timeout), '--phase-timeout', '900'])
    subprocess.run(cmd, cwd=ROOT, check=True)
    if args.action == 'prepare':
        check_manifest(target, data, profile)
    else:
        check_result(target, data, profile, path)


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    if not argv or argv[0] == 'simulate':
        from realism import review
        return review.main(argv[1:], prog=f'{Path(sys.argv[0]).name} simulate')
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest='action')
    actions.add_parser('simulate', help='3D 블록 비교(기본값). 시험 폴더는 --pair, 기후·숲 실험은 --climate')
    for action in ('plan', 'prepare', 'run', 'verify'):
        sub = actions.add_parser(action)
        sub.add_argument('name')
        if action == 'plan':
            sub.add_argument('--sites', type=Path, required=True)
            sub.add_argument('--td-jar', type=Path, required=True)
            sub.add_argument('--world', default='새로운 세계 (5)')
            sub.add_argument('--radius', type=int, default=8)
            sub.add_argument('--independent-companion', type=Path, help='verified standalone structure family JAR')
            sub.add_argument('--independent-profile', type=int, choices=(3, 4, 5, 6), default=6)
            sub.add_argument('--independent-biomes', type=Path, metavar='CAVES_JSON',
                             help='freeze a standalone capture without Terralith and check six cave sites')
            sub.add_argument('--required-biome', action='append', default=[], metavar='ID',
                             help='biome required in both captures, repeatable')
            for p in (*PROFILES, 4, 5, 6):
                sub.add_argument(f'--required-biome-{p}', action='append', default=[], metavar='ID',
                                 help=f'additional biome required for profile {p}, repeatable')
        elif action in ('prepare', 'run'):
            sub.add_argument('profile', type=int, choices=(*PROFILES, 4, 5, 6))
            if action == 'run':
                sub.add_argument('--timeout', type=int, default=2400)
    args = parser.parse_args(argv)
    folder = WORK / client.launch.safe_name(args.name)
    if args.action == 'plan':
        return freeze(args, folder)
    snapshot = read(folder / 'inputs.json')
    data = snapshot['inputs']
    base = inputs(Path(data['jar']), data['world'])
    profiles = PROFILES
    if independent := data.get('independent'):
        caves = Path(independent['caves'])
        companion = independent['companion']
        candidate = Path(companion['path'])
        require(sha(candidate) == companion['staged']['sha256'], 'Standalone structure family pack changed')
        base['independent'] = {'caves': str(caves.resolve()), 'sha256': sha(caves), 'companion': companion}
        profiles = tuple(map(int, snapshot['planHashes']))
        require(profiles in ((3,), (4,), (5,), (6,)) and getattr(args, 'profile', profiles[0]) == profiles[0]
                and read(plan_path(folder, profiles[0]))['undergroundSites'] == read(caves),
                'Independent capture needs the planned profile and unchanged cave sites')
    require(base == data, 'Source, build, capture tools or world changed')
    for p in profiles:
        path = plan_path(folder, p)
        require(sha(path) == snapshot['planHashes'][str(p)] and read(path)['previewProfile'] == p, 'Photo plan changed')
    if args.action != 'verify':
        return execute(args, folder, data)
    if independent:
        p = profiles[0]
        result = check_result(fixture(args.name, p), data, p, plan_path(folder, p))
        print('Verified independent capture', len(result['sites']), 'sites,',
              len(result['independentBiomes']['undergroundSites']), 'cave samples')
        return
    check_pair(args.name, data)
    reviews = [check_result(fixture(args.name, p), data, p, plan_path(folder, p)) for p in PROFILES]
    out = folder / 'pairs.json'
    report = dict(inputs=data, captureLighting=reviews[0]['captureLighting'], planHashes=snapshot['planHashes'],
                  requiredBiomes={str(r['activeBiomeProfile']): r['requiredBiomes'] for r in reviews},
                  pairs=list(pairs(reviews)))
    if out.exists():
        require(read(out) == report, 'Previous comparison result changed')
    else:
        write(out, report)
    print(out)


if __name__ == '__main__':
    main()
