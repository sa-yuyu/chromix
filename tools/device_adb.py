#!/usr/bin/env python3
"""Pin each device operation, including child scripts, to the approved phone."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

TEST_MODEL = '25060RK16C'
WRAPPER = str(Path(__file__).resolve())


def real_adb():
    explicit = os.environ.get('ADB')
    if explicit and os.path.realpath(shutil.which(explicit) or explicit) == WRAPPER:
        explicit = os.environ.get('CHROMIX_REAL_ADB')
    candidates = [explicit] if explicit else ['adb', *(
        str(Path(os.environ[key]) / 'platform-tools' / 'adb')
        for key in ('ANDROID_HOME', 'ANDROID_SDK_ROOT') if os.environ.get(key))]
    for candidate in candidates:
        found = shutil.which(candidate)
        if found and os.path.realpath(found) != WRAPPER:
            return os.path.abspath(found)
    raise FileNotFoundError('Could not locate adb (set ADB or install platform-tools)')


def discover_adb():
    real = real_adb()
    serial = verify(real)
    os.environ['CHROMIX_BOUND_SERIAL'] = serial
    os.environ['ANDROID_SERIAL'] = serial
    os.environ['CHROMIX_REAL_ADB'] = real
    os.environ['ADB'] = WRAPPER
    return WRAPPER


def verify(adb):
    devices = subprocess.check_output([adb, 'devices', '-l'], text=True, timeout=10)
    # Wireless adb service names may contain spaces, e.g. "lab (2)._adb-tls-connect._tcp".
    rows = devices.splitlines()
    matches = [line for line in rows if 'model:' + TEST_MODEL in line.split()]
    if len(matches) != 1:
        raise RuntimeError(f'Expected exactly one {TEST_MODEL}, found {len(matches)}')
    online = re.fullmatch(r'(.+?)\s+device(?:\s+\S+:\S*)+', matches[0].rstrip())
    if not online:
        raise RuntimeError(f'{TEST_MODEL} is not online')
    serial = online[1]
    if sum(line.startswith(serial) and line[len(serial):len(serial)+1].isspace() for line in rows) != 1:
        raise RuntimeError('Ambiguous adb target')
    # Bind only for this run. A new run resolves the model again after reconnecting.
    if os.environ.get('CHROMIX_BOUND_SERIAL', serial) != serial:
        raise RuntimeError('Test device connection changed; restart the run')
    return serial


def command(args):
    if not args or args[0] not in {'shell', 'install', 'uninstall', 'forward', 'reverse',
                                    'push', 'pull', 'logcat', 'exec-out', 'get-state'}:
        raise ValueError('Expected a supported device command, not an adb selector')
    if args[0] in ('forward', 'reverse') and '--remove-all' in args:
        raise ValueError('Refusing bulk removal of port mappings')
    real = real_adb()
    return [real, '-s', verify(real), *args]


if __name__ == '__main__':
    try:
        argv = command(sys.argv[1:])
        os.execv(argv[0], argv)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
