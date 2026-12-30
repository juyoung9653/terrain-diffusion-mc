"""One-time local BCC + Better Cubic LOD + Voxy install. Without --apply, only check."""
import argparse
from hashlib import file_digest, sha256
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

from assemble_voxy import BASE, BENCH, CLASSES, NAME, ROOT

TD_ROOT = ROOT / 'build/og-regional'
sys.path.insert(0, str(TD_ROOT / 'tools'))
import build_evidence

GAME = Path(os.environ['APPDATA']) / 'PrismLauncher/instances/1.21.1 neoforge rpg/minecraft'
TD = 'mods/NeoForge-terrain-diffusion-mc-2.3.0-cuda+1.21.1.jar'
TD_HASH = '3dd7e36b123ba98040e24bc375382569a4c6859371ae16269013655e2919fda2'
BCC = 'mods/bettercubicchunks-neoforge-1.21.1-0.1.10.jar'
ADDON = 'mods/bettercubiclod-1.0.7-td5-experimental.jar'
VOXY = 'mods/' + NAME
MODERN = 'config/modernfix-mixins.properties'
CONFIG = 'config/bettercubicchunks.json'
PINNED = {BCC: '998eb5483c95927fe633572ce7611b569abb423ccc407caec20ac448e7dddcc2',
          ADDON: 'b5789d8e14acc69c0d30d92f7cf9a65dc829a3fb6c76cdab566f62683224ce26'}
BACKUP = '.terrain-diffusion-backups/cubic-1.0.7'
SEED = 6625205117135903454


def check(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_bytes())


def digest(path):
    with path.open('rb') as stream:
        return file_digest(stream, 'sha256').hexdigest()


def current(path):
    if path.is_symlink() or path.resolve() != path.absolute():
        raise ValueError(f'Redirected destination: {path}')
    if not os.path.lexists(path):
        return None
    check(path.is_file() and path.stat().st_nlink == 1, f'Not a private regular file: {path}')
    return digest(path)


def game_closed():
    # Never print process arguments (they can contain the launcher access token).
    script = r"""
$ErrorActionPreference = 'Stop'
$processes = Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'"
foreach ($p in $processes) {
    if (-not $p.CommandLine -or $p.CommandLine -match '1\.21\.1 neoforge rpg|org\.prismlauncher\.|net\.minecraft\.client\.main|--launchTarget\s+"?(?:neoforge|forge)client') {exit 1}
}
Write-Output 'closed'
"""
    ps = Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    result = subprocess.run([ps, '-NoProfile', '-NonInteractive', '-Command', script],
                            capture_output=True, timeout=25)
    check(result.returncode == 0 and result.stdout.strip() == b'closed',
          'Close Minecraft first. Cannot proceed if Java processes cannot be checked.')


def check_server(validation):
    run = validation.parent
    evidence = build_evidence.read_validation(validation, build_evidence.source_fingerprint(TD_ROOT), TD_ROOT)
    info = evidence['result']
    data = read(run / 'input-manifest.json')['sha256']
    check(all(data.get(k) == v for k, v in PINNED.items()), 'Server tested different add-on or BCC')
    check({'build/cubic-bench/bcc', 'build/cubic-bench/ready8'} <= set(info['diagnosticInputs']),
          'Server did not bind both mod inputs')
    result = read(run / info['receipt'])
    check(result['status'] == 'success' and result['seed'] == SEED and result['scale'] == 2
          and result['profile']['version'] == 5 and result['bcc'] and not result['streams']
          and result['measureFull'] == 64 and result['initialMeasuredFullCubes'] == 0
          and result['measuredFullCubes'] == 396 and result['surfaceCount'] == 16384
          and result['columnReopen'] == dict(columns=64, edited=8, standard=1),
          'Incomplete surface generation or storage verification')
    if '-PtdSurfaceOnly=true' not in info['command']:
        check(result['preserved'] and result['structureFull'] > 0 and result['descentFull'] > 0,
              'Incomplete server detail verification')
    check_log(run / 'launcher-output.txt')
    return evidence['sha256']


def check_log(path):
    log = path.read_text(encoding='utf8', errors='replace')
    check(log and not re.search(r'AccessDeniedException|ZipException|/FATAL|MixinApplyError|InvalidInjectionException',
                                log, re.I), f'Invalid log: {path.name}')


