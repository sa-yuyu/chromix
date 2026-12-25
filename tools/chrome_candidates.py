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


def page_candidates(data, segments):
    """Match known AttachToAgent clone shapes, never generic allocators alone."""
    results = []
    for offset, va, size, flags in segments:
        if flags & 5 != 5:
            continue
        end = offset + size

        def word(pos):
            if not offset <= pos <= end - 4:
                return 0
            return struct.unpack_from('<I', data, pos)[0]

        def target(pos):
            call = word(pos)
            if call >> 26 != 0x25:
                return -1
            return pos + (((call & 0x3ffffff) ^ 0x2000000) - 0x2000000) * 4

        # The allocation result is saved and the copy source passed on the stack.
        anchor = struct.pack('<I', 0xd10123a1)
        pos = offset
        while (pos := data.find(anchor, pos, end)) >= 0:
            call = pos + 12
            pos += 1
            if (va + call - offset) % 4:
                continue
            saved = word(call - 8), word(call - 4)
            alternate = saved == (0xaa0003f9, 0xd10123b4)
            if not alternate and saved != (0xaa0003f5, 0xd10123b7):
                continue
            allocate, copy = target(call - 16), target(call)
            counted = word(copy + 0x24) == 0xf9400435
            if (allocate == copy or word(allocate) != 0xd503233f or word(copy) != 0xd503233f
                    or word(copy + 0x1c) != 0xa9007c1f or word(copy + 0x20) != 0xf900081f
                    or (not counted and (alternate or word(copy + 0x24) != 0xf9400439))):
                continue
            tag = 0
            prologue = (word(allocate + 0x2c), word(allocate + 0x30))
            if not counted and word(call - 20) == 0x52800300 and prologue == (0xaa0003f3, 0xf94002c8):
                abi, site, inner = 'SizeOnly', call - 20, 0x58
            elif word(call - 32) == 0x52800300 and prologue == (0xaa0103f3, 0xaa0003f4):
                abi, site, inner = 'Tagged', call - 36, 0x64 if counted else 0x68
                # MOVZ/MOVK sequence for x1, interleaved with MOV w0, #24.
                chunks = [word(site + delta) for delta in (0, 8, 12, 16)]
                if [w & 0xffe0001f for w in chunks] != [0xd2800001, 0xf2a00001, 0xf2c00001, 0xf2e00001]:
                    continue
                tag = sum(((w >> 5) & 0xffff) << (16 * i) for i, w in enumerate(chunks))
                if not tag:
                    continue
            else:
                continue
            entry = copy + inner + 0x44
            advance = entry + (28 if counted else 32)
            value_copy = target(advance - 8)
            if (target(copy + inner) != allocate or word(entry) != 0x3940c109
                    or word(entry + 4) != (0x340000c9 if counted else 0x340000e9)
                    or word(entry + 8) != 0xa9007c1f or word(entry + 12) != 0xf900081f
                    or word(entry + 16) != (0xa9418901 if counted else 0xa9418d01)
                    or (not counted and word(entry + 20) != 0x8b030022)
                    or value_copy in (allocate, copy) or word(value_copy) != 0xd503233f
                    or word(advance - 4) != 0x3900c338 or word(advance) != 0x9100e2f7
                    or word(advance + 4) != (0xd10006b5 if counted else 0xeb17029f)
                    or word(advance + 56) != 0x52800709 or word(advance + 60) != 0x9ac90d08
                    or word(advance + 64) != 0xf9000668):
                continue
            stride = site - 44
            renderer = site - (308 if alternate else 304)
            if (word(stride) != (0x9100e2f7 if alternate else 0x9100e2b5)
                    or word(renderer) not in ((0xf94006e8,) if alternate else (0xf9400748, 0xf9400768))
                    or word(renderer + 4) != (0xb40001c8 if alternate else 0xb40001a8)):
                continue
            reg = (word(renderer) >> 5) & 31
            # Track the session cookie load into the register used for renderer_state.
            loads = [p for p in range(renderer - 0x600, renderer, 4)
                     if word(p) & 0xffc003ff == (0xf9400000 | (19 << 5) | reg)
                     and 0x80 <= ((word(p) >> 10) & 4095) * 8 <= 0x400
                     and word(p + 4) & 0xff00001f == (0xb4000000 | reg)
                     and word(p + 8) & 0xffffffe0 == (0xf9400000 | reg << 5)]
            if len(loads) != 1:
                continue
            cookie = loads[0]
            def address(p):
                return hex(va + p - offset)
            results.append(dict(cookie=address(cookie), renderer=address(renderer), stride=address(stride),
                                state_cookie=hex(((word(cookie) >> 10) & 4095) * 8), cookie_renderer_state='0x8',
                                allocation_site=address(site), copy_site=address(call - 16),
                                allocate=address(allocate), copy=address(copy), copy_entry=address(entry),
                                allocator=abi, allocation_tag=hex(tag)))
    return results


