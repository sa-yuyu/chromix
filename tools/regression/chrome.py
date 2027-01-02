"""Bind local frame tests to the selected Android browser process."""
from http.client import HTTPConnection, HTTPException
import json
import re
import shlex
import time

from regression.runner import Blocked


def request(port, path, timeout):
    connection = HTTPConnection('127.0.0.1', int(port), timeout=timeout)
    try:
        connection.request('GET', '/json/' + path)
        response = connection.getresponse()
        if response.status != 200:
            raise HTTPException('DevTools request failed')
        return response.read()
    finally:
        connection.close()


class DevTools:
    def __init__(self, adb, package, version, event):
        self.adb, self.package, self.version, self.event = adb, package, version, event
        self._port = None

    def _listener(self):
        # pidof without -s rejects ambiguous processes. Only return socket metadata
        # from the device, never arbitrary paths from the browser's descriptor table.
        command = (f'pidof {shlex.quote(self.package)} && '
                   "grep ' @chrome_devtools_remote' /proc/net/unix; "
                   f"ls -l /proc/{self.pid}/fd | sed -n 's/^.* -> \\(socket:\\[[0-9]*\\]\\)$/\\1/p'")
        lines = self.adb('shell', 'su', '-c', shlex.quote(command)).splitlines()
        if not lines or lines[0] != self.pid:
            raise Blocked('Chrome process changed or ambiguous')
        owned = set(lines[1:])
        listeners = {}
        for line in lines[1:]:
            row = line.split()
            if len(row) == 8 and row[3:6] == ['00010000', '0001', '01']:
                listeners[row[7]] = row[6]
        for suffix in ('_' + self.pid, ''):
            name = 'chrome_devtools_remote' + suffix
            inode = listeners.get('@' + name)
            if inode and f'socket:[{inode}]' in owned:
                return name, inode
        return None

    def connect(self, pid):
        self.close()
        if not re.fullmatch('[1-9][0-9]*', pid):
            raise Blocked('invalid Chrome process')
        self.pid = pid
        for attempt in range(3):
            if attempt:
                time.sleep(.4)
            self.listener = self._listener()
            if not self.listener:
                continue
            name, _ = self.listener
            self._port = self.adb('forward', 'tcp:0', 'localabstract:' + name)
            try:
                try:
                    info = json.loads(request(self._port, 'version', 2))
                except (ConnectionError, HTTPException, ValueError):
                    self.close()
                    continue
                if (not isinstance(info, dict) or info.get('Browser') != 'Chrome/' + self.version
                        or info.get('Android-Package', self.package) != self.package
                        or self._listener() != self.listener):
                    raise Blocked('DevTools browser identity mismatch')
                self.event('devtools', package=self.package, version=self.version,
                           socket='pid' if name.endswith('_' + pid) else 'default')
                return
            except BaseException:
                self.close()
                raise
        raise Blocked('no verified DevTools listener for selected Chrome')

    @property
    def port(self):
        if self._port is None or self._listener() != self.listener:
            raise Blocked('DevTools listener changed')
        return self._port

    def __call__(self, path, timeout=5):
        return request(self.port, path, timeout)

    def close(self):
        if self._port is not None:
            self.adb('forward', '--remove', 'tcp:' + self._port)
            self._port = None
