#!/usr/bin/env python3
"""Read-only compatibility check for local arm64 Chrome libraries."""
import argparse
import hashlib
import json
import mmap
from pathlib import Path
import re
import struct
import subprocess


def inspect(path, features=()):
    with path.open('rb') as source, mmap.mmap(source.fileno(), 0, access=mmap.ACCESS_READ) as data:
        if data[:6] != b'\x7fELF\x02\x01' or data[18:20] != b'\xb7\x00':
            raise ValueError('expected a little-endian AArch64 ELF64 library')
        notes = subprocess.check_output(['readelf', '-n', path.resolve()], text=True, env={'LC_ALL': 'C'})
        ids = re.findall(r'Build ID: ([0-9a-f]+)', notes)
        if len(ids) != 1:
            raise ValueError('expected exactly one ELF Build ID')
        table, = struct.unpack_from('<Q', data, 32)
        stride, count = struct.unpack_from('<HH', data, 54)
        segments = []
        for i in range(count):
            kind, flags, offset, va, _, size = struct.unpack_from('<II4Q', data, table + i * stride)
            if kind == 1 and offset + size <= len(data):
                segments.append((offset, va, size, flags))

        def matches(address, value, executable=False):
            for offset, va, size, flags in segments:
                if executable and not flags & 1:
                    continue
                if va <= address and address + len(value) <= va + size:
                    pos = offset + address - va
                    return data[pos:pos + len(value)] == value
            return False

        restore, download = [], []
        for offset, va, size, flags in segments:
            if not flags & 1:
                continue
            pos = offset
            while (pos := data.find(bytes.fromhex('3f2303d5'), pos, offset + size)) >= 0:
                start = pos
                pos += 4
                if start % 4 or start + 0xec > offset + size:
                    continue
                entry = va + start - offset

                def word(delta):
                    return struct.unpack_from('<I', data, start + delta)[0]

                # ADRP + ADD referencing the navigation metric, allowing layout drift.
                if word(0x18) == 0xaa0003f4:
                    for delta in range(0x80, 0xe0, 4):
                        adrp, add = word(delta), word(delta + 4)
                        if adrp & 0x9f00001f != 0x90000000 or add & 0xffc003ff != 0x91000000:
                            continue
                        pages = ((adrp >> 5 & 0x7ffff) << 2) | (adrp >> 29 & 3)
                        target = ((entry + delta) & ~4095) + ((pages ^ 0x100000) - 0x100000) * 4096
                        if matches(target + (add >> 10 & 4095), b'Navigation.LoadIfNecessaryType\0'):
                            restore.append({'entry': hex(entry), 'metric_ref': hex(delta)})
                if (word(0x1c), word(0xdc), word(0xe0)) != (0xaa0303f6, 0xf9400408, 0xd63f0100):
                    continue
                call = word(0xe8)
                if call >> 26 != 0x25:
                    continue
                release = entry + 0xe8 + (((call & 0x3ffffff) ^ 0x2000000) - 0x2000000) * 4
                if (matches(release, bytes.fromhex('3f2303d5'), True)
                        and matches(release + 16, bytes.fromhex('130040f9'), True)):
                    download.append({'entry': hex(entry), 'release': hex(release)})
        digest = hashlib.sha256(data).hexdigest()
        if not features:
            return {'build_id': ids[0], 'sha256': digest,
                    'restore_candidates': restore, 'download_candidates': download}

        def signature(entry, length, offsets):
            for offset, va, size, flags in segments:
                if flags & 1 and va <= entry and entry + length <= va + size:
                    words = []
                    for delta in offsets:
                        value, = struct.unpack_from('<I', data, offset + entry - va + delta)
                        if not value:
                            raise ValueError('empty signature word')
                        words.append(f'{{{delta:#x}, {value:#x}}}')
                    return f'{{{entry:#x}, {length:#x}, {{' + ', '.join(words) + '}}'
            raise ValueError('signature outside executable segment')

        lines = [f'// Candidate only. libchrome.so SHA-256: {digest}', '{', f'    .id = "{ids[0]}",']
        if 'restore' in features:
            if len(restore) != 1:
                raise ValueError(f'expected one restore candidate, found {len(restore)}')
            entry = int(restore[0]['entry'], 16)
            ref = int(restore[0]['metric_ref'], 16)
            sig = signature(entry, ref + 16, (0, 0x18, 0x78, ref, ref + 4))
            lines.append(f'    .restore = {sig},')
        if 'download' in features:
            if len(download) != 1:
                raise ValueError(f'expected one download pair, found {len(download)}')
            entry = int(download[0]['entry'], 16)
            release = int(download[0]['release'], 16)
            lines.append(f'    .download = {signature(entry, 0xec, (0, 0x1c, 0xdc, 0xe0, 0xe8))},')
            lines.append(f'    .release = {signature(release, 24, (0, 16))},')
        return '\n'.join(lines + ['},'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('libraries', type=Path, nargs='+')
    parser.add_argument('--cpp', action='append', choices=('restore', 'download'),
                        help='emit a candidate Build initializer for this feature (repeatable)')
    args = parser.parse_args()
    try:
        records = [inspect(path, args.cpp) for path in args.libraries]
    except (OSError, ValueError, struct.error, subprocess.CalledProcessError) as error:
        parser.error(str(error))
    print('\n'.join(records) if args.cpp else json.dumps(records, indent=2))
