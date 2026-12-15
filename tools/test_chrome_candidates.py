import struct
import unittest

from chrome_candidates import page_candidates, page_diff, page_initializer


def sample(tagged):
    data = bytearray(0x2000)

    def put(pos, *words):
        struct.pack_into('<' + 'I' * len(words), data, pos, *words)

    def call(pos, dest):
        put(pos, 0x94000000 | (((dest - pos) // 4) & 0x3ffffff))

    copy, alloc, site = 0x1200, 0x100, 0x900
    inner = 0x68 if tagged else 0x58
    entry = copy + inner + 0x44
    put(copy, 0xd503233f)
    put(copy + 0x24, 0xf9400439)
    call(copy + inner, alloc)
    put(entry, 0x3940c109)
    put(entry + 16, 0xa9418d01)
    call(entry + 24, 0x1500)
    put(0x1500, 0xd503233f)
    put(entry + 32, 0x9100e2f7)
    put(entry + 96, 0xf9000668)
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
