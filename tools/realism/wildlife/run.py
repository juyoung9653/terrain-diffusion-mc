"""Exercise vanilla and habitat spawn rules on a fresh copy of the profile 3 village fixture."""
import argparse
import json
from pathlib import Path
import re
import sys
import uuid

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / 'tools'))
from probe_suite import Job, environment, gradle_command, prepared_run, run_suite
from river_planner.surface import run as surface

SEED = 8984794872968810960
FAMILY = 'structure-density'


def check(path, request):
    data = json.loads(path.read_bytes())
    if not isinstance(data, dict) or data.get('success') is not True or data.get('request') != request:
        return 'failed_or_wrong_request'
    if (data.get('seed'), data.get('scale'), data.get('profile')) != (SEED, 1, 3):
        return 'wrong_world'
    rows = data.get('attempts')
    if not isinstance(rows, list) or not rows:
        return 'no_spawn_attempts'
    outcomes = {animal: {'allowed': 0, 'vetoed': 0} for animal in ('minecraft:wolf', 'minecraft:cow')}
    visited = set()
    for row in rows:
        if (not isinstance(row, dict) or row.get('animal') not in outcomes
                or not str(row.get('biome')).startswith('terrain-diffusion-mc:ecology/')
                or not row.get('ground') or any(type(row.get(k)) is not int for k in 'xyz')
                or abs((row['x'] >> 4) - 157) > 2 or abs((row['z'] >> 4) - 37) > 2):
            return 'invalid_site'
        if (row.get('vanilla') is not True or row.get('event') is not True
                or type(row.get('habitat')) is not bool or row.get('natural') is not row['habitat']
                or row.get('generation') is not row['habitat']):
            return 'spawn_dispatch_mismatch'
        site = row['animal'], row['x'], row['z']
        if site in visited:
            return 'duplicate_spawn_attempt'
        visited.add(site)
        outcomes[row['animal']]['allowed' if row['habitat'] else 'vetoed'] += 1
    for animal, counts in outcomes.items():
        if not all(counts.values()):
            return 'missing_acceptance_or_veto_' + animal
    if outcomes != data.get('bySpecies'):
        return 'wrong_species_totals'
    log = (path.parents[1] / 'launcher-output.txt').read_text(encoding='utf-8', errors='replace')
    if re.search('AccessDeniedException|ZipError|Mixin apply failed|InjectionError|/FATAL]', log):
        return 'launcher_error'
    print('Spawn rules per species and reason', outcomes, flush=True)
    return 'success'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('name')
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--java-home', required=True)
    parser.add_argument('--neoforge-version', default='21.1.264')
    parser.add_argument('--reference', type=Path,
                        default=ROOT / 'build' / FAMILY / 'realism-v3-a/input-manifest.json')
    args = parser.parse_args()
    if not re.fullmatch('[A-Za-z0-9_-]+', args.name):
        parser.error('Expected a new fixture name')
    run = ROOT / 'build' / FAMILY / args.name
    if run.exists() or run.resolve() != run:
        parser.error('Use a new unlinked fixture')
    reference = json.loads(args.reference.read_bytes())
    if (reference['seed'], reference['scale'], reference['naturalProfile']) != (SEED, 1, 3):
        parser.error('Expected the profile 3 village fixture')
    if any(not re.fullmatch(r'[^/\\:]+\.jar', mod) for mod in reference['mods']):
        parser.error('Expected local mod filenames')

    def prepare():
        surface.prepare(args.source.resolve(), run, SEED, 1, True, reference['mods'], 3)
        prepared_run(ROOT, FAMILY, str(run), 'server.properties')
        manifest = json.loads((run / 'input-manifest.json').read_bytes())
        if manifest != reference:
            raise ValueError('New inputs differ from the native village fixture')

    request = uuid.uuid4().hex
    opts = ['-I', 'tools/realism/wildlife/probe.init.gradle',
            f'-PtdWildlifeDir={run}', f'-PtdWildlifeAudit={request}']
    job = Job(run, gradle_command(ROOT, opts, False, args.neoforge_version), run / 'world/wildlife.json',
              lambda path: check(path, request), prepare=prepare,
              diagnostic_inputs=(HERE / 'java', HERE / 'probe.init.gradle', Path(__file__).resolve(),
                                 Path(surface.__file__).resolve()))
    return run_suite(ROOT, FAMILY, [job], environment(args.java_home, str(ROOT / '.gradle')))


if __name__ == '__main__':
    raise SystemExit(main())
