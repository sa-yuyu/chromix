// SPDX-License-Identifier: GPL-3.0-or-later
// Node 22.4+, running stable Chrome with Chromix enabled. No APK or settings changes.
// Requires the approved device identity (see docs/DEVICE_TESTING.md). Run from the repository root:
// node tools/test_adblock_network.mjs [--groups 6] [--tabs 4] [--cycles 5] [--rest 800]
import {execFileSync} from 'node:child_process';
import {once} from 'node:events';
import {mkdirSync, writeFileSync} from 'node:fs';
import http from 'node:http';
import {setTimeout as wait} from 'node:timers/promises';
import {parseArgs} from 'node:util';
import {fileURLToPath} from 'node:url';

const {values} = parseArgs({options: {
  groups: {type: 'string', default: '6'}, tabs: {type: 'string', default: '4'},
  cycles: {type: 'string', default: '5'}, rest: {type: 'string', default: '800'},
}});
const config = {};
for (const [key, value] of Object.entries(values)) {
  const limit = {groups: 100, tabs: 16, cycles: 100, rest: 10000}[key];
  if (!/^\d+$/.test(value) || +value > limit || (+value === 0 && key !== 'rest')) {
    throw Error(`Invalid --${key}`);
  }
  config[key] = +value;
}
const checkedAdb = fileURLToPath(new URL('./device_adb.py', import.meta.url));
if (!globalThis.WebSocket) throw Error('Use Node 22.4+');
function adb(...args) {
  return execFileSync(checkedAdb, args, {
    encoding: 'utf8', timeout: 15000, stdio: ['ignore', 'pipe', 'pipe'],
  }).trim();
}

const chrome = 'com.android.chrome';
const root = 'http://127.0.0.1:28519';
const started = Date.now();
const rows = new Map();
const report = {config, expected: config.groups * config.tabs * config.cycles, unattributed: 0, errors: []};
const output = `build/reports/functional/adblock-network-${started}.json`;
mkdirSync('build/reports/functional', {recursive: true});

// Keep the script paths unchanged: a query parameter can change the filtering rule.
const server = http.createServer((req, res) => {
  res.setHeader('Cache-Control', 'no-store');
  const [path, id] = req.url.split('?');
  const script = path === '/admanager.js' || path === '/control.js';
  const ref = req.headers.referer || '';
  const prefix = `${root}/main?`;
  const key = script ? (ref.startsWith(prefix) ? ref.slice(prefix.length) : '') : id;
  const row = rows.get(key);
  if (script) {
    const kind = path === '/admanager.js' ? 'ad' : 'control';
    if (row) row.get[kind]++;
    else report.unattributed++;
    res.setHeader('Content-Type', 'application/javascript');
    return res.end(`window.${kind} = (window.${kind} || 0) + 1;`);
  }
  res.setHeader('Content-Type', 'text/html');
  if (!row) return res.end();
  if (path === '/main') {
    row.get.main++;
    return res.end(`<title>${key}</title><iframe src="http://localhost:28519/middle?${key}"></iframe>` +
      '<script src="/control.js"></script><script src="/admanager.js"></script>');
  }
  if (path === '/middle') {
    row.get.middle++;
    return res.end(`<iframe src="${root}/inner?${key}"></iframe>`);
  }
  if (path === '/inner') row.get.inner++;
  res.end();
});

function observe(tab, method, p) {
  if (method === 'Page.frameNavigated' && !p.frame.parentId) {
    const row = tab.pages.get(p.frame.url);
    if (row) row.commitMs = Date.now() - row.start;
  } else if (method === 'Network.requestWillBeSent' && p.request.url === `${root}/admanager.js`) {
    const row = tab.pages.get(p.documentURL);
    if (!row) { report.unattributed++; return; }
    const event = {atMs: Date.now() - row.start};
    row.network.push(event);
    tab.requests.set(p.requestId, event);
  } else if (tab.requests.has(p.requestId)) {
    const event = tab.requests.get(p.requestId);
    if (method === 'Network.loadingFailed') {
      event.error = p.errorText.match(/^net::ERR_[A-Z_]+(?:\.Inspector)?/)?.[0] || 'other';
      if (p.blockedReason === 'inspector') event.inspector = true;
    }
    if (method === 'Network.responseReceived') event.status = p.response.status;
  }
}

let base;
const tabs = new Map();
async function devtools(path) {
  const response = await fetch(base + path, {signal: AbortSignal.timeout(5000)});
  if (!response.ok) throw Error('DevTools HTTP error');
  return response;
}
const list = async () => (await devtools('/json/list')).json();
async function openTab(index) {
  const url = `${root}/start-${started}-${index}`;
  const old = new Set((await list()).map(t => t.id));
  adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', url,
      '--ez', 'create_new_tab', 'true', '--es', 'com.android.browser.application_id',
      `chromix.${started}.${index}`, '-p', chrome);
  let target;
  for (let i = 0; i < 35 && !target; i++) {
    await wait(200);
    target = (await list()).find(t => t.url === url && !old.has(t.id));
  }
  if (!target) throw Error('Test tab missing');
  const tab = {pages: new Map(), requests: new Map()};
  tabs.set(target.id, tab);
  const ws = tab.ws = new WebSocket(target.webSocketDebuggerUrl);
  await once(ws, 'open', {signal: AbortSignal.timeout(5000)});
  const pending = new Map();
  let seq = 0;
  ws.onmessage = e => {
    const {id, result, method, params} = JSON.parse(e.data);
    if (id) pending.get(id)?.(result);
    else observe(tab, method, params);
  };
  tab.call = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq;
    const timeout = setTimeout(() => pending.get(id)?.(), 12000);
    pending.set(id, result => {
      pending.delete(id);
      clearTimeout(timeout);
      if (result) resolve(result);
      else reject(Error(method));
    });
    ws.send(JSON.stringify({id, method, params}));
  });
  if (report.traceCommit) await tab.call('Page.enable');
  await tab.call('Network.enable');
  return tab;
}

