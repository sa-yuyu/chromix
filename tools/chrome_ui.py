# Locate Chrome controls without the system UIAutomator CLI.
import re
import subprocess
import time

from device_adb import WRAPPER

PACKAGE = 'com.android.chrome'
VIEW = re.compile(r'\{[0-9a-f]+ ([VGI.])[^{}]*? (-?\d+),(-?\d+)-(-?\d+),(-?\d+)')


def buttons(dump, name):
    stack = []
    chrome = False
    for line in dump.splitlines():
        if line.lstrip().startswith('ACTIVITY '):
            chrome = line.lstrip().startswith('ACTIVITY ' + PACKAGE + '/')
            stack.clear()
        match = VIEW.search(line) if chrome else None
        if not match:
            continue
        indent = len(line) - len(line.lstrip())
        while stack and stack[-1][0] >= indent:
            stack.pop()
        x, y, right, bottom = map(int, match.groups()[1:])
        visible = match[1] == 'V' and right > x and bottom > y
        if stack:
            _, dx, dy, parent_visible = stack[-1]
            x, right = x + dx, right + dx
            y, bottom = y + dy, bottom + dy
            visible = visible and parent_visible
        stack.append((indent, x, y, visible))
        if visible and ' app:id/' + name + '}' in line:
            yield x, y, right, bottom


def shell(command):
    return subprocess.check_output([WRAPPER, 'shell', command], timeout=10, text=True)


def unobstructed():
    output = shell('dumpsys activity service SystemUIService | grep -E "(mHeadsUpPinnedMode|headsUpPinned)=" || true')
    flags = re.findall(r'\b(?:mHeadsUpPinnedMode|headsUpPinned)=(true|false)', output)
    return bool(flags) and 'true' not in flags


def fullscreen():
    tasks = shell('dumpsys activity activities')
    modes = [line for line in tasks.splitlines() if 'Task{' in line and 'mode=' in line
             and re.search(r'\bcom\.android\.chrome\b', line)]
    return bool(modes) and all('mode=fullscreen' in line for line in modes)


def tap(name, timeout=15):
    # Coordinates in activity dumps are window-local. Never use these in split screen.
    deadline = time.monotonic() + timeout
    previous = None
    while time.monotonic() < deadline:
        if not unobstructed():
            previous = None
            time.sleep(.3)
            continue
        dump = shell('dumpsys activity top -a')
        matches = list(buttons(dump, name))
        focus = re.findall(r'mCurrentFocus=Window\{(\w+) u0 com\.android\.chrome/[^}]+}',
                           shell('dumpsys window displays'))
        if len(focus) == len(matches) == 1 and dump.count('ACTIVITY ' + PACKAGE + '/') == 1:
            if previous == (focus, matches):
                x, y, right, bottom = matches[0]
                if min(x, y) >= 0 and fullscreen() and unobstructed():
                    shell(f'input tap {(x + right) // 2} {(y + bottom) // 2}')
                    return
            previous = focus, matches
        else:
            previous = None
        time.sleep(.2)
    raise RuntimeError('Chrome not focused or button unavailable: ' + name)