def check_voxy(folder, base):
    info = read(folder / 'voxy-build.json')
    patch = (folder / NAME).read_bytes()
    check(info['original'] == BASE == digest(base) and info['sha256'] == sha256(patch).hexdigest(),
          'Voxy build or original changed')
    java = ROOT.parent / 'Voxy-Neoforge.-1.21.1/src/main/java'
    check(info['sources'] == {c+'.java': digest(java / (c+'.java')) for c in CLASSES},
          'Voxy source differs from tested build')
    with ZipFile(base) as before, ZipFile(folder / NAME) as after:
        check(before.namelist() == after.namelist() and not after.testzip(), 'Invalid Voxy JAR')
        changed = [n for n in after.namelist() if before.read(n) != after.read(n)]
        check(info['changed'] == changed and all(c+'.class' in changed for c in CLASSES)
              and all(n.endswith('.class') and n[:-6].split('$')[0] in CLASSES for n in changed),
              'Unexpected Voxy change outside storage')
    return patch


def check_client(run, game, proposed):
    result = read(run / 'voxy-check.json')
    launch = read(run / 'launch-result.json')
    check(launch.get('exit_code') == 0 and not launch.get('timeout') and result['status'] == 'success'
          and not result['errors'] and all(result['checks'].values()) and not any(run.glob('crash-reports/*.txt')),
          'Unsuccessful client check')
    check_log(run / 'launcher.log')
    check_log(run / 'logs/latest.log')
    info = read(run / 'manifest.json')
    check(info['candidate'] and info['freshWorld'] and info['neoForge'] == '21.1.268' and info['seed'] == SEED
          and info['voxy'] == proposed[VOXY] and info['bridge'] == proposed[ADDON], 'Wrong client build')
    inputs = read(run / 'input-receipt.json')['files_sha256']
    active = {'mods/'+p.name: digest(p) for p in (game/'mods').glob('*.jar')}
    active.update({k: v for k, v in proposed.items() if k.startswith('mods/')})
    expected = {k: v for k, v in inputs.items() if k.startswith('mods/') and k.endswith('.jar')
                and k != 'mods/bclprobe.jar'}
    check(active == expected and active.get(TD) == TD_HASH, 'Active mod set differs from tested client')
    for key in [MODERN, CONFIG, 'config/voxy-client.toml', 'config/voxy-config.json', TD+'.onnx-receipt.properties']:
        check(inputs[key] == (proposed[key] if key in proposed else digest(game/key)), 'Changed input: '+key)
    sample = read(run / 'voxy-sample.json')
    far = read(run / 'voxy-far-cells.json')
    grid = {(x*16+8, z*16+8) for x in range(92,101) for z in range(-100,-91)}
    rows = {(r['x'], r['z']): r for r in sample['rows']}
    check(set(rows) == grid == {(r['x'], r['z']) for r in far} and len(far) == len(sample['rows']) == 81
          and sample['cubic'] and sample['alive'] and sample['supportCollision'] and sample['deepLoaded']
          and sample['seed'] == SEED and sample['dimension'] == 'bettercubiclod:terrain_diffusion_scale_2'
          and sample['nearMatches'] == sample['afterMatches'] == sample['unloaded'] == 81,
          'Incomplete Voxy check')
    for cell in far:
        row = rows[cell['x'], cell['z']]
        check(cell['y'] == row['y'] and cell['stored4'] == cell['live4'] == row['farStateId']
              and cell['stored0'] > 0 and max(cell['stored4'], cell['below4']) > 0,
              'Saved Voxy data missing or mismatched')
    return {n: digest(run/n) for n in ('manifest.json', 'input-receipt.json', 'launch-result.json',
                                       'voxy-check.json', 'voxy-sample.json', 'voxy-far-cells.json')}


