"""Query a running Debug module on the verified test device."""

import argparse
import json
from device_adb import WRAPPER
import re
import subprocess
import time


def broadcast(op, value=None, timeout=15, key=None, *, package="com.android.chrome"):
    key = key or ("adblock.status" if op == "status" else "adblock.enabled")
    command = [WRAPPER, "shell", "am", "broadcast",
               "-p", package, "-a", "io.github.chromix.DEBUG_SETTINGS",
               "--es", "op", op, "--es", "key", key]
    if value is not None:
        command.extend(["--ez", "value", value])
    output = subprocess.check_output(command, text=True, timeout=timeout)
    match = re.search(r'^Broadcast completed: result=(-?\d+)(?:, data="(.*)")?$', output, re.M)
    if not match or match[1] != "-1":
        raise RuntimeError('Debug settings broadcast failed')
    reply = json.loads(match[2] or "null")
    if not isinstance(reply, dict) or not reply.get("instance"):
        raise RuntimeError("Missing module response")
    return reply


def wait_applied(receipt, timeout, *, package="com.android.chrome"):
    deadline = time.monotonic() + timeout
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RuntimeError("Timed out waiting for adblock settings to apply")
        status = broadcast("status", timeout=min(15, remaining), package=package)
        if receipt["instance"] != status["instance"]:
            raise RuntimeError("Chrome module restarted while waiting")
        if receipt["generation"] != status["targetGeneration"] or receipt["enabled"] != status["enabled"]:
            raise RuntimeError("Another configuration superseded this command")
        if status["error"] and not status["preparing"]:
            raise RuntimeError(status["error"])
        if (status["generation"] == receipt["generation"] and not status["preparing"]
                and (status["ready"] or not status["enabled"])):
            return status
        time.sleep(min(0.25, max(0, deadline - time.monotonic())))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("op", choices=("list", "get", "set", "status"))
    parser.add_argument("arguments", nargs="*", metavar="ARG", help="get [KEY] or set [KEY] true|false")
    parser.add_argument("--wait", action="store_true", help="wait until the requested setting takes effect")
    parser.add_argument("--timeout", type=int, metavar="SECONDS", help="wait limit (default: 60 seconds)")
    args = parser.parse_args()
    parts = args.arguments
    value = None
    if args.op == "set":
        if len(parts) not in (1, 2) or parts[-1] not in ("true", "false"):
            parser.error("set expects [KEY] true|false")
        value = parts.pop()
    if len(parts) > 1 or (parts and args.op not in ("set", "get")):
        parser.error("only get and set take a key")
    key = parts[0] if parts else None
    if key is not None and not re.fullmatch(r"[a-zA-Z]+\.[a-zA-Z]+", key):
        parser.error("invalid setting key")
    if args.wait and (args.op != "set" or key not in (None, "adblock.enabled")):
        parser.error("--wait requires set adblock.enabled")
    if args.timeout is not None and (not args.wait or args.timeout <= 0):
        parser.error("--timeout requires --wait and a positive number of seconds")
    try:
        reply = broadcast(args.op, value, key=key)
        if args.wait:
            reply = wait_applied(reply, args.timeout or 60)
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, RuntimeError) as error:
        parser.exit(1, f"{error}\n")
    print(json.dumps(reply, ensure_ascii=False))


if __name__ == "__main__":
    main()