async function navigate(tab, id) {
  const row = {id, start: Date.now(), get: {main: 0, middle: 0, inner: 0, control: 0, ad: 0}, network: []};
  rows.set(id, row);
  const url = `${root}/main?${id}`;
  tab.pages.set(url, row);
  const {loaderId, errorText} = await tab.call('Page.navigate', {url});
  if (!loaderId || errorText) return;
  for (let i = 0; i < 32; i++) {
    await wait(250);
    const {result} = await tab.call('Runtime.evaluate', {returnByValue: true, expression:
      `location.href === '${url}' && document.readyState === 'complete' && ` +
      `({control: window.control || 0, ad: window.ad || 0})`});
    if (result?.value) {
      row.executed = result.value;
      row.elapsedMs = Date.now() - row.start;
      return;
    }
  }
}

function verdict(row) {
  if (row.get.ad || row.executed?.ad) return 'leaked';
  if (row.executed?.control !== 1 || ['main', 'middle', 'inner', 'control'].some(k => row.get[k] !== 1)) {
    return 'incomplete';
  }
  if (row.network.length !== 1) return 'inconclusive';
  const event = row.network[0];
  if (['net::ERR_BLOCKED_BY_CLIENT', 'net::ERR_BLOCKED_BY_CLIENT.Inspector'].includes(event.error)) return 'blocked';
  return event.status ? 'responseWithoutGet' : 'inconclusive';
}

async function closeTabs() {
  for (const [id, tab] of tabs) {
    tab.ws?.close();
    try { await devtools(`/json/close/${id}`); tabs.delete(id); }
    catch { report.errors.push('close tab'); }
  }
}

let forward, reverse, interrupted = false;
for (const signal of ['SIGTERM', 'SIGINT']) process.on(signal, () => { interrupted = true; });
let stage = 'preflight';
try {
  const pid = adb('shell', 'pidof', chrome);
  report.traceCommit = process.env.CHROMIX_TRACE_COMMIT === '1';
  for (const pkg of [chrome, 'io.github.sa_yuyu.chromix']) {
    const info = adb('shell', 'dumpsys', 'package', pkg);
    report[pkg] = info.match(/versionName=([\d.]+)/)?.[1];
  }
  stage = 'setup';
  server.listen(28519, '127.0.0.1');
  await once(server, 'listening');
  forward = adb('forward', 'tcp:0', 'localabstract:chrome_devtools_remote');
  base = `http://127.0.0.1:${forward}`;
  adb('reverse', '--no-rebind', 'tcp:28519', 'tcp:28519');
  reverse = true;
  const baseline = (await list()).length;
  for (let group = 1; group <= config.groups && !interrupted; group++) {
    stage = 'open';
    const groupTabs = [];
    for (let i = 1; i <= config.tabs && !interrupted; i++) groupTabs.push(await openTab(`${group}.${i}`));
    await wait(1000);
    stage = 'navigate';
    for (let cycle = 1; cycle <= config.cycles && !interrupted; cycle++) {
      const results = await Promise.allSettled(groupTabs.map((tab, i) => navigate(tab, `b${group}c${cycle}t${i+1}`)));
      if (results.some(r => r.status === 'rejected')) throw Error('CDP failed');
      await wait(config.rest);
    }
    await closeTabs();
    if (tabs.size) throw Error('cleanup failed');
    console.log(`group ${group}: ${rows.size} navigations, ${[...rows.values()].filter(r => verdict(r) === 'leaked').length} leaked`);
  }
  stage = 'verify';
  await wait(900);
  report.targetDelta = (await list()).length - baseline;
  report.stablePid = pid === adb('shell', 'pidof', chrome);
} catch {
  // ADB errors and CDP responses can include device identifiers and unrelated URLs.
  report.errors.push(stage);
} finally {
  await closeTabs();
  if (reverse) try { adb('reverse', '--remove', 'tcp:28519'); } catch { report.errors.push('reverse'); }
  if (forward) try { adb('forward', '--remove', `tcp:${forward}`); } catch { report.errors.push('forward'); }
  server.close();
  server.closeAllConnections();
  if (interrupted) report.errors.push('interrupted');
  report.unclosed = tabs.size;
  report.rows = [...rows.values()];
  report.totals = {};
  for (const row of report.rows) {
    row.verdict = verdict(row);
    report.totals[row.verdict] = (report.totals[row.verdict] || 0) + 1;
  }
  report.ok = !report.errors.length && !report.unattributed && !tabs.size && report.stablePid &&
    report.targetDelta === 0 && report.totals.blocked === report.expected && rows.size === report.expected;
  writeFileSync(output, JSON.stringify(report, null, 2) + '\n');
  console.log(output, report.totals, report.errors);
  if (!report.ok) process.exitCode = 1;
}