def plan(game, validation, client):
    versions = {c['uid']: c.get('version') for c in read(game.parent/'mmc-pack.json')['components']}
    check(versions['net.minecraft'] == '1.21.1' and versions['net.neoforged'] == '21.1.268',
          'Different Minecraft or NeoForge version')
    server = check_server(validation)
    sidecar = dict(line.split('=', 1) for line in (game/(TD+'.onnx-receipt.properties')).read_text().splitlines()
                   if '=' in line)
    library = sidecar['libraryFile']
    check(sidecar['modFile'] == Path(TD).name and sidecar['modSha256'] == TD_HASH == digest(game/TD)
          and library == 'terrain-diffusion-onnxruntime-library-1.20.0-cuda+1.21.1.jar'
          and sidecar['librarySha256'] == digest(game/'mods'/library), 'TD or ONNX receipt mismatch')
    folder = game/BACKUP
    check(folder.absolute() == folder.resolve() and not os.path.lexists(folder/'.pending'),
          'Review redirected or interrupted backup before installing')
    previous = folder/'previous'
    installed = previous.is_dir()
    source = previous if installed else game
    check(current(source/VOXY) == BASE, 'Expected the original Voxy build')
    modern = (source/MODERN).read_bytes()
    check(not any(line.strip().startswith(b'mixin.perf.optimize_surface_rules') for line in modern.splitlines()),
          'Unexpected ModernFix override')
    cfg = json.dumps(dict(positionPacking='VANILLA', depthBelowSurface=-1), indent=2)
    files = {
        CONFIG: cfg.replace('\n', '\r\n').encode(),
        MODERN: modern + b'\nmixin.perf.optimize_surface_rules=false\n',
        VOXY: check_voxy(BENCH/'voxy-storage', source/VOXY),
        BCC: (BENCH/'bcc'/Path(BCC).name).read_bytes(),
        ADDON: (BENCH/'ready8'/Path(ADDON).name).read_bytes(),
    }
    after = {k: sha256(v).hexdigest() for k, v in files.items()}
    check(all(after[k] == v for k, v in PINNED.items()), 'BCC or add-on build changed')
    before = {k: current(game/k) for k in files}
    original = {CONFIG: None, MODERN: sha256(modern).hexdigest(), VOXY: BASE, BCC: None, ADDON: None}
    check(before == (after if installed else original), 'Existing installation differs. No changes made.')
    run = BENCH/'voxy4/runs'/client
    client_checks = check_client(run, game, after)
    receipt = dict(td=TD_HASH, before=original, after=after, validation=server, server=validation.parent.name,
                   client=client, checks=client_checks, voxyBuild=digest(BENCH/'voxy-storage/voxy-build.json'))
    if installed:
        check(read(previous/'receipt.json') == receipt, 'Unexpected backup or verification receipt')
    return files, receipt, installed


def save(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open('xb') as dst:
        dst.write(data)
        dst.flush()
        os.fsync(dst.fileno())
    check(current(path) == sha256(data).hexdigest(), 'Write verification failed: '+path.name)


def apply(game, files, receipt, closed=game_closed):
    # Same-volume stage. Keep the original Voxy and ModernFix, never move an active TD file.
    closed()
    pending = game/BACKUP/'.pending'
    pending.mkdir(parents=True)
    before, after = receipt['before'], receipt['after']
    touched = []
    try:
        save(pending/'receipt.json', json.dumps(receipt, indent=2).encode())
        for key, data in files.items():
            if before[key] is not None:
                save(pending/key, (game/key).read_bytes())
                check(current(pending/key) == before[key], 'Backup mismatch: '+key)
            save(pending/'new'/key, data)
            check(current(pending/'new'/key) == after[key], 'Wrong staged hash: '+key)
        closed()
        for key in files:
            dest = game/key
            check(current(dest) == before[key], 'Destination changed: '+key)
            src = pending/'new'/key
            if before[key] is None:
                src.rename(dest)  # On Windows this refuses an intervening new file.
            else:
                src.replace(dest)
            touched.append(key)
        check(all(current(game/k) == v for k, v in after.items()), 'Installed hashes differ')
        for name in ('mods', 'config', ''):
            (pending/'new'/name).rmdir()
        pending.rename(pending.parent/'previous')
    except BaseException:
        # On a recovery error leave the originals and the journal intact for manual review.
        for key in reversed(touched):
            dest = game/key
            check(current(dest) == after[key], 'Concurrent modification. Inspect '+str(pending))
            if before[key] is None:
                dest.unlink()
            else:
                restore = pending/('restore-'+dest.name)
                save(restore, (pending/key).read_bytes())
                check(current(restore) == before[key], 'Backup mismatch during rollback')
                restore.replace(dest)
            check(current(dest) == before[key], 'Rollback failed: '+key)
        # This directory was exclusively created by this invocation; remove only known files.
        for folder in (pending/'new', pending):
            for key in files:
                (folder/key).unlink(missing_ok=True)
            for name in ('mods', 'config'):
                if (folder/name).is_dir():
                    (folder/name).rmdir()
            if folder == pending:
                (folder/'receipt.json').unlink(missing_ok=True)
            if folder.is_dir():
                folder.rmdir()
        raise


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--validation', required=True, type=Path, help='Reviewed server validation-evidence.json')
    cli.add_argument('--client', required=True, help='Reviewed client run such as v6, after read_far.py')
    cli.add_argument('--apply', action='store_true')
    args = cli.parse_args()
    check(re.fullmatch('v[0-9]+', args.client), 'Invalid client run name')
    files, receipt, installed = plan(GAME, args.validation.resolve(), args.client)
    game_closed()
    if args.apply and not installed:
        apply(GAME, files, receipt)
        installed = True
    print(json.dumps(dict(installed=installed, hashes=receipt['after'], tdUnchanged=receipt['td'],
                          backup=BACKUP+'/previous' if installed else None), indent=2))


if __name__ == '__main__':
    main()
