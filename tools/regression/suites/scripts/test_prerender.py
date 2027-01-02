"""Opt-in Android NTP shortcut check. Only a positive activationStart counts."""
import json
import re
import time
import uuid
from xml.etree import ElementTree

from regression.pages import prepare_browser
from regression.plan import case
from regression.runner import Blocked, Failure, Uncovered


@case(id='scripts.documents.prerender', name='NTP Trending shortcut activation and reload',
      tags=['documents', 'prerender'], requires=['device', 'chrome', 'debug'], timeout=110,
      paths=['app/src/main/java/io/github/chromix/core/CdpPrerender.java',
             'app/src/main/java/io/github/chromix/script/ScriptEarlyRuntime.java',
             'app/src/main/java/io/github/chromix/adblock/AdBlockSession.java'])
def test_prerender(ctx):
    from test_cold_start import adb, CHROME
    address = 'https://github.com/trending'
    marker = 'cx' + uuid.uuid4().hex
    fixtures = []
    for stage in ('start', 'end'):
        # The test owns one new tab. Publish only its counters through the title.
        source = f"""// @include {address}
// @noframes
// @run-at document-{stage}
// @grant unsafeWindow
// ==/UserScript==
const key = '{marker}{stage}';
unsafeWindow[key] = (unsafeWindow[key] || 0) + 1;
"""
        if stage == 'end':
            source += """
setTimeout(() => {
  const nav = performance.getEntriesByType('navigation')[0];
  const data = [Number(nav.activationStart > 0), Number(nav.type === 'reload'),
                unsafeWindow.MARKERstart || 0, unsafeWindow.MARKERend || 0];
  document.title = 'MARKER' + data.join(',');
  if (nav.type !== 'reload') setTimeout(() => location.reload(), 1800);
}, 1600);
""".replace('MARKER', marker)
        fixtures.append((stage, source))
    pid, _, _, query = prepare_browser(ctx, fixtures)

    def pages():
        return {t['id']: t for t in json.loads(query('list')) if t.get('type') == 'page'}

    before = pages()
    adb('shell', 'input', 'keycombination', '113', '48')
    time.sleep(2)
    created = [key for key, target in pages().items() if key not in before
               and target.get('url') == 'chrome-native://newtab/' and key.isdecimal()]
    if len(created) != 1:
        raise Blocked('expected a fresh normal new tab')
    tab = created[0]

    def close():
        if tab in pages():
            query('close/'+tab)
            for _ in range(40):
                if tab not in pages():
                    return
                time.sleep(.1)
            raise Failure('test tab remained open')

    ctx.defer('new tab', close)
    path = '/sdcard/'+marker+'.xml'
    try:
        adb('shell', 'uiautomator', 'dump', path)
        tree = ElementTree.fromstring(adb('shell', 'cat', path))
    finally:
        adb('shell', 'rm', '-f', path)
    tiles = [v for v in tree.iter('node') if v.get('package') == CHROME and
             any(v.get(k, '').lower().startswith('trending') for k in ('text', 'content-desc'))]
    if not tiles:
        raise Blocked('requires the GitHub Trending shortcut in the regular Chrome profile')
    left, top, right, bottom = map(int, re.findall(r'\d+', tiles[0].get('bounds')))
    adb('shell', 'input', 'tap', str((left+right)//2), str((top+bottom)//2))
    reports = []
    until = time.monotonic() + 25
    while time.monotonic() < until:
        page = pages().get(tab, {})
        title = page.get('title', '')
        if page.get('url') == address and re.fullmatch(marker+r'[01],[01],\d+,\d+', title):
            row = list(map(int, title[len(marker):].split(',')))
            if not reports or reports[-1] != row:
                reports.append(row)
                if row[1]:
                    break
        time.sleep(.15)
    ctx.event('prerender', reports=reports)
    if adb('shell', 'pidof', '-s', CHROME) != pid:
        raise Failure('Chrome process changed')
    if reports == [[0, 0, 1, 1], [0, 1, 1, 1]]:
        raise Uncovered('shortcut took the ordinary navigation path')
    if reports != [[1, 0, 1, 1], [0, 1, 1, 1]]:
        raise Failure(f'activation or reload counters {reports}')
