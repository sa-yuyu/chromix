"""Verify only the randomized files created by a single GM.download run."""
import hashlib
import re

from regression.runner import Blocked, Failure


class DownloadFiles:
    def __init__(self, nonce, adb):
        if not re.fullmatch('[a-f0-9]{32}',nonce):
            raise ValueError('invalid download fixture ID')
        self.prefix = '/sdcard/Download/cx-' + nonce + '-'
        self.adb = adb
        pattern = bytes((i*31+7)&255 for i in range(256))
        large = hashlib.sha256()
        for _ in range(33):
            large.update(pattern*4096)
        large.update(pattern[:1])
        self.hashes = {suffix: hashlib.sha256(body).hexdigest() for suffix, body in {
            'file.txt': b'file sample', 'default.bin': b'A', 'uniquify.bin': b'A',
            'direct.bin': pattern*3072+pattern[:1], 'object.txt':'网页 Blob 下载 😀'.encode(),
            'data.txt':'data 下载 中文 😀'.encode(), 'http.json': b'{"ok":true}',
        }.items()}
        self.hashes['capacity.bin'] = large.hexdigest()

    def files(self):
        result = self.adb('shell', 'for f in '+self.prefix+'*; do if [ -f "$f" ]; then sha256sum "$f"; fi; done')
        return {path.removeprefix(self.prefix): digest for digest,path in
                (row.split(None,1) for row in result.splitlines())}

    def prepare(self,ctx):
        if self.files():
            raise Blocked('download fixture already exists')
        ctx.defer('download files', self.clean)

    def clean(self):
        self.adb('shell','rm -f '+self.prefix+'*')
        if self.files():
            raise Failure('download fixture not removed')

    def verify(self,ctx):
        actual = self.files()
        # MediaStore chooses the suffix. Require one distinct copy and the unchanged original.
        expected = dict(self.hashes)
        for policy in ('default', 'uniquify'):
            copies = [name for name in actual if name.startswith(policy) and name != policy + '.bin']
            if len(copies) == 1:
                expected[copies[0]] = hashlib.sha256(b'B').hexdigest()
        match = len(expected) == len(self.hashes) + 2 and actual == expected
        ctx.event('download_files', legacy='download_files', total=len(actual), ok=match)
        if not match:
            raise Failure('unexpected GM download contents or cancelled file')
