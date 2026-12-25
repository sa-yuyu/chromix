import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import vm from 'node:vm';
import { spawn } from 'node:child_process';
import { setTimeout as sleep } from 'node:timers/promises';
import { runGmBaseline } from './userscripts_baseline.mjs';

const REPO = path.resolve(import.meta.dirname, '..');
const RES_DIR = path.join(REPO, 'app/src/main/resources/io/github/chromix');

function readRes(rel) {
  return fs.readFileSync(path.join(RES_DIR, rel), 'utf8').trim();
}

function assertAscii(text, name) {
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    if (code > 0x7f) {
      throw new Error(`${name} contains non-ASCII char at index ${i}: U+${code.toString(16)}`);
    }
  }
}

function checkEarlyMatching() {
  const template = (name, key = 'testPrim') => readRes(name)
    .replaceAll('__PAGE_PRIM_KEY__', JSON.stringify(key))
    .replaceAll('__PAGE_STAGE_SECRET__', '"testStage"')
    .replaceAll('__WAKE_BINDING__', '""');
  for (const page of [false, true]) {
    const ctx = vm.createContext({ URL, Location: URL, Window: class {}, Performance: class {},
      location: new URL('https://example.test/'), performance: { timeOrigin: 1 }, runs: [] });
    vm.runInContext('window = top = globalThis', ctx);
    vm.runInContext(`
      const parse = JSON.parse;
      const snapshots = [];
      JSON.parse = text => {
        if (text.startsWith('{"stored":')) snapshots.push(text);
        return parse(text);
      };
    `, ctx);
    if (page) vm.runInContext(template('page-prim.js'), ctx);
    const install = (id, value, rule = '<all_urls>', excludeMatch = [], custom = []) => {
      const config = { id, info: { matches: [rule], includes: [], excludes: [], excludeMatches: excludeMatch },
        disabledSites: [], excludeMatch: custom, publicSuffixes: ' co.uk github.io *.ck !www.ck ' };
      const source = template('early-bootstrap.js', page ? 'testPrim' : id)
        .replaceAll('__PAGE_WORLD__', String(page))
        .replaceAll('__EARLY_MODE__', 'true')
        .replaceAll('__PLAIN_POPUP__', 'false')
        .replaceAll('__OPENED_WITH_OPENER__', 'false')
        .replaceAll('__ANNOUNCE__', '"test"')
        .replace('__URL_PATTERN__', 'null')
        .replace('__SCRIPT_CONFIG__', () => JSON.stringify(JSON.stringify(config)) + ','
          + JSON.stringify(JSON.stringify({ stored: value })))
        .replace('__RUNTIME__', '({start(){runs.push(parseJson(config.values).stored)}})');
      vm.runInContext(source, ctx);
    };
    install('first', 1);
    install('first', 2);
    const expected = [1];
    const cases = [
      ['example.co.uk', 'example.tld', true], ['example.xyz123', 'example.tld', true],
      ['example.github.io', 'example.tld', true], ['example.b.ck', 'example.tld', true],
      ['example.www.ck', 'example.tld', false], ['example.other.com', 'example.tld', false],
      ['sub.example.co.uk', '*.example.tld', true], ['sub.example.other.com', '*.example.tld', false],
      ['example.other.com', 'example.*', true], ['example.other.com', 'example*', true],
    ];
    for (const [i, [host, pattern, matches]] of cases.entries()) {
      ctx.location.href = 'https://' + host + '/';
      const id = 'match' + i;
      install(id, id, '*://' + pattern + '/*');
      if (matches) expected.push(id);
    }
    ctx.location.href = 'https://example.co.uk/';
    install('meta', 'meta', '<all_urls>', ['*://example.tld/*']);
    install('custom', 'custom', '<all_urls>', [], ['*://example.tld/*']);
    // Port matching (including IPv4, IPv6, default port, wildcard port, leading zeros)
    const portCases = [
      ['http://0.0.0.0:3000/app', 'http://0.0.0.0:3000/*', true],
      ['http://0.0.0.0:3001/app', 'http://0.0.0.0:3000/*', false],
      ['http://0.0.0.0:3000/app', 'http://0.0.0.0:03000/*', true],
      ['http://localhost:8080/x', '*://localhost:8080/*', true],
      ['http://[::1]:3000/test', 'http://[::1]:3000/*', true],
      ['http://[::1]:3001/test', 'http://[::1]:3000/*', false],
      ['https://example.test/', 'https://example.test:443/*', true],
      ['http://example.test/', 'http://example.test:80/*', true],
      ['http://example.test:8080/', 'http://example.test:*/*', true],
    ];
    for (const [i, [href, rule, matches]] of portCases.entries()) {
      ctx.location.href = href;
      const id = 'port' + i;
      install(id, id, rule);
      if (matches) expected.push(id);
    }
    // Lookahead JS regex exclusions (Bypass All Shortlinks)
    const googleExclude = '/^https?:\\/\\/(?!(www\\.google\\.com\\/(recaptcha\\/|url)|docs\\.google\\.com\\/|drive\\.google\\.com\\/)).*google\\..*/';
    const socialExclude = '/^https?:\\/\\/([a-z0-9]+\\.)*(facebook|instagram|tiktok)\\.com\\/(?!(flx\\/warn\\/|linkshim\\/|link\\/v2)).*/';
    const installJsRegex = (id, href, excludes, shouldRun) => {
      ctx.location.href = href;
      const jsRegexRules = Object.fromEntries(excludes.map(r => [r, true]));
      const config = { id, info: { matches: ['*://*/*'], includes: [], excludes, excludeMatches: [] },
        disabledSites: [], excludeMatch: [], regexPrograms: {}, jsRegexRules };
      const source = template('early-bootstrap.js', page ? 'testPrim' : id)
        .replaceAll('__PAGE_WORLD__', String(page))
        .replaceAll('__EARLY_MODE__', 'true')
        .replaceAll('__PLAIN_POPUP__', 'false')
        .replaceAll('__OPENED_WITH_OPENER__', 'false')
        .replaceAll('__ANNOUNCE__', '"test"')
        .replace('__URL_PATTERN__', 'null')
        .replace('__SCRIPT_CONFIG__', () => JSON.stringify(JSON.stringify(config)) + ','
          + JSON.stringify(JSON.stringify({ stored: id })))
        .replace('__RUNTIME__', '({start(){runs.push(parseJson(config.values).stored)}})');
      vm.runInContext(source, ctx);
      if (shouldRun) expected.push(id);
    };
    installJsRegex('sl1', 'https://www.google.com/search?q=1', [googleExclude], false);
    installJsRegex('sl2', 'https://www.google.com/recaptcha/api2', [googleExclude], true);
    installJsRegex('sl3', 'https://docs.google.com/document/d/1', [googleExclude], true);
    installJsRegex('sl4', 'https://www.facebook.com/home', [socialExclude], false);
    installJsRegex('sl5', 'https://www.facebook.com/flx/warn/?u=x', [socialExclude], true);
    // Missing jsRegexRules allowlist entry must still fail closed.
    ctx.location.href = 'https://example.test/';
    const failClosed = { id: 'slFail', info: { matches: ['*://*/*'], includes: [], excludes: [googleExclude], excludeMatches: [] },
      disabledSites: [], excludeMatch: [], regexPrograms: {} };
    vm.runInContext(template('early-bootstrap.js', page ? 'testPrim' : 'slFail')
      .replaceAll('__PAGE_WORLD__', String(page))
      .replaceAll('__EARLY_MODE__', 'true')
      .replaceAll('__PLAIN_POPUP__', 'false')
      .replaceAll('__OPENED_WITH_OPENER__', 'false')
      .replaceAll('__ANNOUNCE__', '"test"')
      .replace('__URL_PATTERN__', 'null')
      .replace('__SCRIPT_CONFIG__', () => JSON.stringify(JSON.stringify(failClosed)) + ','
        + JSON.stringify(JSON.stringify({ stored: 'slFail' })))
      .replace('__RUNTIME__', '({start(){runs.push(parseJson(config.values).stored)}})'), ctx);
    if (page) {
      install('second', 3);
      expected.push(3);
      vm.runInContext(template('page-flush.js'), ctx);
      vm.runInContext(template('page-flush.js'), ctx);
    }
    assert.deepEqual(ctx.runs, expected);
    assert.equal(vm.runInContext('snapshots.length', ctx), expected.length);
  }
}

