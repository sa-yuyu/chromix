import contextlib
import io
import struct
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from check_adblock_apk import check


class ApkContentsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.apk = Path(folder.name) / 'test.apk'
        main = Path(__file__).resolve().parents[1] / 'app/src/main'
        resources = main / 'resources'
        self.files = {str(p.relative_to(resources)): p.read_bytes()
                      for p in (resources / 'io/github/chromix').rglob('*.js')}
        for name in ('adblock-mpl', 'brave-scriptlets-gpl', 'violentmonkey'):
            path = f'assets/licenses/{name}.txt'
            self.files[path] = (main / path).read_bytes()
        for name in ('filter', 'devtools'):
            self.files[f'lib/arm64-v8a/libchromix_{name}.so'] = struct.pack(
                '<III8sI64s64s', 8, 132, 1, b'Android', 28, b'r27c', b'12479018')

    def verify(self):
        with ZipFile(self.apk, 'w') as apk:
            for name, data in self.files.items():
                apk.writestr(name, data)
        with contextlib.redirect_stdout(io.StringIO()):
            check(self.apk)

    def test_current_package(self):
        self.verify()

    def test_mixed_ndk_builds_are_rejected(self):
        name = 'lib/arm64-v8a/libchromix_filter.so'
        self.files[name] = self.files[name].replace(b'12479018', b'12345678')
        with self.assertRaisesRegex(SystemExit, 'NDK'):
            self.verify()

    def test_missing_or_changed_runtime_resources(self):
        for name in ('io/github/chromix/userscripts/gm.js', 'io/github/chromix/sandbox-safe.js',
                     'io/github/chromix/early-bootstrap.js', 'assets/licenses/violentmonkey.txt'):
            original = self.files.pop(name)
            with self.subTest(missing=name), self.assertRaisesRegex(SystemExit, name):
                self.verify()
            self.files[name] = b'outdated'
            with self.subTest(changed=name), self.assertRaisesRegex(SystemExit, name):
                self.verify()
            self.files[name] = original

    def test_obsolete_scripts_cannot_ship_alongside_the_runtime(self):
        for name in ('android-gm-bridge.js', 'violentmonkey/gm-api.js', 'adblock/engine.js'):
            path = 'io/github/chromix/' + name
            self.files[path] = b'obsolete'
            with self.subTest(name=name), self.assertRaisesRegex(SystemExit, name):
                self.verify()
            del self.files[path]
