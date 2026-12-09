"""Query a running Debug module with adb. Use ANDROID_SERIAL to select a device."""

import argparse
import json
import os
import re
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("op", choices=("get", "set", "status"))
    parser.add_argument("value", nargs="?", choices=("true", "false"))
    args = parser.parse_args()
    if (args.op == "set") != (args.value is not None):
        parser.error("only set takes a value: true or false")

    key = "adblock.status" if args.op == "status" else "adblock.enabled"
    command = [os.environ.get("ADB", "adb"), "shell", "am", "broadcast",
               "-p", "com.android.chrome", "-a", "io.github.chromix.DEBUG_SETTINGS",
               "--es", "op", args.op, "--es", "key", key]
    if args.value is not None:
        command.extend(["--ez", "value", args.value])
    output = subprocess.check_output(command, text=True, timeout=15)
    match = re.search(r'^Broadcast completed: result=(-?\d+)(?:, data="(.*)")?$', output, re.M)
    if not match or match[1] != "-1":
        raise SystemExit(output.strip())
    reply = json.loads(match[2] or "null")
    if not isinstance(reply, dict) or not reply.get("instance"):
        raise SystemExit("Missing module response")
    print(json.dumps(reply, ensure_ascii=False))


if __name__ == "__main__":
    main()