function buildRuntime(configArgsExpr) {
  const userscripts = fs.readFileSync(path.join(RES_DIR, 'userscripts.js'), 'utf8');
  assertAscii(userscripts, 'userscripts.js');
  return userscripts
    .replace('__GM_BODY_LIMIT__', String(16 * 1024 * 1024))
    .replace('__GM_WIRE_LIMIT__', String(Math.ceil(16 * 1024 * 1024 / 3) * 4 + 512 * 1024))
    .replace('__SAFE_GLOBALS__', () => readRes('sandbox-safe.js'))
    .replace('__BODY_PORT__', () => readRes('script-port.js'))
    .replace('__GLOBAL_WRAPPER__', () => readRes('sandbox-global.js'))
    .replace('__GM_RUNTIME__', () => readRes('userscripts/gm.js'))
    .replace('__CONFIG__', () => configArgsExpr);
}

function createHarness({ readyState = 'loading', documentElement = null, body = null,
    userAgentData = { brands: [], mobile: false, platform: 'Android' }, pageGlobals = {} } = {}) {
  let state = readyState;
  let root = documentElement;
  let bodyNode = body;
  const appended = [];
  const listeners = new Map();
  const observers = [];
  let observerCount = 0;
  let listenerAddCount = 0;
  let runCount = 0;
  let lastSeenTag = null;

  class MockMutationObserver {
    constructor(cb) {
      this.cb = cb;
      this.observing = false;
      this.disconnected = false;
      observerCount++;
      observers.push(this);
    }
    observe(target, opts) {
      this.target = target;
      this.opts = opts;
      this.observing = true;
    }
    disconnect() {
      this.observing = false;
      this.disconnected = true;
    }
    trigger() {
      if (this.observing) this.cb([], this);
    }
  }

  class MockEvent { constructor(type) { this.type = type; } }
  class MockMouseEvent extends MockEvent {}
  class MockEventTarget {
    addEventListener(name, fn) {
      listenerAddCount++;
      if (!listeners.has(name)) listeners.set(name, new Set());
      listeners.get(name).add(fn);
    }
    removeEventListener(name, fn) {
      const set = listeners.get(name);
      if (set) set.delete(fn);
    }
    dispatchEvent(event) {
      for (const callback of [...(listeners.get(event.type) || [])]) callback.call(this, event);
      return true;
    }
  }
  class MockNode {
    appendChild(child) { appended.push(child); }
    set textContent(_) {}
  }
  class MockElement extends MockNode { setAttribute() {} }
  class MockDocument extends MockNode {
    createElement(tag) { return { tagName: tag }; }
    querySelector(sel) { return sel === 'body' ? bodyNode : null; }
  }
  class MockDOMParser { parseFromString() { return {}; } }

  const doc = new MockDocument();
  doc.hidden = false;
  doc.location = { href: 'https://example.test/app' };
  doc.defaultView = null;
  Object.defineProperty(doc, 'readyState', { get: () => state, configurable: true });
  Object.defineProperty(doc, 'documentElement', { get: () => root, configurable: true });
  Object.defineProperty(doc, 'body', { get: () => bodyNode, configurable: true });
  Object.defineProperty(doc, 'head', { get: () => null, configurable: true });

  const ctxObj = Object.create(MockEventTarget.prototype);
  Object.assign(ctxObj, {
    Event: MockEvent,
    MouseEvent: MockMouseEvent,
    EventTarget: MockEventTarget,
    Node: MockNode,
    Element: MockElement,
    Document: MockDocument,
    DOMParser: MockDOMParser,
    MutationObserver: MockMutationObserver,
    URL, URLSearchParams, Blob, File, FormData, Response, Headers,
    TextEncoder, TextDecoder, AbortController, ReadableStream, ReadableStreamDefaultReader, performance, fetch,
    atob, btoa,
    document: doc,
    location: doc.location,
    navigator: { userAgent: 'ChromeTest', ...(userAgentData ? { userAgentData } : {}) },
    ...pageGlobals,
    console: { log() {}, error() {}, warn() {} },
    setTimeout,
    clearTimeout,
    __onScriptRun(tag) {
      runCount++;
      lastSeenTag = tag;
    },
  });
  const ctx = vm.createContext(ctxObj);
  ctx.globalThis = ctx;
  ctx.window = ctx;
  ctx.self = ctx;
  doc.defaultView = ctx;

  function runScript(early = true, { runAt = 'document-start', grants = ['none'], realm = 'content', waitForDom = true,
      resources = {}, declarations = [], enabled = true, injectInto = '', values = {}, valueEdits,
      source = 'globalThis.__onScriptRun(document.documentElement ? document.documentElement.tagName : "NULL");' } = {}) {
    const token = 'vm-token';
    const script = {
      id: 'ds-test',
      uuid: 'ds-test',
      runAt,
      grants,
      meta: `// @name DS\n// @run-at ${runAt}`,
      info: { name: 'DS', version: '1.0', grant: grants, injectInto, resources: declarations }, resources,
      requires: [],
      source,
      values: grants.some(name => /^GM[_.]((get|set|delete)Values?|listValues|(add|remove)ValueChangeListener)$/.test(name))
        ? JSON.stringify(values) : undefined,
      valueEdits: JSON.stringify(valueEdits),
    };
    const cfg = `"k", "${token}", ${JSON.stringify(enabled ? [script] : [])}, "0.4.108", "android", { __proto__: null, realm: ${JSON.stringify(realm)}, early: ${early}, waitForDom: ${waitForDom}, wake: () => {} }`;
    const rt = vm.runInContext(buildRuntime(cfg), ctx);
    let acknowledged, lastBatch;
    return {
      exchange(replies = [], changes = {}) {
        const batch = rt.exchange(token, replies, changes, acknowledged);
        acknowledged = batch.batch;
        lastBatch = batch;
        return Array.from(batch.requests, ({ id, op }) => ({ id, op }));
      },
      command: (key, script = 'ds-test') => rt.command(script, key),
      readUpload: (id, offset, length, owner = 'ds-test') => rt.readUpload(token, owner, id, offset, length),
      requestData: () => lastBatch.requests.map(item => item.data),
      errors: () => Array.from(lastBatch.errors, ({ category, count }) => [category, count]),
      logCount: () => lastBatch.logs.length,
      snapshot: menuLimit => rt.snapshot(token, menuLimit).scripts[0],
    };
  }

  return {
    createNode: () => new MockNode(),
    setRoot: r => { root = r; },
    setBody: b => { bodyNode = b; },
    setReadyState: s => { state = s; },
    flushObservers: () => { for (const o of observers) o.trigger(); },
    firePageHide: () => {
      for (const fn of [...(listeners.get('pagehide') || [])]) fn(new MockEvent());
    },
    fireDOMContentLoaded: () => {
      const fns = [...(listeners.get('DOMContentLoaded') || [])];
      for (const fn of fns) fn(new MockEvent());
    },
    counts: () => ({
      runCount,
      appendedCount: appended.length,
      lastSeenTag,
      observerCount,
      activeObservers: observers.filter(o => o.observing).length,
      listenerAddCount,
      hideListeners: listeners.get('pagehide')?.size || 0,
      dclListeners: (listeners.get('DOMContentLoaded') || new Set()).size,
    }),
    runScript,
    context: ctx,
  };
}

