"""Independent big-endian BCLC reader. The caller must exhaust each iterator."""
from pathlib import Path
import re
import struct
import zlib

MARKER = 'bcl-columns-v1.marker'
TAG = b'BCLC:1:4'
HEADER = 288
MAX_COLUMN = 16 << 20
MAX_GROUP = (64 << 20) + 128
SLOTS = struct.Struct('>iI')


def check(condition, message):
    if not condition:
        raise ValueError(message)


def region_coords(path):
    match = re.fullmatch(r'r\.(-?\d+)\.(-?\d+)\.(bclc|mca)', path.name)
    check(match, f'Invalid region name: {path}')
    x, z = map(int, match.groups()[:2])
    check(path.name == f'r.{x}.{z}.{match[3]}', f'Ambiguous region name: {path}')
    return x, z


def packed_regions(directory):
    directory = Path(directory)
    marker = directory / MARKER
    files = sorted(directory.glob('*.bclc'))
    if not marker.exists() and not files:
        return None
    check(marker.is_file() and marker.read_bytes().strip() == TAG, f'Invalid column marker in {directory}')
    check(not any(directory.glob('*.mca')) and not any(directory.glob('*.mcc')),
          f'Mixed packed and standard regions in {directory}')
    check(not any(directory.glob('*.pending')) and not any(directory.glob('*.saving')),
          f'Uncommitted writes in {directory}')
    for path in files:
        check(path.is_file() and not path.is_symlink(), f'Invalid region file: {path}')
        region_coords(path)
    return files


def inflate(data, limit, wbits=zlib.MAX_WBITS):
    stream = zlib.decompressobj(wbits)
    raw = stream.decompress(data, limit + 1)
    check(len(raw) <= limit and stream.eof and not stream.unused_data, 'Invalid compressed payload')
    return raw


def column_status(raw, pos):
    """Read only the root coordinates/status. Keep modified UTF-8 and mod tags opaque."""
    cursor = 0
    values = {}

    def take(n):
        nonlocal cursor
        check(0 <= n <= len(raw) - cursor, 'Truncated column NBT')
        cursor += n
        return cursor - n

    def number():
        return struct.unpack_from('>i', raw, take(4))[0]

    def string():
        n = struct.unpack_from('>H', raw, take(2))[0]
        start = take(n)
        return raw[start:start+n]

    def skip(tag, depth):
        check(depth <= 512, 'Column NBT too deep')
        if 1 <= tag <= 6:
            take((1, 2, 4, 8, 4, 8)[tag - 1])
        elif tag in (7, 11, 12):
            take(number() * {7: 1, 11: 4, 12: 8}[tag])
        elif tag == 8:
            string()
        elif tag == 9:
            child, count = raw[take(1)], number()
            check(0 <= count <= len(raw) - cursor, 'Invalid NBT list length')
            if 1 <= child <= 6:
                take(count * (1, 2, 4, 8, 4, 8)[child - 1])
            else:
                for _ in range(count):
                    skip(child, depth + 1)
        elif tag == 10:
            while (child := raw[take(1)]):
                key = string()
                if depth == 0 and key in (b'xPos', b'zPos', b'Status'):
                    check(key not in values and child == (8 if key == b'Status' else 3), 'Invalid chunk fields')
                    values[key] = string() if child == 8 else number()
                else:
                    skip(child, depth + 1)
        else:
            raise ValueError('Unknown NBT type')

    check(raw[take(1)] == 10, 'Expected a chunk NBT compound')
    string()
    skip(10, 0)
    check(cursor == len(raw) and (values.get(b'xPos'), values.get(b'zPos')) == pos
          and values.get(b'Status'), f'Invalid column NBT at {pos}')
    return values[b'Status'].decode('ascii')


def groups(path):
    """Yield (start, end, {(column X, column Z): (timestamp, original NBT)})."""
    rx, rz = region_coords(path)
    size = path.stat().st_size
    with path.open('rb') as fp:
        header = fp.read(HEADER)
        check(len(header) == HEADER, f'Truncated BCLC header: {path}')
        magic, version, x, z, index_crc, maximum, crc, reserved = struct.unpack_from('>4sIii4I', header)
        check((magic, version, x, z, reserved) == (b'BCLC', 1, rx, rz, 0)
              and index_crc == zlib.crc32(header[32:]) and crc == zlib.crc32(header[:24]),
              f'Invalid BCLC header: {path}')
        offsets = struct.unpack_from('>64I', header, 32)
        end = HEADER
        largest = 0
        for group, pos in enumerate(offsets):
            if not pos:
                continue
            check(pos == end and pos + 16 <= size, f'Invalid BCLC group offset in {path}')
            slot, length, unpacked, checksum = struct.unpack('>4I', fp.read(16))
            end = pos + 16 + length
            check(slot == group and 0 < length <= MAX_GROUP + (1 << 20)
                  and 128 <= unpacked <= MAX_GROUP and end <= size, f'Invalid BCLC group in {path}')
            data = fp.read(length)
            check(zlib.crc32(data) == checksum, f'Invalid BCLC group checksum in {path}')
            raw = inflate(data, unpacked)
            check(len(raw) == unpacked, f'BCLC group length mismatch in {path}')
            largest = max(largest, unpacked)
            values = {}
            offset = 128
            for i, (n, timestamp) in enumerate(SLOTS.iter_unpack(raw[:128])):
                if n == -1:
                    check(timestamp == 0, f'Timestamp on missing column in {path}')
                    continue
                check(0 < n <= MAX_COLUMN and offset + n <= unpacked, f'Invalid column length in {path}')
                cx = rx * 32 + group % 8 * 4 + i % 4
                cz = rz * 32 + group // 8 * 4 + i // 4
                values[cx, cz] = timestamp, raw[offset:offset + n]
                offset += n
            check(values and offset == unpacked, f'Invalid BCLC group payload in {path}')
            yield pos, end, values
        check(end == size and largest == maximum, f'BCLC trailing bytes or maximum mismatch: {path}')


def isolated_size(values):
    """Recompress the remaining subset of one group without unrelated neighbours."""
    header = bytearray(SLOTS.pack(-1, 0) * 16)
    payload = []
    for (x, z), (stamp, raw) in sorted(values.items(), key=lambda item: item[0][::-1]):
        slot = z % 4 * 4 + x % 4
        SLOTS.pack_into(header, slot * SLOTS.size, len(raw), stamp)
        payload.append(raw)
    return 16 + len(zlib.compress(header + b''.join(payload), 6))
