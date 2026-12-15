#!/usr/bin/env python3
"""Pin each device operation, including child scripts, to the approved phone."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys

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
    verify(real)
    os.environ['CHROMIX_REAL_ADB'] = real
    os.environ['ADB'] = WRAPPER
    return WRAPPER


def verify(adb):
    serial = os.environ.get('ANDROID_SERIAL', '')
    model = os.environ.get('CHROMIX_DEVICE_MODEL', '')
    digest = os.environ.get('CHROMIX_DEVICE_SHA256', '')
    if not serial or not model or hashlib.sha256(serial.encode()).hexdigest() != digest:
        raise RuntimeError('Require ANDROID_SERIAL and approved CHROMIX_DEVICE_MODEL / CHROMIX_DEVICE_SHA256')
    devices = subprocess.check_output([adb, 'devices', '-l'], text=True, timeout=10)
    matches = [line.split() for line in devices.splitlines() if line.split()[:1] == [serial]]
    if len(matches) != 1 or matches[0][1:2] != ['device'] or 'model:' + model not in matches[0][2:]:
        raise RuntimeError('Authorized test device unavailable or ambiguous')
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