def page_initializer(candidates, signature):
    if len(candidates) != 1:
        raise ValueError(f'expected one Page clone candidate, found {len(candidates)}')
    p = candidates[0]
    def sig(name, *deltas):
        return signature(int(p[name], 16), max(deltas) + 4, deltas)
    cookie = int(p['cookie'], 16)
    loads = [int(p[key], 16) - cookie for key in ('renderer', 'stride')]
    alloc = (0,) if p['allocator'] == 'SizeOnly' else (0, 4, 8, 12, 16)
    inner = int(p['copy_entry'], 16) - int(p['copy'], 16) - 0x44
    entry_words = (0, 16, 20, 28, 92) if inner == 0x64 else (0, 16, 24, 32, 96)
    return ['    .page = {',
            f'        .cookie = {sig("cookie", 0, *loads)},',
            f'        .allocation_site = {sig("allocation_site", *alloc)},',
            f'        .copy_site = {sig("copy_site", 0, 16)},',
            f'        .allocate = {sig("allocate", 0, 0x2c, 0x30)},',
            f'        .copy = {sig("copy", 0, 0x24, inner)},',
            f'        .copy_entry = {sig("copy_entry", *entry_words)},',
            f'        .state_cookie = {p["state_cookie"]}, .cookie_renderer_state = {p["cookie_renderer_state"]},',
            f'        .allocator = PageAllocator::{p["allocator"]}, .allocation_tag = {p["allocation_tag"]}ULL,',
            '        .enabled_key = {}, // Verify the Blink field independently before use.',
            '    },']


def page_diff(reference, current):
    left, right = reference['page_candidates'], current['page_candidates']
    result = {'reference_build_id': reference['build_id'], 'counts': [len(left), len(right)]}
    if len(left) == len(right) == 1:
        result['changes'] = {k: [v, right[0][k]] for k, v in left[0].items() if v != right[0][k]}
    return result


def download_candidate(word, remaining, entry, matches):
    """Check both callback paths and require a common release target."""
    if remaining < 0x158:
        return None
    if word(0x1c) == 0xaa0303f6:
        if remaining < 0x174 or (word(0xdc), word(0xe0)) != (0xf9400408, 0xd63f0100):
            return None
        sites = (0xe8, 0x118, 0x15c)
        destroy = 0x3c
    elif word(0x1c) == 0xaa0303f5 and word(0x20) == 0xaa0203f7:
        if word(4) == 0xd10143ff:
            sites = (0xb4, 0x100, 0x140)
            load = 0x1c
        elif word(4) == 0xd10203ff and remaining >= 0x178:
            sites = (0xd8, 0x124, 0x160)
            load = 0x18
        else:
            return None
        for site, decision in ((sites[0], 0x1a9f07e1), (sites[2], 0x52800021)):
            if (word(site-load), word(site-load+8), word(site-8)) != (0xf94006a8, decision, 0xd63f0100):
                return None
        destroy = 0x44
    else:
        return None
    targets = set()
    for site in sites:
        call = word(site)
        if call >> 26 != 0x25:
            return None
        targets.add(entry + site + (((call & 0x3ffffff) ^ 0x2000000) - 0x2000000) * 4)
    if len(targets) != 1:
        return None
    release = targets.pop()
    required = {0: 0xd503233f, 16: 0xf9400013, destroy-8: 0x7100041f, destroy: 0xf9400a70}
    if destroy == 0x44:
        required.update({0x34: 0x7100001f, 0x38: 0x5400036d, 0xa4: 0xd4200000, 0xa8: 0xd4400000})
    if all(matches(release + pos, struct.pack('<I', value), True) for pos, value in required.items()):
        return {'entry': hex(entry), 'release': hex(release)}
    return None


def inspect(path, cpp=None):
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
                candidate = download_candidate(word, offset + size - start, entry, matches)
                if candidate:
                    download.append(candidate)
        digest = hashlib.sha256(data).hexdigest()
        if not cpp:
            return {'build_id': ids[0], 'sha256': digest,
                    'restore_candidates': restore, 'download_candidates': download,
                    'page_candidates': page_candidates(data, segments)}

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
        lines.extend(page_initializer(page_candidates(data, segments), signature))
        return '\n'.join(lines + ['},'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('libraries', type=Path, nargs='+')
    parser.add_argument('--cpp', choices=('page',),
                        help='emit a candidate Build initializer for Page restoration')
    args = parser.parse_args()
    try:
        records = [inspect(path, args.cpp) for path in args.libraries]
        if not args.cpp and len(records) > 1:
            for record in records[1:]:
                record['page_diff'] = page_diff(records[0], record)
    except (OSError, ValueError, struct.error, subprocess.CalledProcessError) as error:
        parser.error(str(error))
    print('\n'.join(records) if args.cpp else json.dumps(records, indent=2))