async function runVmTests() {
  // 1. Delayed documentElement creation during loading
  {
    const h = createHarness({ readyState: 'loading', documentElement: null });
    const res = h.runScript(true);
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().activeObservers, 1);
    assert.equal(h.counts().dclListeners, 1);
    h.setRoot({ tagName: 'HTML' });
    h.flushObservers();
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 1);
    assert.equal(h.counts().lastSeenTag, 'HTML');
    assert.equal(h.counts().activeObservers, 0);
    assert.equal(h.counts().dclListeners, 0);
    assert.equal(st.status, 'injected');
    assert.equal(st.error, '');
  }

  // 2. documentElement already present at install()
  {
    const h = createHarness({ readyState: 'loading', documentElement: { tagName: 'HTML' } });
    const res = h.runScript(true);
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 1);
    assert.equal(h.counts().lastSeenTag, 'HTML');
    assert.equal(h.counts().observerCount, 0);
    assert.equal(h.counts().listenerAddCount, 0);
    assert.equal(st.status, 'injected');
    assert.equal(st.error, '');
  }

  // 3. P2: DOMContentLoaded fires while documentElement is still null -> stop waiting cleanly, do NOT run
  {
    const h = createHarness({ readyState: 'loading', documentElement: null });
    const res = h.runScript(true);
    assert.equal(h.counts().activeObservers, 1);
    assert.equal(h.counts().dclListeners, 1);
    h.setReadyState('interactive');
    h.fireDOMContentLoaded();
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().activeObservers, 0);
    assert.equal(h.counts().dclListeners, 0);
    assert.equal(st.status, 'pending');
    assert.equal(st.error, '');
  }

  // 4. P2: Document already interactive or complete with null documentElement at install() -> do NOT run or leak listeners
  for (const rs of ['interactive', 'complete']) {
    const h = createHarness({ readyState: rs, documentElement: null });
    const res = h.runScript(true);
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().observerCount, 0);
    assert.equal(h.counts().listenerAddCount, 0);
    assert.equal(st.status, 'pending');
    assert.equal(st.error, '');
  }

  // 5. P2: Root inserted and removed before MutationObserver runs, then DOMContentLoaded ends with null root
  {
    const h = createHarness({ readyState: 'loading', documentElement: null });
    const res = h.runScript(true);
    h.setRoot({ tagName: 'HTML' });
    h.setRoot(null);
    h.flushObservers();
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().activeObservers, 1);
    assert.equal(h.counts().dclListeners, 1);
    h.setReadyState('complete');
    h.fireDOMContentLoaded();
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().activeObservers, 0);
    assert.equal(h.counts().dclListeners, 0);
    assert.equal(st.status, 'pending');
    assert.equal(st.error, '');
  }

  // 6. documentElement becomes present right before DOMContentLoaded (without prior observer callback)
  {
    const h = createHarness({ readyState: 'loading', documentElement: null });
    const res = h.runScript(true);
    h.setRoot({ tagName: 'svg' });
    h.setReadyState('interactive');
    h.fireDOMContentLoaded();
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 1);
    assert.equal(h.counts().lastSeenTag, 'svg');
    assert.equal(h.counts().activeObservers, 0);
    assert.equal(h.counts().dclListeners, 0);
    assert.equal(st.status, 'injected');
  }

  // 7. document-start without execution.early fails closed
  {
    const h = createHarness({ readyState: 'loading', documentElement: { tagName: 'HTML' } });
    const res = h.runScript(false);
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 0);
    assert.equal(st.status, 'error');
    assert.ok(st.error.includes('document-start'));
  }

  // 8. document-body delayed body during loading -> runs once and cleans up
  {
    const h = createHarness({ readyState: 'loading', documentElement: { tagName: 'HTML' }, body: null });
    const res = h.runScript(true, { runAt: 'document-body' });
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().activeObservers, 1);
    assert.equal(h.counts().dclListeners, 1);
    h.setBody({ tagName: 'BODY' });
    h.flushObservers();
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 1);
    assert.equal(h.counts().activeObservers, 0);
    assert.equal(h.counts().dclListeners, 0);
    assert.equal(st.status, 'injected');
  }

  // 9. document-body on SVG/bodyless doc when DOMContentLoaded fires -> cleans up without running
  {
    const h = createHarness({ readyState: 'loading', documentElement: { tagName: 'svg' }, body: null });
    const res = h.runScript(true, { runAt: 'document-body' });
    assert.equal(h.counts().activeObservers, 1);
    assert.equal(h.counts().dclListeners, 1);
    h.setReadyState('interactive');
    h.fireDOMContentLoaded();
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().activeObservers, 0);
    assert.equal(h.counts().dclListeners, 0);
    assert.equal(st.status, 'pending');
    assert.equal(st.error, '');
  }

  // 10. document-body when already complete and bodyless -> never registers observer or listener
  {
    const h = createHarness({ readyState: 'complete', documentElement: { tagName: 'svg' }, body: null });
    const res = h.runScript(true, { runAt: 'document-body' });
    const st = res.snapshot();
    assert.equal(h.counts().runCount, 0);
    assert.equal(h.counts().observerCount, 0);
    assert.equal(h.counts().listenerAddCount, 0);
    assert.equal(st.status, 'pending');
    assert.equal(st.error, '');
  }

  // 11. GM_addStyle (appendElement) on rootless loading doc cleans up observer when DOMContentLoaded fires
  {
    const hImmediate = createHarness({ readyState: 'loading', documentElement: null, body: null });
    hImmediate.setRoot(hImmediate.createNode());
    const immediateRes = hImmediate.runScript(true, {
      runAt: 'document-start',
      grants: ['GM_addStyle'],
      source: 'GM_addStyle("body{color:red}");',
    });
    assert.equal(immediateRes.snapshot().status, 'injected');
    assert.equal(hImmediate.counts().appendedCount, 1);

    const hRootless = createHarness({ readyState: 'loading', documentElement: null, body: null });
    hRootless.setRoot(hRootless.createNode());
    const rootlessRes = hRootless.runScript(true, {
      runAt: 'document-start',
      grants: ['GM_addStyle'],
      source: 'setTimeout(() => GM_addStyle("body{color:red}"), 0);',
    });
    assert.equal(rootlessRes.snapshot().status, 'injected');
    hRootless.setRoot(null);
    await new Promise(resolve => setTimeout(resolve, 20));
    assert.equal(hRootless.counts().observerCount, 1);
    assert.equal(hRootless.counts().activeObservers, 1);
    assert.equal(hRootless.counts().dclListeners, 1);
    hRootless.setReadyState('interactive');
    hRootless.fireDOMContentLoaded();
    assert.equal(hRootless.counts().activeObservers, 0);
    assert.equal(hRootless.counts().dclListeners, 0);
    assert.equal(hRootless.counts().appendedCount, 0);
  }

  for (const runAt of ['document-end', 'document-idle']) {
    const h = createHarness();
    const res = h.runScript(false, { runAt, grants: [] });
    assert.equal(h.counts().runCount, 0);
    h.setReadyState('interactive');
    h.fireDOMContentLoaded();
    assert.equal(h.counts().runCount, runAt === 'document-end' ? 1 : 0);
    await sleep(0);
    assert.equal(res.snapshot().error, '');
    assert.equal(h.counts().runCount, 1);
  }

  // Deferred registration still requests DOM readiness. Also cover the no-wait control.
  for (const readyState of ['interactive', 'complete']) {
    for (const runAt of ['document-end', 'document-idle']) {
      for (const waitForDom of [true, false]) {
        const h = createHarness({ readyState });
        const res = h.runScript(false, { runAt, waitForDom, grants: [] });
        assert.equal(h.counts().runCount, runAt === 'document-end' ? 1 : 0);
        h.fireDOMContentLoaded();
        await sleep(0);
        assert.equal(res.snapshot().error, '');
        assert.equal(h.counts().runCount, 1);
      }
    }
  }
  for (const realm of ['content', 'page']) {
    for (const grants of [[], ['GM_getValue'], ['unsafeWindow'], ['none']]) {
      const h = createHarness({ readyState: 'complete' });
      const res = h.runScript(realm === 'page', {
        runAt: 'document-end', realm, grants,
        source: `__onScriptRun([GM_info.injectInto, typeof unsafeWindow === 'undefined' ? 'none'
          : unsafeWindow === globalThis ? 'wrapped' : unsafeWindow.document === document ? 'realm' : 'wrong',
          typeof GM_getValue, typeof GM_setValue].join(':'));`,
      });
      assert.equal(res.snapshot().error, '');
      const expected = grants.includes('none') ? 'none' : 'realm';
      const getter = grants.includes('GM_getValue') ? 'function' : 'undefined';
      assert.equal(h.counts().lastSeenTag, `${realm}:${expected}:${getter}:undefined`);
    }
  }
  for (const realm of ['content', 'page']) {
    const h = createHarness({ readyState: 'complete' });
    const grants = ['GM_getTab', 'GM_getTabs', 'GM_saveTab', 'GM.getTab', 'GM.getTabs', 'GM.saveTab', 'GM_getResourceUrl'];
    const res = h.runScript(realm === 'page', { realm, runAt: 'document-end', grants,
      source: '__onScriptRun([' + grants.map(key => 'typeof ' + key).join(',') + '].join());' });
    assert.equal(h.counts().lastSeenTag, grants.map(() => 'undefined').join());
    assert.deepEqual(res.exchange(), []);
  }
  // Compare the synchronous and asynchronous API spellings used by VM scripts.
  {
    const h = createHarness({ readyState: 'complete' });
    const res = h.runScript(false, {
      runAt: 'document-end', grants: ['GM_getValue', 'GM.getValue', 'GM.getValues',
        'GM.addValueChangeListener', 'GM.removeValueChangeListener',
        'GM.registerMenuCommand', 'GM.unregisterMenuCommand'],
      source: `
        const id = GM.addValueChangeListener('x', () => {});
        if (typeof id !== 'string' || GM.removeValueChangeListener(id) !== undefined) throw Error('listener');
        const caption = GM.registerMenuCommand('item', () => {});
        if (caption !== 'item' || GM.registerMenuCommand('item', () => {}) !== caption) throw Error('menu');
        GM.unregisterMenuCommand(caption);
        const value = GM.getValue('missing', 4);
        if (GM_getValue('missing', 3) !== 3 || typeof value.then !== 'function') throw Error('storage');
        Promise.all([value, GM.getValues({ missing: 5 })]).then(([a, b]) => __onScriptRun(a + b.missing));
      `,
    });
    await sleep(0);
    assert.equal(res.snapshot().error, '');
    assert.equal(h.counts().lastSeenTag, 9);
    assert.equal(res.snapshot().menus.length, 0);
  }
  {
    const h = createHarness({ readyState: 'complete' });
    const url = 'data:text/plain;base64,aGVsbG8=';
    const res = h.runScript(false, {
      runAt: 'document-end', grants: ['GM_getResourceURL', 'GM.getResourceUrl', 'GM.getResourceURL', 'GM.getResourceText'],
      declarations: [{ name: 'inline', url }],
      resources: { inline: { text: 'hello', url: 'data:text/plain;base64,aGVsbG8=', inline: true } },
      source: `
        const sync = GM_getResourceURL('inline');
        if (GM.getResourceText('inline') !== 'hello' || GM.getResourceURL('inline', false) !== sync ||
            GM_getResourceURL('unknown') !== undefined) throw Error('resource');
        GM.getResourceUrl('inline').then(value => __onScriptRun(value === sync ? value : 'wrong'));
      `,
    });
    await sleep(0);
    assert.equal(res.snapshot().error, '');
    assert.equal(h.counts().lastSeenTag, url);
  }
  console.log('PASS vm timing, unsafeWindow, GM storage, menus and resource aliases');
}

