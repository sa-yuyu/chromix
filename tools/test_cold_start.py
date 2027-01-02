"""Cold-start regression on a rooted test phone with Chromix active in Chrome.

Build with ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest and install
the matching Debug module. Run python3 tools/test_cold_start.py with Chrome and
userscripts enabled. Requires the approved device identity (see docs/DEVICE_TESTING.md).
The test force-stops Chrome and opens local test tabs in the regular profile.
"""

import argparse
from contextlib import ExitStack, contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
from device_adb import WRAPPER
from pathlib import Path
import queue
import re
import shlex
import subprocess
import threading
import time
from urllib.parse import parse_qs, urlsplit
import uuid


ROOT = Path(__file__).resolve().parents[1]
CHROME = "com.android.chrome"
DB = "/data/user/0/com.android.chrome/databases/chrome_userscripts.db"
TEST_APK = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"


def adb(*args, source=None):
    return subprocess.check_output([WRAPPER, *args],
                                   input=source, text=True, timeout=45).strip()


def stop(package=CHROME):
    adb("shell", "am", "force-stop", package)


def handler(path, events, document_gets, resources=None):
    class Site(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            url = urlsplit(self.path)
            mime = "text/html"
            if url.path == path:
                document_gets.append(time.monotonic_ns())
                body = b"""<!doctype html><script>
const first = window.chromixStart === 1;
setTimeout(() => fetch(location.pathname + '/report?' + new URLSearchParams({
    doc: performance.timeOrigin, first, count: document.documentElement.dataset.runs || 0,
    nav: performance.getEntriesByType('navigation')[0].type, starts: window.chromixStart || 0,
    control: window.control || 0, ad: window.admanager || 0, blocked: !!window.adError
})), 1500);
</script><body>Chromix cold start test</body>"""
                if resources is not None:
                    body += (f'<script src="{path}/control.js"></script>'
                             f'<script src="{path}/admanager.js" onerror="window.adError=true"></script>').encode()
            elif resources is not None and url.path in (path + "/control.js", path + "/admanager.js"):
                name = url.path.rsplit("/", 1)[1][:-3]
                resources.append(name)
                mime = "application/javascript"
                body = f"window.{name}=(window.{name}||0)+1;".encode()
            elif url.path == path + "/report":
                events.put(dict((k, v[0]) for k, v in parse_qs(url.query).items()))
                body = b"ok"
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", mime)
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

    return Site


def run_case(phase, helper, report, require_no_reload=False, check_filter=False):
    key = "chromix-cold-" + uuid.uuid4().hex
    path = "/" + key
    events = queue.Queue()
    with ExitStack() as cleanup:
        document_gets = []
        resources = []
        site = handler(path, events, document_gets, resources if check_filter else None)
        server = cleanup.enter_context(ThreadingHTTPServer(("127.0.0.1", 0), site))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        port = adb("reverse", "tcp:0", f"tcp:{server.server_port}")
        cleanup.callback(adb, "reverse", "--remove", "tcp:" + port)
        url = f"http://127.0.0.1:{port}{path}"
        early = phase == "document-start"
        source = (f"// ==UserScript==\n// @name {key}\n// @include {url}\n// @run-at {phase}\n"
                  f"// @inject-into {'page' if early else 'auto'}\n"
                  f"// @grant {'unsafeWindow' if early else 'none'}\n// ==/UserScript==\n")
        source += ("unsafeWindow.chromixStart = (unsafeWindow.chromixStart || 0) + 1;" if early else
                   "document.documentElement.dataset.runs = Number(document.documentElement.dataset.runs || 0) + 1;")
        stop()
        cleanup.callback(helper, "remove", key)
        cleanup.callback(stop)
        helper("install", key, source)
        from test_warm_navigation import close_pages
        cleanup.callback(close_pages, {url})
        for restore in (False, True):
            if restore:
                adb("shell", "input", "keyevent", "KEYCODE_HOME")
                time.sleep(1.3)
                stop()
            intent = (["-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"]
                      if restore else ["-a", "android.intent.action.VIEW", "-d", url])
            baseline = len(document_gets)
            resources.clear()
            launch = adb("shell", "am", "start", "-W", *intent, "-p", CHROME)
            row = {"phase": phase, "restore": restore, "cold": bool(re.search(r"LaunchState:\s+COLD", launch))}
            report.append(row)
            pages = []
            until = time.monotonic() + (7 if restore else 12)
            while time.monotonic() < until:
                try:
                    pages.append(events.get(timeout=max(0, until - time.monotonic())))
                except queue.Empty:
                    break
                if not restore:
                    break
            event = pages[-1] if pages else {}
            pid = adb("shell", "pidof", "-s", CHROME)
            logs = adb("shell", "logcat", "-d", "--pid=" + pid, "-s", "LSPosedFramework:I")
            timing = [line for line in logs.splitlines() if "STARTUP_" in line]
            sent = sum("STARTUP_RELOAD tab=" in line for line in timing)
            ack = sum("STARTUP_RELOAD_ACK " in line and "ok=true" in line for line in timing)
            row.update(pid=pid, pages=pages, timing=timing, documentGets=len(document_gets) - baseline)
            expected_nav = ("reload" if sent else "back_forward") if restore else "navigate"
            passed = (row["cold"]
                      and sent == ack and sent <= int(restore)
                      and len({page["doc"] for page in pages}) == len(pages)
                      and len(pages) <= 1 + sent and event.get("nav") == expected_nav
                      and (event.get("first") == "true" and event.get("starts") == "1"
                           if early else event.get("count") == "1"))
            if check_filter:
                row.update(controlGets=resources.count("control"), adGets=resources.count("admanager"))
                passed = (passed and resources == ["control"] and event.get("control") == "1"
                          and event.get("blocked") == "true" and event.get("ad") == "0")
            if require_no_reload:
                passed = passed and not sent and row["documentGets"] == 1 and len(pages) == 1
                if restore:
                    passed = passed and sum("STARTUP_RESTORE ready=true " in line for line in timing) == 1
            row["passed"] = bool(passed)
            print(phase, "restore" if restore else "external", "PASS" if passed else "FAIL", flush=True)


def ensure_test_apk():
    if not TEST_APK.is_file():
        raise FileNotFoundError(f"Missing test APK: {TEST_APK} (build with :app:assembleDebugAndroidTest)")
    want = hashlib.sha256(TEST_APK.read_bytes()).hexdigest()
    try:
        out = adb("shell", "pm", "path", "io.github.sa_yuyu.chromix.test")
        apk = out.splitlines()[0].removeprefix("package:").strip() if out else ""
    except subprocess.CalledProcessError:
        apk = ""
    if apk:
        got = adb("shell", "su", "-c", shlex.quote("sha256sum " + shlex.quote(apk) + " 2>/dev/null")).split()
        if not got or len(got[0]) != 64:
            raise RuntimeError('Could not verify test APK digest')
        if got[0] == want:
            return apk
    adb("install", "-r", str(TEST_APK))
    out = adb("shell", "pm", "path", "io.github.sa_yuyu.chromix.test")
    return out.splitlines()[0].removeprefix("package:").strip()


def install_fixture(package=CHROME):
    apk = ensure_test_apk()
    database = f"/data/user/0/{package}/databases/chrome_userscripts.db"
    uid = adb("shell", "su", "-c", shlex.quote("stat -c %u " + shlex.quote(database)))
    if not uid.isdecimal():
        raise RuntimeError("Could not determine Chrome database owner")

    def helper(op, key, source=None):
        command = shlex.join(["app_process", "/system/bin", "io.github.chromix.script.ColdStartFixture", database, op, key])
        return adb("shell", "-T", "su", uid, "-c", shlex.quote(f"CLASSPATH={shlex.quote(apk)} " + command), source=source)

    return helper


@contextmanager
def restore_previous_tab(helper):
    # Launcher restore needs the last tab, not a fresh homepage. Leave absent policies absent.
    key = "chromix-cold-" + uuid.uuid4().hex
    stop()
    original = helper("startup-get", key)
    if original not in ("0", "1"):
        raise RuntimeError("Could not read startup homepage policy")
    if original == "0":
        yield
        return
    try:
        helper("startup-off", key)
        if helper("startup-get", key) != "0":
            raise RuntimeError("Could not disable startup homepage")
        print("Temporarily disabled startup homepage", flush=True)
        yield
    finally:
        stop()
        helper("startup-on", key)
        if helper("startup-get", key) != original:
            raise RuntimeError("Could not restore startup homepage")
        print("Restored startup homepage", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rounds", type=int, default=1)
    parser.add_argument("--check-filter", action="store_true",
                        help="Require active filtering of admanager.js and one successful control.js")
    parser.add_argument("--require-no-reload", action="store_true",
                        help="Require one document GET, one page report and no startup reload")
    args = parser.parse_args()
    if args.rounds < 1:
        parser.error("--rounds must be positive")
    helper = install_fixture()
    output = ROOT / "build/reports/cold-start" / (uuid.uuid4().hex + ".json")
    output.parent.mkdir(parents=True, exist_ok=True)
    results = []
    try:
        with restore_previous_tab(helper):
            for _ in range(args.rounds):
                for phase in ("document-start", "document-idle"):
                    run_case(phase, helper, results, args.require_no_reload, args.check_filter)
    finally:
        output.write_text(json.dumps(results, indent=2) + "\n")
        print(output)
    return int(any(not row.get("passed") for row in results))


if __name__ == "__main__":
    raise SystemExit(main())
