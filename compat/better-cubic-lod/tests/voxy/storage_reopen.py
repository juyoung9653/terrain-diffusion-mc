"""Compare clean close and cross-version Voxy reads on copies. Does not launch Minecraft."""
from pathlib import Path
import argparse
import json
import shutil
import subprocess
import tempfile

from storage_costs import BENCH, VOXY, digest, files, setup, sources


def usage(path):
    sizes = {p.name: p.stat().st_size for p in path.iterdir() if p.is_file()}
    return dict(storage=sum(sizes.values()), wal=sum(v for k, v in sizes.items() if k.endswith('.log')),
                tables=sum(v for k, v in sizes.items() if k.endswith('.sst')))


def run(args, root):
    originals = dict(sources())
    before = {run: files(db) for run, db in originals.items()}
    jars = {'old': args.baseline.resolve(), 'new': args.candidate.resolve()}
    hashes = {key: digest(jar) for key, jar in jars.items()}
    if hashes['old'] == hashes['new'] or hashes['new'] != args.sha256:
        raise ValueError('Incorrect JAR pair')
    result = dict(jars=hashes, inputs=before, tests=[])
    (root / 'temporary-voxy-probe').touch()
    # Only disable the Minecraft configuration flags. Both JARs supply their real codec and DB.
    stub = root / 'VoxyCommon.java'
    stub.write_text('''package me.cortex.voxy.commonImpl;
public class VoxyCommon {
    public static boolean isVerificationFlagOn(String flag) { return false; }
    public static boolean isVerificationFlagOn(String flag, boolean value) { return value; }
}
''')
    commands = {}
    for label, jar in jars.items():
        dest = root / label
        dest.mkdir()
        commands[label] = setup(dest, jar, 'StorageReopen', stub)

    def phase(version, target, operation):
        tests = {name + '-' + target: dict(version=version, target=target, run=name, operation=operation)
                 for name in originals}
        for name, test in tests.items():
            if operation != 'read':
                shutil.copytree(originals[test['run']], root / name)
            test['before'] = usage(root / name)
        params = [f"{name}:{test['run']}:{operation}" for name, test in tests.items()]
        out = subprocess.check_output([*commands[version], *params], cwd=root, text=True)
        for line in out.splitlines():
            tag, name, *values = line.split()
            keys = {'close': ['closeNs'], 'records': ['sections', 'mappings', 'encodedBytes']}[tag]
            tests[name].update(zip(keys, map(int, values), strict=True))
        for name, test in tests.items():
            test['after'] = usage(root / name)
            if not test['sections'] or not test['closeNs'] or (version == 'new' and test['after']['wal']):
                raise ValueError('Incomplete or unflushed test ' + str(test))
            result['tests'].append(test)
            print(name, version, operation, test['encodedBytes'], test['after'], test['closeNs'], flush=True)

    phase('old', 'old-close', 'capture')
    phase('new', 'new-close', 'verify')
    phase('new', 'old-close', 'read')
    phase('old', 'new-close', 'read')
    for writer, reader in [('old', 'new'), ('new', 'old')]:
        phase(writer, writer + '-write', 'rewrite')
        phase(reader, writer + '-write', 'read')
    if before != {run: files(db) for run, db in originals.items()}:
        raise ValueError('Original database changed')
    for name in originals:
        rows = [r for r in result['tests'] if r['run'] == name]
        if rows[-1]['encodedBytes'] >= rows[0]['encodedBytes']:
            raise ValueError('No compression improvement in ' + name)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', type=Path, default=BENCH / 'voxy-storage/voxy-0.2.12-alpha.jar')
    parser.add_argument('--baseline', type=Path, default=VOXY)
    parser.add_argument('--sha256', required=True)
    with tempfile.TemporaryDirectory(dir=BENCH) as tmp:
        report = run(parser.parse_args(), Path(tmp))
    with tempfile.NamedTemporaryFile(mode='w', prefix='voxy-reopen-', suffix='.json', dir=BENCH, delete=False) as f:
        json.dump(report, f, indent=2)
        print(f.name)