class CDPClient {
  constructor(wsUrl) {
    this.ws = new WebSocket(wsUrl);
    this.nextId = 1;
    this.pending = new Map();
    this.events = [];
    this.openPromise = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('CDP connection timeout')), 8000);
      this.ws.addEventListener('open', () => { clearTimeout(timer); resolve(); }, { once: true });
      const disconnected = () => {
        clearTimeout(timer);
        const error = new Error('CDP connection closed');
        reject(error);
        for (const entry of this.pending.values()) entry.reject(error);
        this.pending.clear();
      };
      this.ws.addEventListener('error', disconnected, { once: true });
      this.ws.addEventListener('close', disconnected, { once: true });
    });
    this.ws.addEventListener('message', ev => {
      const msg = JSON.parse(String(ev.data));
      if (msg.id) {
        const entry = this.pending.get(msg.id);
        if (entry) {
          this.pending.delete(msg.id);
          if (msg.error) entry.reject(new Error(JSON.stringify(msg.error)));
          else entry.resolve(msg.result);
        }
      } else {
        this.events.push(msg);
      }
    });
  }
  async connect() { await this.openPromise; }
  send(method, params = {}, sessionId = undefined) {
    const id = this.nextId++;
    const payload = sessionId ? { id, method, params, sessionId } : { id, method, params };
    if (this.ws.readyState !== WebSocket.OPEN) throw new Error('CDP unavailable');
    let timer;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      timer = setTimeout(() => reject(new Error(`CDP timeout: ${method}`)), 10000);
      this.ws.send(JSON.stringify(payload));
    }).finally(() => { clearTimeout(timer); this.pending.delete(id); });
  }
  async waitForEvent(method, sessionId = undefined, timeoutMs = 8000) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
      const idx = this.events.findIndex(e => e.method === method && (!sessionId || e.sessionId === sessionId));
      if (idx >= 0) return this.events.splice(idx, 1)[0];
      await sleep(20);
    }
    throw new Error(`Timed out waiting for ${method}`);
  }
  drainEvents(method, sessionId = undefined) {
    const kept = [], matched = [];
    for (const e of this.events) {
      if (e.method === method && (!sessionId || e.sessionId === sessionId)) matched.push(e);
      else kept.push(e);
    }
    this.events = kept;
    return matched;
  }
  close() { this.ws.close(); }
}

function startServer() {
  const server = http.createServer((req, res) => {
    const urlPath = (req.url || '/').split('?')[0];
    if (urlPath === '/ext.js') {
      res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8' });
      res.end('window.__order = window.__order || []; window.__order.push("external:ok");');
      return;
    }
    if (urlPath === '/bare.html') {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end('<script>window.__order = window.__order || []; window.__order.push("inline:" + Boolean(document.documentElement));</script>');
      return;
    }
    if (urlPath === '/external.html') {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end('<!doctype html><html><head><script src="/ext.js"></script></head><body><script>window.__order.push("inline_after_ext");</script></body></html>');
      return;
    }
    if (urlPath === '/csp.html') {
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Content-Security-Policy': "script-src 'self'; object-src 'none';"
      });
      res.end('<!doctype html><html><body><div>csp</div></body></html>');
      return;
    }
    if (urlPath === '/svg.html') {
      res.writeHead(200, { 'Content-Type': 'image/svg+xml; charset=utf-8' });
      res.end('<svg xmlns="http://www.w3.org/2000/svg"><script><![CDATA[window.__order = window.__order || []; window.__order.push("svg_script");]]></script></svg>');
      return;
    }
    if (urlPath === '/empty.html') {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end('');
      return;
    }
    if (urlPath === '/plain.txt') {
      res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('hello plain');
      return;
    }
    res.writeHead(404);
    res.end('not found');
  });
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => resolve(server));
  });
}

