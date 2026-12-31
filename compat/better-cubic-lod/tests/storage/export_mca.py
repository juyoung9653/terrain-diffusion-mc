"""닫힌 월드의 열 정보를 새 폴더에 표준 MCA로 내보냅니다.

큐브 블록·엔티티·POI는 변환하지 않습니다. BCC와 별도 cubes 파일이 계속 필요합니다.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import struct
import tempfile
import zlib

from packed_columns import MARKER, MAX_COLUMN, check, column_status, groups, inflate, packed_regions, region_coords

SECTOR = 4096


def read_mca(path):
    """Read the exported zlib MCA, including oversized external payloads."""
    rx, rz = region_coords(path)
    size = path.stat().st_size
    check(size >= 2 * SECTOR and size % SECTOR == 0, f'Invalid size of {path}')
    with path.open('rb') as stream:
        offsets = struct.unpack('>1024I', stream.read(SECTOR))
        stamps = struct.unpack('>1024I', stream.read(SECTOR))
        used = {0, 1}
        for slot, entry in enumerate(offsets):
            if not entry:
                check(not stamps[slot], 'Timestamp on absent column')
                continue
            start, count = entry >> 8, entry & 255
            span = range(start, start + count)
            check(count and (start + count) * SECTOR <= size and used.isdisjoint(span), 'Invalid MCA sectors')
            used.update(span)
            pos = rx * 32 + slot % 32, rz * 32 + slot // 32
            stream.seek(start * SECTOR)
            length, codec = struct.unpack('>IB', stream.read(5))
            if codec == 130:
                check(count == 1 and length == 1, 'Invalid external record')
                data = (path.parent / f'c.{pos[0]}.{pos[1]}.mcc').read_bytes()
            else:
                check(codec == 2 and 1 < length <= count * SECTOR - 4, 'Invalid MCA record')
                data = stream.read(length - 1)
            yield pos, stamps[slot], inflate(data, MAX_COLUMN)
        check(len(used) * SECTOR == size, 'Unexpected unused output sectors')


def write_region(source, output):
    rx, rz = region_coords(source)
    path = output / f'r.{rx}.{rz}.mca'
    header = bytearray(2 * SECTOR)
    expected = {}
    with path.open('xb') as stream:
        stream.write(header)
        for _, _, values in groups(source):
            for (x, z), (stamp, raw) in values.items():
                column_status(raw, (x, z))
                check((x, z) not in expected, 'Duplicate column')
                expected[x, z] = stamp, hashlib.sha256(raw).digest()
                body = zlib.compress(raw, 6)
                start = stream.tell() // SECTOR
                count = (5 + len(body) + SECTOR - 1) // SECTOR
                codec = 2
                if count >= 256:
                    # Vanilla RegionFile stores only an external-stream stub.
                    with (output / f'c.{x}.{z}.mcc').open('xb') as external:
                        external.write(body)
                    codec, count, body = 130, 1, b''
                slot = z % 32 * 32 + x % 32
                struct.pack_into('>I', header, slot * 4, start * 256 + count)
                struct.pack_into('>I', header, SECTOR + slot * 4, stamp)
                stream.write(struct.pack('>IB', len(body) + 1, codec))
                stream.write(body)
                stream.write(bytes(count * SECTOR - 5 - len(body)))
        stream.seek(0)
        stream.write(header)
    total = len(expected)
    for pos, stamp, raw in read_mca(path):
        check(expected.pop(pos, None) == (stamp, hashlib.sha256(raw).digest()), f'MCA mismatch at {pos}')
    check(not expected, f'Missing exported columns in {path}')
    return total


def export(source, output):
    source = Path(source).resolve(strict=True)
    directory = source if (source / MARKER).is_file() else source / 'region'
    root = directory.parent if directory.name == 'region' else directory
    files = packed_regions(directory)
    check(files, 'No closed BCLC regions to export')
    output = Path(output)
    check(not output.is_symlink(), 'Destination must not be a symbolic link')
    output = output.resolve()
    check(not output.is_relative_to(root), 'Destination must be outside the source world')
    check(not output.exists() or (output.is_dir() and not any(output.iterdir())), 'Destination must be empty')
    before = {p: (p.stat().st_size, p.stat().st_mtime_ns) for p in files}
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent, prefix='.bcl-mca-') as tmp:
        stage = Path(tmp) / 'region'
        stage.mkdir()
        columns = sum(write_region(p, stage) for p in files)
        after = {p: (p.stat().st_size, p.stat().st_mtime_ns) for p in packed_regions(directory)}
        check(before == after, 'Source changed while exporting')
        external = len(list(stage.glob('*.mcc')))
        if not output.exists():
            stage.rename(output)
        else:
            check(not any(output.iterdir()), 'Destination changed while exporting')
            # Preserve the user's existing empty directory; never open a file for overwrite.
            for p in sorted(stage.iterdir()):
                with p.open('rb') as src, (output/p.name).open('xb') as dst:
                    shutil.copyfileobj(src, dst)
    return dict(regions=len(files), verifiedColumns=columns, externalFiles=external, output=str(output))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path, help='월드 또는 region 폴더')
    parser.add_argument('output', type=Path, help='새 폴더 또는 이미 존재하는 빈 폴더')
    args = parser.parse_args()
    print(json.dumps(export(args.source, args.output), ensure_ascii=False))
