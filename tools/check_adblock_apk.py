"""Verify the production filtering backend and its page assets in an assembled APK."""

import sys
from zipfile import ZipFile


def check(path):
    page = "io/github/chromix/adblock/"
    required = {
        "lib/arm64-v8a/libchromix_filter.so",
        "lib/arm64-v8a/libchromix_devtools.so",
        "assets/licenses/adblock-mpl.txt",
        "assets/licenses/brave-scriptlets-gpl.txt",
        *(page + name for name in (
            "page.js", "cosmetic-runtime.js", "element-picker.js", "scriptlet-bootstrap.js",
        )),
    }
    retired = {
        "assets/licenses/ublock.txt", "assets/licenses/javascriptengine.txt",
        *(page + name for name in (
            "bundle.json", "engine.js", "public_suffix_list.dat",
            "redirect-resources.json", "redirect-selftest.js",
        )),
    }
    with ZipFile(path) as apk:
        names = set(apk.namelist())
        missing = sorted(required - names)
        stale = sorted(retired & names)
        if missing or stale:
            raise SystemExit(f"{path}: missing {missing}, retired {stale}")
    print(f"{path}: Rust filtering library and page assets verified")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit("Usage: check_adblock_apk.py APK [APK ...]")
    for filename in sys.argv[1:]:
        check(filename)
