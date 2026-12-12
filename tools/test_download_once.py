"""Interactive Chrome download regression. Run with the Debug module active.

ADB and ANDROID_SERIAL select the test phone. Use the default Download folder.
"""

from contextlib import ExitStack
from hashlib import sha256
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
import secrets
import subprocess
import threading
import time

import debug_settings


def adb(*args):
    return subprocess.check_output([os.environ.get('ADB', 'adb'), *args],
                                   text=True, timeout=20).strip()


def site(name, payload, requests, redirect_link=False):
    lock = threading.Lock()
    target = 'jump' if redirect_link else name
    page = ('<!doctype html><html translate="no"><meta name="viewport" content="width=device-width">'
            '<div style="height:220px"></div>'
            f'<p><a href="/{target}">Download {name}</a></p>').encode()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.path == '/':
                self.send_response(200)
                self.send_header('Content-Type', 'text/html; charset=utf-8')
                self.send_header('Content-Length', str(len(page)))
                self.send_header('Cache-Control', 'no-store')
                self.end_headers()
                self.wfile.write(page)
                return
            if self.path not in ('/jump', '/' + name):
                self.send_error(404)
                return
            with lock:
                redirect = self.path == '/jump'
                status = 302 if redirect else (410 if 200 in requests else 200)
                requests.append(status)
                print('GET', self.path, status, flush=True)
            self.send_response(status)
            if redirect:
                self.send_header('Location', '/' + name)
            elif status == 200:
                self.send_header('Content-Disposition', f'attachment; filename="{name}"')
                self.send_header('Content-Type', 'application/octet-stream')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(payload) if status == 200 else 0))
            self.end_headers()
            if status == 200:
                self.wfile.write(payload)

    return Handler


def check(case):
    name = f'attachment-{case}-{secrets.token_hex(8)}.bin'
    payload = secrets.token_bytes(4096)
    path = '/sdcard/Download/' + name
    requests = []
    expected = [302, 200] if case == 'redirect' else [200]

    def files():
        return [f for f in adb('shell', 'ls', '/sdcard/Download').splitlines()
                if f.startswith(name[:-4])]

    with ExitStack() as cleanup:
        handler = site(name, payload, requests, case == 'redirect')
        server = cleanup.enter_context(ThreadingHTTPServer(('127.0.0.1', 0), handler))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        port = str(server.server_port)
        adb('reverse', '--no-rebind', 'tcp:' + port, 'tcp:' + port)
        cleanup.callback(adb, 'reverse', '--remove', 'tcp:' + port)
        url = f'http://127.0.0.1:{port}/'
        adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', url, '-p', 'com.android.chrome')
        input(f'{case}: tap Download {name}, leave the chromix prompt open, then press Enter: ')
        if requests != expected or files():
            raise RuntimeError(f'{case}: unexpected state before confirmation: {requests}, {files()}')
        action = 'Cancel' if case == 'cancel' else 'Select Chrome and tap Download'
        input(f'{action}, then press Enter: ')
        deadline = time.monotonic() + 12
        while case != 'cancel' and requests == expected and name not in files() and time.monotonic() < deadline:
            time.sleep(.25)
        time.sleep(2)
        actual = files()
        if requests != expected or actual != ([] if case == 'cancel' else [name]):
            raise RuntimeError(f'{case}: requests={requests}, files={actual}')
        if case != 'cancel':
            digest = adb('shell', 'sha256sum', path).split()[0]
            if digest != sha256(payload).hexdigest():
                raise RuntimeError(f'{case}: incorrect file contents')
            print('SHA-256', digest)
            adb('shell', 'rm', path)
        print(case, 'PASS')


def main():
    key = 'chrome.confirmDownload'
    original = debug_settings.broadcast('get', key=key)['enabled']
    try:
        if not original:
            debug_settings.broadcast('set', 'true', key=key)
        for case in ('direct', 'redirect', 'cancel'):
            check(case)
    finally:
        if not original:
            debug_settings.broadcast('set', 'false', key=key)


if __name__ == '__main__':
    main()
