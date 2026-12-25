import struct
import unittest

from chrome_candidates import download_candidate, page_candidates, page_diff, page_initializer


class DownloadCandidateTest(unittest.TestCase):
    def test_disagreeing_cleanup_and_missing_reference_check(self):
        # A backward branch to the release helper exercises signed BL decoding.
        entry, release = 0x3000, 0x1000
        code = {4: 0xd10143ff, 0x1c: 0xaa0303f5, 0x20: 0xaa0203f7,
                0x98: 0xf94006a8, 0xa0: 0x1a9f07e1, 0xac: 0xd63f0100,
                0x124: 0xf94006a8, 0x12c: 0x52800021, 0x138: 0xd63f0100}
        for site in (0xb4, 0x100, 0x140):
            code[site] = 0x94000000 | (((release - entry - site) // 4) & 0x3ffffff)
        helper = {0: 0xd503233f, 16: 0xf9400013, 0x34: 0x7100001f, 0x38: 0x5400036d,
                  0x3c: 0x7100041f, 0x44: 0xf9400a70, 0xa4: 0xd4200000, 0xa8: 0xd4400000}

        def matches(address, value, executable):
            return executable and helper.get(address - release) == int.from_bytes(value, 'little')

        def candidate(size=0x158):
            return download_candidate(code.get, size, entry, matches)

        self.assertEqual(candidate(), {'entry': hex(entry), 'release': hex(release)})
        self.assertIsNone(candidate(0x154))
        code[0x100] += 1
        self.assertIsNone(candidate())
        code[0x100] -= 1
        del helper[0x34]
        self.assertIsNone(candidate())


def sample(tagged, counted=False, alternate=False):
    data = bytearray(0x2000)

    def put(pos, *words):
        struct.pack_into('<' + 'I' * len(words), data, pos, *words)

    def call(pos, dest):
        put(pos, 0x94000000 | (((dest - pos) // 4) & 0x3ffffff))

    copy, alloc, site = 0x1200, 0x100, 0x900
    inner = 0x64 if counted else (0x68 if tagged else 0x58)
    entry = copy + inner + 0x44
    put(copy, 0xd503233f)
    put(copy + 0x1c, 0xa9007c1f, 0xf900081f, 0xf9400435 if counted else 0xf9400439)
    call(copy + inner, alloc)
    put(entry, 0x3940c109, 0x340000c9 if counted else 0x340000e9, 0xa9007c1f, 0xf900081f)
    put(entry + 16, 0xa9418901 if counted else 0xa9418d01, 0x8b030022)
    advance = entry + (28 if counted else 32)
    call(advance - 8, 0x1500)
    put(0x1500, 0xd503233f)
    put(advance - 4, 0x3900c338, 0x9100e2f7, 0xd10006b5 if counted else 0xeb17029f)
    put(advance + 56, 0x52800709, 0x9ac90d08, 0xf9000668)
    put(alloc, 0xd503233f)
    if tagged:
        put(alloc + 44, 0xaa0103f3, 0xaa0003f4)
        put(site, 0xd29e7ac1, 0x52800300, 0xf2a859c1, 0xf2daaa61, 0xf2f94421)
        put(site - 304 - 56, 0xf940927b, 0xb400109b, 0xf9400375)
    else:
        put(alloc + 44, 0xaa0003f3, 0xf94002c8)
        put(site, 0x52800300)
        put(site - 304 - 0x4b0, 0xf9409a7a, 0xb400109a, 0xf9400356)
    put(site - 304, 0xf9400768 if tagged else 0xf9400748, 0xb40001a8)
    put(site - 44, 0x9100e2b5)
    pos = site + (20 if tagged else 4)
    call(pos, alloc)
    put(pos + 4, 0xd10123a1, 0xaa0003f5, 0xd10123b7)
    if alternate:
        put(site - 364, 0xf9409277, 0xb4000ed7, 0xf94002f4)
        put(site - 308, 0xf94006e8, 0xb40001c8)
        put(site - 44, 0x9100e2f7)
        put(pos + 8, 0xaa0003f9, 0xd10123b4)
    call(pos + 16, copy)
    return data


def scan(data, flags=5):
    return page_candidates(data, [(0, 0x4000, len(data), flags)])


class PageCandidatesTest(unittest.TestCase):
    def test_abis_and_diff(self):
        old, new = scan(sample(False)), scan(sample(True))
        self.assertEqual(len(old), 1)
        self.assertEqual(len(new), 1)
        self.assertEqual(old[0]['allocate'], '0x4100')
        self.assertEqual(old[0]['allocation_tag'], '0x0')
        self.assertEqual(new[0]['allocation_tag'], '0xca21d55342cef3d6')
        diff = page_diff(dict(build_id='a', page_candidates=old), dict(page_candidates=new))
        self.assertEqual(diff['changes']['allocator'], ['SizeOnly', 'Tagged'])
        self.assertEqual(diff['changes']['state_cookie'], ['0x130', '0x120'])

    def test_page_initializer_for_both_allocators(self):
        for tagged, allocator, tag, state, inner in (
                (False, 'SizeOnly', '0x0', '0x130', 0x58),
                (True, 'Tagged', '0xca21d55342cef3d6', '0x120', 0x68)):
            with self.subTest(allocator=allocator):
                calls = []

                def signature(address, size, offsets):
                    self.assertEqual(size, max(offsets) + 4)
                    calls.append((address, offsets))
                    return hex(address)

                lines = page_initializer(scan(sample(tagged)), signature)
                self.assertEqual(len(calls), 6)
                self.assertEqual(calls[1], (0x4900, (0, 4, 8, 12, 16) if tagged else (0,)))
                self.assertEqual(calls[3], (0x4100, (0, 0x2c, 0x30)))
                self.assertEqual(calls[4], (0x5200, (0, 0x24, inner)))
                self.assertEqual(calls[5], (0x5200 + inner + 0x44, (0, 16, 24, 32, 96)))
                text = '\n'.join(lines)
                self.assertIn('.allocation_site = 0x4900,', text)
                self.assertIn(f'.state_cookie = {state},', text)
                self.assertIn(f'.allocator = PageAllocator::{allocator}, .allocation_tag = {tag}ULL,', text)
                self.assertIn('.enabled_key = {},', text)

    def test_counted_vector(self):
        for alternate in (True, False):
            data = sample(True, counted=True, alternate=alternate)
            candidates = scan(data)
            self.assertEqual(len(candidates), 1)
            self.assertEqual(candidates[0]['copy_entry'], '0x52a8')
            lines = page_initializer(candidates, lambda address, size, offsets: str(offsets))
            self.assertIn('        .copy_entry = (0, 16, 20, 28, 92),', lines)
            for index in (0x1264, 0x12b8, 0x12bc, 0x12c4, 0x12c8, 0x1304):
                bad = data.copy()
                bad[index] ^= 1
                self.assertFalse(scan(bad), hex(index))

    def test_missing_evidence(self):
        data = sample(True)
        self.assertFalse(scan(data, 4))
        self.assertFalse(scan(data[:0x1300]))
        for index in (0x100, 0x12c, 0x900, 0x914, 0x924, 0x1268, 0x12ac):
            bad = data.copy()
            bad[index] ^= 1
            self.assertFalse(scan(bad), hex(index))

    def test_ambiguous(self):
        data = sample(True)
        data[0x780:0x78c] = data[0x798:0x7a4]
        self.assertFalse(scan(data))
        for candidates in ([], scan(sample(True) + sample(False))):
            with self.assertRaises(ValueError):
                page_initializer(candidates, None)


if __name__ == '__main__':
    unittest.main()