async function runChromeTests() {
  const server = await startServer();
  let userDataDir, chrome, cdp;
  try {
  const baseUrl = `http://127.0.0.1:${server.address().port}`;
  userDataDir = fs.mkdtempSync('/tmp/chromix-timing-');
  chrome = spawn('google-chrome', [
    '--headless=new',
    '--no-sandbox',
    '--disable-gpu',
    '--remote-debugging-port=0',
    `--user-data-dir=${userDataDir}`,
    'about:blank'
  ], { stdio: ['ignore', 'ignore', 'pipe'] });

  let wsUrl;
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Chrome startup timeout')), 10000);
    chrome.once('error', err => { clearTimeout(timer); reject(err); });
    chrome.once('exit', () => { clearTimeout(timer); reject(new Error('Chrome exited')); });
    let buf = '';
    chrome.stderr.on('data', chunk => {
      buf += chunk.toString();
      const m = buf.match(/DevTools listening on (ws:\/\/[^\s]+)/);
      if (m) { wsUrl = m[1]; clearTimeout(timer); resolve(); }
    });
  });

    cdp = new CDPClient(wsUrl);
    await cdp.connect();
    const { targetId } = await cdp.send('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: true });
    await cdp.send('Page.enable', {}, sessionId);
    await cdp.send('Runtime.enable', {}, sessionId);

    cdp.drainEvents('Page.loadEventFired', sessionId);
    await cdp.send('Page.navigate', { url: baseUrl + '/empty.html' }, sessionId);
    await cdp.waitForEvent('Page.loadEventFired', sessionId);
    const scriptlet = readRes('adblock/scriptlet-bootstrap.js')
      .replace('__CONFIG__', JSON.stringify({ enabled: true, key: '__cxTest', host: '127.0.0.1', disabledSites: [] }))
      .replace('__PROGRAM__', 'window.testRan = (window.testRan || 0) + 1;');
    const check = await cdp.send('Runtime.evaluate', {
      expression: ` (async () => {
        ${readRes('adblock/element-picker.js')}
        ${readRes('adblock/cosmetic-runtime.js')}
        ${scriptlet}
        ${scriptlet}
        if (window.testRan !== 1 || !Object.isFrozen(window.__cxTest)
            || Reflect.deleteProperty(window, '__cxTest')) throw Error('scriptlet state');
        const frame = document.createElement('iframe');
        frame.id = 'sub';
        const label = document.createElement('div');
        label.id = 'same';
        document.body.append(label, frame);
        frame.contentDocument.body.innerHTML = '<div id="same"></div>';
        const picker = new ElementPicker({document, documentId:'doc', save: async () => ({saved:true})});
        picker.start();
        let rejected = false;
        try { picker.select(frame.contentDocument.querySelector('#same')); } catch { rejected = true; }
        if (!rejected) throw Error('foreign node accepted');
        picker.select(frame);
        await picker.preview();
        if (getComputedStyle(frame).display !== 'none' || getComputedStyle(label).display === 'none')
          throw Error('wrong preview document');
        frame.remove();
        rejected = false;
        try { await picker.commit(); } catch { rejected = true; }
        if (!rejected) throw Error('detached node saved');
        picker.cancel();
        const other = document.createElement('div');
        other.id = 'other';
        document.body.append(other);
        picker.start();
        picker.select(label);
        label.id = 'moved';
        other.id = 'same';
        const mustReject = async (action, name) => {
          try { await action(); } catch { return; }
          throw Error(name);
        };
        const group = document.createElement('section');
        group.id = 'group';
        group.innerHTML = '<div id="row"><span></span><span id="leaf"></span></div>';
        document.body.append(group);
        const leaf = group.querySelector('#leaf');
        const pathPicker = new ElementPicker({document, documentId:'doc', save: async ({selector}) =>
          ({saved:true,selector})});
        pathPicker.start();
        pathPicker.select(leaf);
        if (pathPicker.state.canGoBack) throw Error('unexpected selection history');
        pathPicker.selectParent();
        pathPicker.selectParent();
        if (!pathPicker.state.canGoBack || pathPicker.state.canSelectParent) throw Error('wrong hierarchy limits');
        await mustReject(() => pathPicker.selectParent(), 'document body selected');
        await pathPicker.preview();
        if (pathPicker.selectBack().selector !== '#row' || getComputedStyle(group).display === 'none')
          throw Error('back did not restore row and clear preview');
        pathPicker.selectParent();
        pathPicker.selectBack();
        if (pathPicker.selectBack().selector !== '#leaf' || pathPicker.state.canGoBack)
          throw Error('back missed original sibling');
        pathPicker.selectParent();
        pathPicker.select(other);
        if (pathPicker.state.canGoBack) throw Error('new selection retained an old path');
        pathPicker.select(leaf);
        pathPicker.selectParent();
        pathPicker.start();
        if (pathPicker.state.canGoBack) throw Error('reselect retained an old path');
        pathPicker.select(leaf);
        pathPicker.selectParent();
        leaf.replaceWith(leaf.cloneNode(true));
        await mustReject(() => pathPicker.selectBack(), 'replacement selected as original child');
        if (pathPicker.state.selector !== '#row' || pathPicker.state.canGoBack) throw Error('stale path retained');
        pathPicker.select(group.querySelector('#leaf'));
        pathPicker.selectParent();
        pathPicker.selectBack();
        if ((await pathPicker.commit()).selector !== '#leaf') throw Error('saved wrong level');
        group.remove();
        await mustReject(() => picker.preview('#same'), 'auto preview switched elements');
        if (getComputedStyle(other).display === 'none') throw Error('stale preview hidden');
        other.id = 'other';
        label.id = 'same';
        await picker.preview();
        label.id = 'moved';
        other.id = 'same';
        await mustReject(() => picker.commit(), 'auto save switched elements');
        if (getComputedStyle(other).display === 'none') throw Error('stale preview retained after save');
        other.id = 'other';
        await picker.preview('#other');
        if (getComputedStyle(other).display !== 'none' || !(await picker.commit()).saved)
          throw Error('manual selector rejected');
        let active;
        const pendingPicker = new ElementPicker({document, documentId:'doc', save: async () => ({saved:true}),
          styleSink: {
            async replace(selector) { active = selector; label.id = 'moved'; other.id = 'same'; },
            async clear() { active = null; }
          }});
        label.id = 'same';
        pendingPicker.start();
        pendingPicker.select(label);
        await mustReject(() => pendingPicker.preview(), 'target changed before preview acknowledgement');
        if (active || pendingPicker.state.state !== 'selected') throw Error('late preview retained');
        pendingPicker.cancel();
        // Regression: preview() rejection while already in 'preview' state must revert state and restore box.
        let failReplace = false;
        let capturedBox = null;
        const origAttachShadow = Element.prototype.attachShadow;
        Element.prototype.attachShadow = function(init) {
          const shadow = origAttachShadow.call(this, init);
          if (init?.mode === 'closed' && !capturedBox) {
            const origAppend = shadow.append;
            shadow.append = function(...nodes) {
              capturedBox = nodes[0];
              return origAppend.apply(this, nodes);
            };
          }
          return shadow;
        };
        const previewFailPicker = new ElementPicker({document, documentId:'doc', save: async () => ({saved:true}),
          styleSink: {
            async replace() { if (failReplace) throw Error('sink failed'); },
            async clear() {}
          }});
        label.id = 'same';
        other.id = 'other';
        try { previewFailPicker.start(); } finally { Element.prototype.attachShadow = origAttachShadow; }
        previewFailPicker.select(label);
        await previewFailPicker.preview('#same');
        if (previewFailPicker.state.state !== 'preview' || capturedBox.style.display !== 'none')
          throw Error('preview did not hide box');
        failReplace = true;
        await mustReject(() => previewFailPicker.preview('#other'), 'failing preview resolved');
        if (previewFailPicker.state.state !== 'selected' || capturedBox.style.display !== 'block')
          throw Error('failed preview left picker stuck or box hidden');
        // Regression: <form> DOM clobbering must not break ElementPicker or CosmeticRuntime.
        const clobberForm = document.createElement('form');
        clobberForm.id = 'real-form';
        clobberForm.className = 'real-class';
        clobberForm.innerHTML = '<input name="id"><input name="classList"><input name="className"><input name="shadowRoot"><input name="localName"><input name="parentElement">';
        document.body.append(clobberForm);
        const clobberNoId = document.createElement('form');
        clobberNoId.className = 'only-cls';
        clobberNoId.innerHTML = '<input name="id"><input name="classList"><input name="className"><input name="shadowRoot">';
        document.body.append(clobberNoId);
        previewFailPicker.select(clobberForm);
        if (previewFailPicker.state.selector !== '#real-form')
          throw Error('form clobbered picker id selector: ' + previewFailPicker.state.selector);
        previewFailPicker.select(clobberNoId);
        if (previewFailPicker.state.selector !== 'form.only-cls')
          throw Error('form clobbered picker class selector: ' + previewFailPicker.state.selector);
        previewFailPicker.cancel();
        let surveyedIds = [], surveyedClasses = [];
        const clobberRuntime = new CosmeticRuntime({document, documentId:'doc-clobber', query: async ({url, classes, ids}) => {
          surveyedIds = ids; surveyedClasses = classes;
          return {url, documentId:'doc-clobber', sessionId:'sc', revision:1, enabled:true, css:[]};
        }});
        const clobberOk = await clobberRuntime.start();
        clobberRuntime.dispose();
        if (!clobberOk || !surveyedIds.includes('real-form') || !surveyedClasses.includes('real-class')
            || !surveyedClasses.includes('only-cls'))
          throw Error('form clobbered cosmetic survey: ' + JSON.stringify({clobberOk, surveyedIds, surveyedClasses}));
        clobberForm.remove();
        clobberNoId.remove();
        const make = () => {
          const host = document.createElement('div');
          const root = host.attachShadow({mode:'open'});
          root.innerHTML = '<span class="ad"></span>';
          document.body.append(host);
          return root;
        };
        const runtime = new CosmeticRuntime({document, documentId:'doc', query: async ({url, classes}) =>
          ({url, documentId:'doc', sessionId:'s', revision:1, enabled:true, css:[
            '.ad {display:none!important}', ...(classes.includes('restored') ? ['.restored {display:none!important}'] : [])
          ]})});
        const roots = Array.from({length:128}, make);
        const original = CSSStyleSheet.prototype.replaceSync;
        CSSStyleSheet.prototype.replaceSync = () => {throw Error('unsupported')};
        try { if (!await runtime.start()) throw Error('refresh failed'); }
        finally { CSSStyleSheet.prototype.replaceSync = original; }
        if (roots[0].querySelectorAll('style').length !== 1) throw Error('missing fallback');
        for (const root of roots) root.host.remove();
        for (let i = 0; i < 128; i++) make().host.remove();
        const current = make();
        await Promise.resolve();
        if (getComputedStyle(current.querySelector('span')).display !== 'none') throw Error('root capacity leaked');
        dispatchEvent(new PageTransitionEvent('pagehide',{persisted:true}));
        current.querySelector('span').className = 'restored';
        dispatchEvent(new PageTransitionEvent('pageshow',{persisted:true}));
        await new Promise(resolve => setTimeout(resolve, 0));
        if (getComputedStyle(current.querySelector('span')).display !== 'none') throw Error('restored class missed');
        const late = document.createElement('article');
        document.body.append(late);
        await Promise.resolve();
        const lateRoot = late.attachShadow({mode:'open'});
        lateRoot.innerHTML = '<span class="ad"></span>';
        runtime.discoverShadows();
        if (getComputedStyle(lateRoot.firstChild).display !== 'none') throw Error('late shadow missed');
        await runtime.refresh();
        const selectors = current.adoptedStyleSheets.flatMap(sheet => Array.from(sheet.cssRules, rule => rule.selectorText));
        if (selectors.join(',') !== '.ad,.restored' || current.querySelector('style')) throw Error('duplicate styles');
        runtime.dispose();
        runtime.discoverShadows();
        return current.adoptedStyleSheets.length === 0 && lateRoot.adoptedStyleSheets.length === 0;
      })()`, awaitPromise: true, returnByValue: true
    }, sessionId);
    assert.equal(check.result.value, true, check.exceptionDetails?.exception?.description);
    console.log('PASS picker document, shadow lifecycle and scriptlet state');

    const token = 'chrome-token';
    const orderScript = {
      id: 'order-check',
      uuid: 'order-check',
      runAt: 'document-start',
      grants: ['none'],
      meta: '// @name OrderCheck\n// @run-at document-start\n// @grant none',
      info: { name: 'OrderCheck', version: '1.0' },
      requires: [],
      source: 'window.__order = window.__order || []; window.__order.push("userscript:" + document.documentElement.tagName);',
    };
    const cfg = `"kc", "${token}", ${JSON.stringify([orderScript])}, "0.4.108", "android", { __proto__: null, realm: "page", early: true, waitForDom: true, wake: () => {} }`;
    await cdp.send('Page.addScriptToEvaluateOnNewDocument', {
      source: `globalThis.__chromixOrderRt = ${buildRuntime(cfg)};`
    }, sessionId);

    const bodyToken = 'chrome-body-token';
    const bodyScript = {
      id: 'body-check',
      uuid: 'body-check',
      runAt: 'document-body',
      grants: ['none'],
      meta: '// @name BodyCheck\n// @run-at document-body\n// @grant none',
      info: { name: 'BodyCheck', version: '1.0' },
      requires: [],
      source: 'window.__bodyRan = (window.__bodyRan || 0) + (document.body ? 1 : 0);',
    };
    const bodyCfg = `"kb", "${bodyToken}", ${JSON.stringify([bodyScript])}, "0.4.108", "android", { __proto__: null, realm: "page", early: true, waitForDom: true, wake: () => {} }`;
    await cdp.send('Page.addScriptToEvaluateOnNewDocument', {
      source: `globalThis.__chromixBodyRt = ${buildRuntime(bodyCfg)};`
    }, sessionId);

    const domScript = { ...orderScript, id: 'dom-check', uuid: 'dom-check',
      grants: ['GM.addElement', 'GM.addStyle'], source: `
        const style = GM.addStyle('#cx-dom-check { color: rgb(17, 34, 51); }');
        const marker = GM.addElement('span', { id: 'cx-dom-check', hidden: true });
        marker.then(node => {
          node.setAttribute('data-same', String(node === marker && !node.then && style.isConnected));
        });
        if (document.contentType === 'text/html') {
          const shadow = document.createElement('div').attachShadow({ mode: 'open' });
          const child = GM.addElement(shadow, 'span', { textContent: '<b>text</b>', 'data-n': 7 });
          let invalid = false;
          try { GM.addElement(shadow, 'bad tag'); } catch (_) { invalid = true; }
          Promise.resolve(child).then(el => {
            if (el === child && !el.then && !el.isConnected && el.parentNode === shadow && invalid
                && el.textContent === '<b>text</b>' && !el.children.length && el.dataset.n === '7'
                && GM.addElement(null) === null && shadow.childNodes.length === 1) marker.setAttribute('data-shadow', 'ok');
          });
        }
      ` };
    const domCfg = `"kd", "dom", ${JSON.stringify([domScript])}, "0.4.108", "android", { realm: "page", early: true, waitForDom: true }`;
    await cdp.send('Page.addScriptToEvaluateOnNewDocument', {
      source: `globalThis.__chromixDomRt = ${buildRuntime(domCfg)};`
    }, sessionId);
    const phases = ['document-end', 'document-idle'].map(runAt => ({
      ...orderScript, id: runAt, uuid: runAt, grants: [], runAt, meta: '// @name ' + runAt,
      source: 'unsafeWindow.__phases.push(' + JSON.stringify(runAt) + ');',
    }));
    const phaseCfg = `"kp", "phases", ${JSON.stringify(phases)}, "0.4.108", "android", { realm: "page", early: true, waitForDom: true }`;
    await cdp.send('Page.addScriptToEvaluateOnNewDocument', {
      source: `globalThis.__phases = []; globalThis.__phaseRuntime = ${buildRuntime(phaseCfg)};
        addEventListener('DOMContentLoaded', () => globalThis.__phases.push('ready'), { once: true });`,
    }, sessionId);

    // Negative control: a late page-world compile can be rejected by CSP.
    const late = { ...phases[0], id: 'late', source: 'unsafeWindow.__lateRuns++;' };
    const lateCfg = `"kl", "late", ${JSON.stringify([late])}, "0.4.108", "android", { realm: "page", early: false, waitForDom: true }`;
    await cdp.send('Page.addScriptToEvaluateOnNewDocument', {
      source: `globalThis.__lateRuns = 0; globalThis.__lateRuntime = ${buildRuntime(lateCfg)};`,
    }, sessionId);

    for (const p of ['/bare.html', '/external.html', '/csp.html', '/svg.html', '/empty.html', '/plain.txt']) {
      cdp.drainEvents('Page.loadEventFired', sessionId);
      cdp.drainEvents('Runtime.exceptionThrown', sessionId);
      await cdp.send('Page.navigate', { url: baseUrl + p }, sessionId);
      await cdp.waitForEvent('Page.loadEventFired', sessionId);
      await sleep(80);
      const evalRes = await cdp.send('Runtime.evaluate', {
        expression: `JSON.stringify({ dom: (() => {
          const list = document.querySelectorAll('#cx-dom-check');
          const marker = list[0];
          return { count: list.length, same: marker?.getAttribute('data-same'), shadow: marker?.getAttribute('data-shadow'),
            color: marker && getComputedStyle(marker).color, type: document.contentType };
        })(), late: __lateRuntime.snapshot("late").scripts[0].status, lateRuns: window.__lateRuns, phases: window.__phases, order: window.__order || [], bodyRan: window.__bodyRan || 0, snap: globalThis.__chromixOrderRt.snapshot("${token}").scripts[0], bodySnap: globalThis.__chromixBodyRt.snapshot("${bodyToken}").scripts[0] })`,
        returnByValue: true
      }, sessionId);
      const exceptions = cdp.drainEvents('Runtime.exceptionThrown', sessionId);
      const parsed = JSON.parse(evalRes.result.value);
      assert.equal(parsed.dom.count, 1, p);
      assert.equal(parsed.dom.same, 'true', p);
      if (parsed.dom.type === 'text/html') {
        assert.equal(parsed.dom.shadow, 'ok', p);
        assert.equal(parsed.dom.color, 'rgb(17, 34, 51)', p);
      }
      assert.deepEqual(parsed.phases, ['document-end', 'ready', 'document-idle'], p);
      assert.equal(parsed.late, p === '/csp.html' ? 'error' : 'injected', p);
      assert.equal(parsed.lateRuns, p === '/csp.html' ? 0 : 1, p);
      assert.equal(parsed.snap.status, 'injected', `${p}: ${JSON.stringify(parsed)}`);
      assert.equal(parsed.snap.error, '', `${p}: ${JSON.stringify(parsed)}`);
      assert.equal(exceptions.length, 0, `${p}: unexpected exceptions`);
      assert.ok(parsed.order[0]?.startsWith('userscript:'), `${p}: unexpected order ${JSON.stringify(parsed.order)}`);
      if (p === '/svg.html') {
        assert.equal(parsed.bodySnap.status, 'pending', `${p} body: ${JSON.stringify(parsed.bodySnap)}`);
        assert.equal(parsed.bodySnap.error, '', `${p} body error`);
        assert.equal(parsed.bodyRan, 0, `${p} bodyRan`);
      } else {
        assert.equal(parsed.bodySnap.status, 'injected', `${p} body: ${JSON.stringify(parsed.bodySnap)}`);
        assert.equal(parsed.bodyRan, 1, `${p} bodyRan`);
      }
      if (p === '/csp.html') {
        const lateSyncScripts = ['document-end', 'document-idle'].map(runAt => ({
          ...phases[0], id: 'late-sync-' + runAt, uuid: 'late-sync-' + runAt, runAt,
          source: 'unsafeWindow.__lateSyncRuns.push(' + JSON.stringify(runAt) + ');',
        }));
        const lateSyncCfg = `"kls", "late-sync", ${JSON.stringify(lateSyncScripts)}, "0.4.108", "android", { realm: "page", early: false, compileSync: true, waitForDom: true, deferInstall: true }`;
        const syncRes = await cdp.send('Runtime.evaluate', {
          expression: `(() => {
            window.__lateSyncRuns = [];
            const rt = ${buildRuntime(lateSyncCfg)};
            rt.start('');
            return new Promise(resolve => setTimeout(() => resolve({
              snap: rt.snapshot("late-sync").scripts,
              runs: window.__lateSyncRuns,
            }), 40));
          })()`,
          allowUnsafeEvalBlockedByCSP: true,
          awaitPromise: true,
          returnByValue: true,
        }, sessionId);
        assert.equal(syncRes.exceptionDetails, undefined, JSON.stringify(syncRes.exceptionDetails));
        const syncParsed = syncRes.result.value;
        assert.deepEqual(syncParsed.snap.map(s => [s.id, s.status, s.error]), [
          ['late-sync-document-end', 'injected', ''],
          ['late-sync-document-idle', 'injected', ''],
        ], JSON.stringify(syncParsed));
        assert.deepEqual(syncParsed.runs, ['document-end', 'document-idle'], JSON.stringify(syncParsed));
      }
    }
    console.log('PASS headless Chrome start/body/end/idle and sandbox tests (6/6 pages)');
  } finally {
    cdp?.close();
    server.close();
    if (chrome?.pid && chrome.exitCode === null && chrome.signalCode === null) {
      await new Promise(resolve => { chrome.once('exit', resolve); chrome.kill('SIGKILL'); });
    }
    if (userDataDir) fs.rmSync(userDataDir, { recursive: true, force: true, maxRetries: 3 });
  }
}

