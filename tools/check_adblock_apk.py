"""Check native libraries and compare packaged scripts and licenses with the checkout."""

from collections import Counter
from pathlib import Path
import struct
import sys
from zipfile import ZipFile


MAIN = Path(__file__).resolve().parents[1] / "app/src/main"
PREFIX = "io/github/chromix/"
SCRIPTS = (
    "userscripts/gm.js", "userscripts.js", "sandbox-safe.js", "sandbox-global.js", "script-port.js",
    "early-bootstrap.js", "url-pattern.js", "page-prim.js", "page-flush.js",
    "adblock/page.js", "adblock/cosmetic-runtime.js", "adblock/element-picker.js",
    "adblock/scriptlet-bootstrap.js",
)
LICENSES = ("adblock-mpl.txt", "brave-scriptlets-gpl.txt", "violentmonkey.txt",
            "libxposed-service.txt", "sora-editor.txt", "re2j.txt")
NATIVE = ("lib/arm64-v8a/libchromix_filter.so", "lib/arm64-v8a/libchromix_devtools.so")


def android_toolchain(data):
    # .note.android.ident records the target API, NDK release and build number.
    header = struct.pack("<III8s", 8, 132, 1, b"Android")
    offset = data.find(header)
    if offset < 0 or offset + len(header) + 132 > len(data):
        raise SystemExit("missing Android NDK identification")
    return struct.unpack_from("<I64s64s", data, offset + len(header))


def check(path):
    page = PREFIX + "adblock/"
    sources = {PREFIX + name: MAIN / "resources" / PREFIX / name for name in SCRIPTS}
    for name in LICENSES:
        asset = "assets/licenses/" + name
        sources[asset] = MAIN / asset
    required = {*NATIVE, *sources}
    retired = {
        "assets/licenses/ublock.txt", "assets/licenses/javascriptengine.txt",
        *(page + name for name in (
            "bundle.json", "engine.js", "public_suffix_list.dat",
            "redirect-resources.json", "redirect-selftest.js",
        )),
    }
    with ZipFile(path) as apk:
        counts = Counter(apk.namelist())
        missing = sorted(required - counts.keys())
        duplicates = sorted(name for name in required if counts[name] > 1)
        stale = sorted(name for name in counts if name in retired or
                       (name.startswith((PREFIX + "android-gm-", PREFIX + "violentmonkey/"))
                        and name.endswith(".js")))
        changed = sorted(name for name, source in sources.items()
                         if counts[name] == 1 and apk.read(name) != source.read_bytes())
        problems = [f"{label} {names}" for label, names in (
            ("missing", missing), ("duplicate", duplicates), ("retired", stale), ("changed", changed),
        ) if names]
        if problems:
            raise SystemExit(f"{path}: " + ", ".join(problems))
        if len({android_toolchain(apk.read(name)) for name in NATIVE}) != 1:
            raise SystemExit(f"{path}: native libraries use different Android API levels or NDK builds")
    print(f"{path}: native libraries present, {len(SCRIPTS)} scripts and {len(LICENSES)} licenses verified")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit("Usage: check_adblock_apk.py APK [APK ...]")
    for filename in sys.argv[1:]:
        check(filename)