async function checkSharedPageRuntimeFactory() {
  const safeGlobals = readRes('sandbox-safe.js');
  const bodyPort = readRes('script-port.js');
  const globalWrapper = readRes('sandbox-global.js');
  const gmRuntime = readRes('userscripts/gm.js');
  const userscriptsBase = fs.readFileSync(path.join(RES_DIR, 'userscripts.js'), 'utf8')
    .replace('__GM_BODY_LIMIT__', String(16 * 1024 * 1024))
    .replace('__GM_WIRE_LIMIT__', String(Math.ceil(16 * 1024 * 1024 / 3) * 4 + 512 * 1024));
  const callIndex = userscriptsBase.lastIndexOf('(__CONFIG__)');
  assert.ok(callIndex > 0, 'Missing __CONFIG__ invocation');
  const factoryBody = userscriptsBase.slice(0, callIndex)
    .replace('(__SAFE_GLOBALS__)(globalThis)', 'cxSafe')
    .replace('(__GLOBAL_WRAPPER__)(S, realm)', 'cxGlobals')
    .replace('__GM_RUNTIME__', 'cxGm')
    .replace('__BODY_PORT__', 'cxPort');
  const pageRuntimeBody = "(()=>{'use strict';let cxSafe,cxGlobals,cxInitError;"
    + 'const cxGm=' + gmRuntime + ';'
    + 'const cxPort=' + bodyPort + ';'
    + 'const cxCreate=' + factoryBody + ';'
    + 'try{cxSafe=(' + safeGlobals + ")(globalThis);"
    + "cxGlobals=(" + globalWrapper + ")(cxSafe,'page');}catch(e){cxInitError=e;}"
    + 'return (key,token,scripts,managerVersion,hostPlatform,execution)=>{'
    + 'if(cxInitError)throw cxInitError;'
    + 'return cxCreate(key,token,scripts,managerVersion,hostPlatform,execution);};})()';
  assertAscii(pageRuntimeBody, 'pageRuntimeBody');

  const h = createHarness({ readyState: 'loading' });
  const primSource = readRes('page-prim.js')
    .replaceAll('__INHERIT_SECRET__', 'sec')
    .replaceAll('__PAGE_PRIM_KEY__', '"__testPrim"')
    .replaceAll('__PAGE_STAGE_SECRET__', '"stageOk"')
    .replaceAll('__WAKE_BINDING__', '""');
  const ctx = h.context;
  ctx.Location = URL;
  ctx.Window = class {};
  ctx.Performance = class {};
  ctx.location = new URL('https://example.test/');
  ctx.performance = { ...ctx.performance, timeOrigin: 1 };
  ctx.console.debug = () => {};
  vm.runInContext('window = top = globalThis', ctx);
  vm.runInContext(primSource, ctx);
  // Wrong secret cannot install or invoke the shared factory.
  vm.runInContext('globalThis.__testPrim.setRuntime("bad", () => 123)', ctx);
  assert.throws(() => vm.runInContext('globalThis.__testPrim.createRuntime("stageOk", "k", "t", [], "1.0", {}, {})', ctx));
  vm.runInContext(`globalThis.__testPrim.setRuntime("stageOk", ${pageRuntimeBody})`, ctx);
  assert.throws(() => vm.runInContext('globalThis.__testPrim.createRuntime("bad", "k", "t", [], "1.0", {}, {})', ctx));

  // Two scripts share the same captured factory while keeping window.onurlchange isolated.
  const results = [];
  ctx.__record = (name, val) => results.push([name, val]);
  const rtA = vm.runInContext(`globalThis.__testPrim.createRuntime("stageOk", "kA", "tA", ${JSON.stringify([{
    id: 'a', uuid: 'a', meta: '', runAt: 'document-end', grants: ['window.onurlchange'], requires: [],
    source: '__record("a", window.onurlchange === null ? "null" : typeof window.onurlchange); __record("aIn", "onurlchange" in window); __record("aOwn", Object.keys(window).includes("onurlchange"));',
  }])}, "1.0", { os: "android" }, { realm: "page", private: true, early: false, waitForDom: true, deferInstall: true })`, ctx);
  const rtB = vm.runInContext(`globalThis.__testPrim.createRuntime("stageOk", "kB", "tB", ${JSON.stringify([{
    id: 'b', uuid: 'b', meta: '', runAt: 'document-idle', grants: [], requires: [],
    source: '__record("b", typeof window.onurlchange); __record("bIn", "onurlchange" in window); __record("bOwn", Object.keys(window).includes("onurlchange"));',
  }])}, "1.0", { os: "android" }, { realm: "page", private: true, early: false, waitForDom: true, deferInstall: true })`, ctx);
  rtA.start('');
  rtB.start('');
  assert.deepEqual(results, [], 'late scripts must wait for DOMContentLoaded while loading');
  h.fireDOMContentLoaded();
  assert.deepEqual(results, [['a', 'null'], ['aIn', true], ['aOwn', true]]);
  await sleep(10);
  assert.deepEqual(results, [
    ['a', 'null'], ['aIn', true], ['aOwn', true],
    ['b', 'undefined'], ['bIn', false], ['bOwn', false],
  ]);

  // Verify strict CSP (Function constructor blocked) fails inside createRuntime rather than at registration.
  const cspHarness = createHarness({ readyState: 'interactive' });
  const cspCtx = cspHarness.context;
  cspCtx.Location = URL;
  cspCtx.Window = class {};
  cspCtx.Performance = class {};
  cspCtx.location = new URL('https://example.test/');
  cspCtx.performance = { ...cspCtx.performance, timeOrigin: 1 };
  cspCtx.console.debug = () => {};
  const RealFunction = vm.runInContext('Function', cspCtx);
  const BlockedFunction = function () { throw new EvalError('CSP blocked'); };
  BlockedFunction.prototype = RealFunction.prototype;
  cspCtx.Function = BlockedFunction;
  vm.runInContext('window = top = globalThis', cspCtx);
  vm.runInContext(primSource, cspCtx);
  vm.runInContext(`globalThis.__testPrim.setRuntime("stageOk", ${pageRuntimeBody})`, cspCtx);
  assert.throws(() => vm.runInContext(
    'globalThis.__testPrim.createRuntime("stageOk", "kC", "tC", [], "1.0", {}, { realm: "page", private: true, early: false, waitForDom: true, deferInstall: true })',
    cspCtx), /CSP blocked/);

  // Verify __EARLY_MODE__=false starts synchronously without waiting for page-flush.js,
  // and compileSync:true precompiles during start() before DOMContentLoaded even if Function is later blocked.
  const syncHarness = createHarness({ readyState: 'loading' });
  const syncCtx = syncHarness.context;
  syncCtx.Location = URL;
  syncCtx.Window = class {};
  syncCtx.Performance = class {};
  syncCtx.location = new URL('https://example.test/');
  syncCtx.performance = { ...syncCtx.performance, timeOrigin: 1 };
  syncCtx.console.debug = () => {};
  const SyncRealFunction = vm.runInContext('Function', syncCtx);
  let allowCompile = true;
  const GatedFunction = function (...args) {
    if (!allowCompile) throw new EvalError('CSP blocked after start');
    return Reflect.construct(SyncRealFunction, args);
  };
  GatedFunction.prototype = SyncRealFunction.prototype;
  syncCtx.Function = GatedFunction;
  const syncRuns = [];
  let syncStarted = 0;
  syncCtx.__syncRecord = v => syncRuns.push(v);
  syncCtx.__syncStartHook = () => { syncStarted++; };
  vm.runInContext('window = top = globalThis', syncCtx);
  vm.runInContext(primSource, syncCtx);
  const syncBootstrap = readRes('early-bootstrap.js')
    .replaceAll('__PAGE_WORLD__', 'true')
    .replaceAll('__EARLY_MODE__', 'false')
    .replaceAll('__PLAIN_POPUP__', 'false')
    .replaceAll('__OPENED_WITH_OPENER__', 'false')
    .replaceAll('__PAGE_PRIM_KEY__', '"__testPrim"')
    .replaceAll('__PAGE_STAGE_SECRET__', '"stageOk"')
    .replaceAll('__ANNOUNCE__', '"syncTest"')
    .replaceAll('__WAKE_BINDING__', '""')
    .replace('__URL_PATTERN__', 'null')
    .replace('__RUNTIME__', '({ start() { __syncStartHook(); } })')
    .replace('__SCRIPT_CONFIG__', JSON.stringify(JSON.stringify({
      id: 'syncBoot', info: { matches: ['<all_urls>'], includes: [], excludes: [], excludeMatches: [] },
      disabledSites: [], excludeMatch: [],
    })));
  vm.runInContext(syncBootstrap, syncCtx);
  assert.equal(syncStarted, 1, 'on-demand bootstrap must call runtime.start() synchronously without page-flush');

  vm.runInContext(`globalThis.__testPrim.setRuntime("stageOk", ${pageRuntimeBody})`, syncCtx);
  const syncRt = vm.runInContext(`globalThis.__testPrim.createRuntime("stageOk", "kSync", "tSync", ${JSON.stringify([{
    id: 'syncLate', uuid: 'syncLate', meta: '', runAt: 'document-end', grants: [], requires: [],
    source: '__syncRecord("compiled-sync");',
  }])}, "1.0", { os: "android" }, { realm: "page", private: true, early: false, compileSync: true, waitForDom: true, deferInstall: true })`, syncCtx);
  syncRt.start('');
  assert.deepEqual(syncRuns, [], 'document-end script must still wait for DOMContentLoaded');
  allowCompile = false;
  syncHarness.fireDOMContentLoaded();
  assert.deepEqual(syncRuns, ['compiled-sync'], 'compileSync must run precompiled code after Function is blocked');
  assert.equal(syncRt.snapshot('tSync').scripts[0].status, 'injected');
  console.log('PASS shared page runtime factory and per-wrapper onurlchange isolation');
}

const chromeOnly = process.argv.includes('--chrome-only');
if (!chromeOnly) {
  checkEarlyMatching();
  await checkSharedPageRuntimeFactory();
  await runVmTests();
  await runGmBaseline(createHarness);
}
if (chromeOnly || process.argv.includes('--chrome')) {
  await runChromeTests();
}
