// Offline baseline. Only the test harness supplies replies; no Android or extension is needed.
import assert from 'node:assert/strict';
import { resolveObjectURL } from 'node:buffer';
import { readFileSync } from 'node:fs';
import { setImmediate as tick } from 'node:timers/promises';

const read = file => readFileSync(new URL(file, import.meta.url), 'utf8');
const reference = JSON.parse(read('fixtures/userscripts/gm-reference.json'));
const java = read('../app/src/main/java/io/github/chromix/script/UserScript.java');
const api = read('../userscripts/vendor/violentmonkey/src/injected/web/gm-api.js');
const collect = (text, re) => Array.from(text.matchAll(re), match => match[1]);
const modern = name => name.replace(/^GM_/, 'GM.');
const grants = collect(java.match(/Set<String> GRANTS = [^;]+;/)[0], /"([^"]+)"/g);
const extras = ['cloneInto', 'createObjectIn', 'exportFunction'];
const paired = names => names.flatMap(name => [name, modern(name)]);

function unique(names, label) {
  assert.equal(new Set(names).size, names.length, `duplicate ${label}`);
}

export function inventory() {
  const { docsLegacy, docsModern, vmExports, vmAliases } = reference;
  for (const [label, list] of Object.entries({ docsLegacy, docsModern, vmExports, vmAliases, grants })) {
    unique(list, label);
  }
  assert.deepEqual([docsLegacy.length, docsModern.length, grants.length], [23, 19, 53]);
  const vm = new Set([...paired(vmExports), ...vmAliases.map(key => `GM.${key}`), ...extras,
    'GM_info', 'GM.info', 'unsafeWindow', 'none', 'window.close', 'window.focus']);
  for (const name of [...docsLegacy, ...docsModern]) assert(vm.has(name), `missing VM source: ${name}`);
  const local = collect(api, /^\s*(?:GM_API_CTX\.)?(GM_\w+)(?:\(|:| =)/gm);
  const aliases = collect(api, /GM4_ALIAS\.(\w+) =/g);
  const exposed = new Set([...paired(local), ...aliases.map(key => `GM.${key}`), 'GM_info', 'GM.info',
    'none', 'unsafeWindow', 'window.close', 'window.focus', 'window.onurlchange']);
  assert.deepEqual(exposed, new Set(grants), 'GM API and UserScript.GRANTS disagree');
  const groups = [
    [1, 'none unsafeWindow info'],
    [2, 'getValue setValue deleteValue getValues setValues deleteValues listValues addValueChangeListener removeValueChangeListener'],
    [3, 'xmlhttpRequest xmlHttpRequest cookie'],
    [4, 'getResourceText getResourceURL getResourceUrl addElement addStyle cloneInto createObjectIn exportFunction'],
    [5, 'download'],
    [6, 'window.close window.focus window.onurlchange openInTab setClipboard log notification registerMenuCommand unregisterMenuCommand'],
    ['S', 'mcp'],
  ];
  const batches = groups.flatMap(([batch, words]) => words.split(' ').map(key => [key, batch]));
  unique(batches.map(([key]) => key), 'batch assignment');
  const byName = new Map(batches);
  const names = [...new Set([...vm, ...grants])].sort();
  const rows = names.map(name => {
    const key = name.replace(/^GM[_.]/, '');
    const batch = byName.get(key);
    assert(batch, `unassigned: ${name}`);
    return { name, batch, local: exposed.has(name) || extras.includes(name), upstream: vm.has(name) };
  });
  assert.deepEqual(new Set(rows.filter(row => !row.local).map(row => row.name)),
    new Set(['GM_mcp', 'GM.mcp']));
  assert.deepEqual(new Set(rows.filter(row => !row.upstream).map(row => row.name)),
    new Set(['window.onurlchange']));
  unique(rows.map(row => row.name), 'probe');
  return rows;
}

function execute(createHarness, grants, source, enabled = true) {
  const h = createHarness({ readyState: 'complete', documentElement: {} });
  const rt = h.runScript(false, { runAt: 'document-end', grants, source, enabled });
  if (enabled) assert.equal(rt.snapshot().error, '', grants.join(','));
  else assert.equal(rt.snapshot(), undefined);
  assert.equal(h.counts().runCount, enabled ? 1 : 0, grants.join(','));
  return { ...rt, value: h.counts().lastSeenTag };
}

// Probe each spelling separately. The same source also runs without a grant, with none,
// and with an empty script list (not a claim about the Android module's off switch).
function checkExposure(createHarness, row) {
  const { name, local } = row;
  const free = ['GM_info', 'GM.info'].includes(name);
  const expr = name === 'none' ? 'unsafeWindow' : name;
  const source = `__onScriptRun(typeof ${expr} === "object" && ${expr} === null ? "null" : typeof ${expr});`;
  let expected = 'function';
  if (!local || name === 'none') expected = 'undefined';
  else if (free || ['unsafeWindow', 'GM_cookie', 'GM.cookie'].includes(name)) expected = 'object';
  else if (name === 'window.onurlchange') expected = 'null';
  const granted = execute(createHarness, [name], source);
  assert.equal(granted.value, expected, name);
  assert.deepEqual(granted.exchange(), []);
  for (const control of [[], ['none']]) {
    const result = execute(createHarness, control, source);
    let controlType = 'undefined';
    if (free || (!control.length && expr === 'unsafeWindow')) controlType = 'object';
    if (!control.length && extras.includes(name)) controlType = 'function';
    assert.equal(result.value, controlType, `${name} control ${control}`);
    assert.deepEqual(result.exchange(), []);
  }
  const off = execute(createHarness, [name], source, false);
  assert.deepEqual(off.exchange(), []);
}

// G01-G04: exercise the real wrapper with and without same-named page globals.
function checkGrants(createHarness) {
  for (const realm of ['page', 'content']) {
    for (const grants of [[], ['none'], ['none', 'GM_setValue'], ['GM.getValue'],
      ['GM.getValue', 'GM.futureMethod']]) {
      let pageCalls = 0;
      const fake = () => { pageCalls++; };
      const h = createHarness({ readyState: 'complete', pageGlobals: {
        GM_setValue: fake, GM_getValue: fake, GM: { setValue: fake, getValue: fake },
      } });
      const rt = h.runScript(realm === 'page', { realm, grants, runAt: 'document-end', source: `
        if (typeof GM_setValue === 'function') GM_setValue('probe', 1);
        if (typeof GM.setValue === 'function') GM.setValue('probe', 1);
        __onScriptRun([GM.info === GM_info, typeof unsafeWindow, typeof GM.getValue,
          typeof GM_getValue, typeof GM.futureMethod, typeof GM_setValue, typeof GM.setValue].join(':'));
      ` });
      assert.equal(rt.snapshot().error, '');
      assert.equal(pageCalls, 0);
      assert.deepEqual(rt.exchange(), []);
      assert.equal(h.counts().lastSeenTag, [true, grants.includes('none') ? 'undefined' : 'object',
        grants.includes('GM.getValue') ? 'function' : 'undefined', 'undefined', 'undefined',
        'undefined', 'undefined'].join(':'), realm + ':' + grants);
    }
  }
}

async function checkGmExtensions(createHarness) {
  for (const realm of ['page', 'content']) {
    const h = createHarness({ readyState: 'complete' });
    const run = (grants, source) => {
      const rt = h.runScript(realm === 'page', { realm, grants, source, runAt: 'document-end' });
      assert.equal(rt.snapshot().error, '', realm);
      assert.deepEqual(rt.exchange(), []);
      return h.counts().lastSeenTag;
    };
    const first = run(['GM.getValue'], `
      'use strict';
      const read = GM.getValue;
      GM.getValue = (key, fallback) => read(key, fallback + 1);
      GM.fetchValue ??= key => GM.getValue(key, 41);
      __onScriptRun({ value: GM.fetchValue('missing'), info: Reflect.set(GM, 'info', {}),
        same: GM.info === GM_info, frozen: Object.isFrozen(GM.info.script.grant) });
    `);
    assert.equal(await first.value, 42);
    assert.deepEqual([first.info, first.same, first.frozen], [false, true, false]);
    assert.equal(run([], `__onScriptRun([typeof GM.fetchValue, typeof GM.getValue].join());`),
      'undefined,undefined');
    assert.equal(await run(['GM.getValue'], `__onScriptRun(GM.getValue('missing', 41));`), 41);
  }
}

function checkInfo(createHarness) {
  for (const realm of ['page', 'content']) {
    for (const injectInto of ['', 'auto', realm]) {
      for (const withUA of [true, false]) {
        const h = createHarness({ readyState: 'complete', userAgentData: withUA ? undefined : null });
        const rt = h.runScript(realm === 'page', { realm, injectInto, grants: [], runAt: 'document-end',
          source: `__onScriptRun([GM_info === GM.info, GM_info.scriptHandler, GM_info.injectInto,
            GM_info.script.injectInto, 'sandboxMode' in GM_info, GM_info.isIncognito, GM_info.downloadMode,
            GM_info.userAgent, GM_info.userAgentData?.platform, Object.isFrozen(GM.info),
            Object.isFrozen(GM.info.script), Object.isFrozen(GM.info.script.resources),
            unsafeWindow.document === document, unsafeWindow !== globalThis].join(':'));` });
        assert.equal(rt.snapshot().error, '');
        assert.equal(h.counts().lastSeenTag, [true, 'chromix', realm, injectInto,
          false, false, 'native', 'ChromeTest',
          withUA ? 'Android' : '', false, false, false, true, true].join(':'));
        assert.deepEqual(rt.exchange(), []);
      }
    }
  }
}

// G07: test exactly one grant per script. No await until the immediate shape is recorded.
async function checkResourceSpellings(createHarness) {
  const names = ['GM_getResourceText', 'GM.getResourceText', 'GM_getResourceURL',
    'GM.getResourceURL', 'GM.getResourceUrl'];
  for (const name of names) {
    const rt = execute(createHarness, [name], `
      const methods = [${names.map(key => 'typeof ' + key).join(',')}];
      const result = ${name}('absent');
      __onScriptRun({ methods: methods.join(','), promise: result instanceof Promise, result });
    `);
    assert.equal(rt.value.methods, names.map(key => key === name ? 'function' : 'undefined').join(','));
    assert.equal(rt.value.promise, name === 'GM.getResourceUrl');
    if (!rt.value.promise) assert.equal(rt.value.result, undefined);
    else assert.equal(await rt.value.result, undefined);
    assert.deepEqual(rt.exchange(), []);
  }
}

// D01-D05: remove the root after injection so the API (not the scheduler) waits for it.
async function checkPendingElements(createHarness) {
  for (const prefix of ['GM_', 'GM.']) {
    for (const exit of ['pagehide', 'mutation', 'DOMContentLoaded']) {
      const h = createHarness({ documentElement: {} });
      const rt = h.runScript(true, { grants: [prefix + 'addStyle', prefix + 'addElement'], source: `
        __onScriptRun(() => {
          const el = ${prefix}addElement('span', { textContent: 'fixture' });
          const style = ${prefix}addStyle('span { color: green }');
          return { el, style, same: el.then(value => value === el), ready: Promise.resolve(style) };
        });
      ` });
      assert.equal(rt.snapshot().error, '');
      h.setRoot(null);
      const { el, style, same, ready } = h.counts().lastSeenTag();
      assert.equal(await same, true);
      assert.equal(await ready, style);
      assert.equal(typeof el.then, 'undefined');
      assert.equal(typeof style.then, 'undefined');
      assert.equal(h.counts().appendedCount, 0);
      assert.equal(h.counts().activeObservers, 2);
      if (exit === 'pagehide') h.firePageHide();
      h.setRoot(h.createNode());
      if (exit === 'DOMContentLoaded') h.fireDOMContentLoaded();
      h.flushObservers();
      h.setBody(h.createNode());
      h.flushObservers();
      h.fireDOMContentLoaded();
      assert.equal(h.counts().appendedCount, exit === 'pagehide' ? 0 : 2, exit);
      assert.equal(h.counts().activeObservers, 0);
      assert.equal(h.counts().dclListeners, 0);
      assert.equal(h.counts().hideListeners, 0);
    }
  }
}

// D06-D07: feed the same decoded dependency through inline and remote declarations.
async function checkPageResources(createHarness) {
  const text = '中文+ok 😀';
  const data = 'data:text/plain;base64,' + Buffer.from(text).toString('base64');
  const inline = data;
  const remote = 'https://example.test/fixture.txt';
  const urls = new Set();
  try {
    for (const realm of ['content', 'page', 'content']) {
      const h = createHarness({ readyState: 'complete', documentElement: {} });
      const rt = h.runScript(false, { realm, runAt: 'document-end',
        grants: ['GM_getResourceText', 'GM_getResourceURL', 'GM.getResourceUrl'],
        declarations: [{ name: 'remote', url: 'old' }, { name: 'remote', url: remote },
          { name: 'inline', url: inline }, { name: 'encoded', url: 'data:text/plain,%41' }, { name: 'uncached', url: remote + '.missing' }],
        resources: { remote: { url: data, text }, inline: { url: data, text, inline: true },
          encoded: { url: 'data:text/plain;base64,QQ==', text: 'A', inline: true } },
        source: '__onScriptRun({ text: GM_getResourceText, url: GM_getResourceURL, asyncUrl: GM.getResourceUrl });' });
      assert.equal(rt.snapshot().error, '');
      const api = h.counts().lastSeenTag;
      assert.throws(() => api.text('encoded'), { name: 'InvalidCharacterError' });
      assert.throws(() => api.url('encoded', true), { name: 'InvalidCharacterError' });
      assert.throws(() => api.asyncUrl('encoded', true), { name: 'InvalidCharacterError' });
      assert.equal(api.url('encoded'), 'data:text/plain,%41');
      for (const name of ['remote', 'inline']) {
        const blob = api.url(name, true);
        assert.match(blob, /^blob:/);
        // Node fetch discards the nonstandard type on inline resources.
        assert.equal(resolveObjectURL(blob).type,
          name === 'inline' ? 'data:text/plain;base64' : 'text/plain');
        assert(!urls.has(blob), 'unexpected Blob reuse');
        urls.add(blob);
        for (const args of [[], [undefined], [true], [false]]) {
          const expected = name === 'inline' ? (args[0] ? blob : inline) : (args[0] === false ? data : blob);
          assert.equal(api.text(name), text);
          const url = api.url(name, ...args);
          assert.equal(url, expected);
          assert.equal(await api.asyncUrl(name, ...args), expected);
          assert.equal(await (await fetch(url)).text(), text);
        }
      }
      for (const read of [api.text, api.url, api.asyncUrl]) {
        assert.equal(await read('missing'), undefined);
        assert.equal(await read('uncached'), remote + '.missing');
      }
      assert.deepEqual(rt.exchange(), []);
    }
  } finally {
    for (const url of urls) URL.revokeObjectURL(url);
  }
}

function checkSandboxHelpers(createHarness) {
  for (const realm of ['content', 'page']) {
    for (const grants of [[], ['GM.addStyle'], ['none'], ['none', 'GM.addStyle']]) {
      const pageGlobals = Object.fromEntries(extras.map(name => [name, 'site']));
      const h = createHarness({ readyState: 'complete', pageGlobals });
      const rt = h.runScript(realm === 'page', { realm, runAt: 'document-end', grants, source: `
        if (typeof cloneInto === 'string') {
          __onScriptRun([cloneInto, createObjectIn, exportFunction].join(','));
        } else {
          const target = { set api(value) { throw Error('setter'); } };
          const api = createObjectIn(target, { defineAs: 'api' });
          const descriptor = Object.getOwnPropertyDescriptor(target, 'api');
          const fn = function (x) { return x + this.n; };
          const exported = exportFunction(fn, api, { defineAs: 'sum' });
          api.n = 2;
          const copy = cloneInto(api, target, { cloneFunctions: true });
          const unused = {};
          createObjectIn(unused, Object.create({ defineAs: 'inherited' }));
          exportFunction(fn, unused, { defineAs: '' });
          let rejected = false;
          try { createObjectIn(Object.freeze({}), { defineAs: 'blocked' }); }
          catch (error) { rejected = error instanceof TypeError; }
          __onScriptRun([
            unsafeWindow.cloneInto === 'site', unsafeWindow.createObjectIn === 'site',
            unsafeWindow.exportFunction === 'site', window.cloneInto === cloneInto,
            api === target.api, api !== createObjectIn(target), Object.getPrototypeOf(api) === Object.prototype,
            descriptor.writable, descriptor.enumerable, descriptor.configurable,
            exported === fn, api.sum === fn, api.sum(3) === 5, copy === api,
            exportFunction(fn, unused) === fn, !Reflect.ownKeys(unused).length, rejected,
            typeof GM.cloneInto === 'undefined', typeof GM_getValue === 'undefined',
          ].every(Boolean));
        }
      ` });
      assert.equal(rt.snapshot().error, '');
      assert.equal(h.counts().lastSeenTag, grants.includes('none') ? 'site,site,site' : true, realm + ':' + grants);
      assert.deepEqual(rt.exchange(), []);
    }
  }
}

function checkResults(createHarness) {
  const { value, exchange } = execute(createHarness,
    ['GM_getValue', 'GM_getValues', 'GM_getResourceURL', 'GM_getResourceUrl', 'GM.getResourceURL',
      'GM.getResourceUrl', 'GM.getResourceText', 'GM.getValue', 'GM.addStyle'], `
    const el = GM.addStyle('');
    const once = typeof el.then;
    el.then(() => {});
    const v = GM_getValues({ key: null });
    __onScriptRun([
      GM_getValue('absent', 7), typeof GM_getResourceURL('x'), typeof GM_getResourceUrl,
      typeof GM.getResourceURL('x'), typeof GM.getResourceText('x'),
      GM.getResourceUrl('x') instanceof Promise, GM.getValue('x') instanceof Promise,
      once, typeof el.then, 'absent' in v ? 'present' : 'missing', v.key === null ? 'null' : 'other'
    ].join(':'));
  `);
  assert.equal(value, '7:undefined:undefined:undefined:undefined:true:true:function:undefined:missing:null');
  assert.deepEqual(exchange(), []);
}

function expectOps(requests, ops) {
  unique(requests.map(req => req.id), 'request id');
  assert.deepEqual(requests.map(req => req.op), ops);
  return requests.map(req => req.id);
}

function checkMembers(createHarness) {
  const style = execute(createHarness, ['GM.addStyle'], `
    const el = GM.addStyle('');
    const before = typeof el.then;
    let same = false;
    el.then(node => { same = node === el; });
    __onScriptRun([el.tagName, before, typeof el.then, same, el instanceof Promise].join(':'));
  `);
  assert.equal(style.value, 'style:function:undefined:true:false');
  expectOps(style.exchange(), []);
  const menu = execute(createHarness, ['GM.registerMenuCommand'], `
    __onScriptRun(GM.registerMenuCommand('caption', () => {}, { id: 'stable' }));
  `);
  assert.equal(menu.value, 'stable');
  assert.equal(menu.snapshot().menus[0].id, 'stable');
  expectOps(menu.exchange(), []);
  for (const name of ['GM_cookie', 'GM.cookie']) {
    const rt = execute(createHarness, [name], `
      const api = ${name};
      __onScriptRun([typeof api.list, typeof api.set, typeof api.delete].join(':'));
    `);
    assert.equal(rt.value, 'function:function:function');
    expectOps(rt.exchange(), []);
  }
  for (const prefix of ['GM_', 'GM.']) {
    const tab = execute(createHarness, [prefix + 'openInTab'], `
      const handle = ${prefix}openInTab('/fixture');
      __onScriptRun([typeof handle.close, handle.closed, handle.onclose === null].join(':'));
    `);
    assert.equal(tab.value, 'function:false:true');
    const [id] = expectOps(tab.exchange(), ['openTab']);
    expectOps(tab.exchange([{ id }]), []);
    const notification = execute(createHarness, [prefix + 'notification'], `
      __onScriptRun(typeof ${prefix}notification('fixture').remove);
    `);
    assert.equal(notification.value, 'function');
    const [notice] = expectOps(notification.exchange(), ['notification']);
    expectOps(notification.exchange([{ id: notice, result: false }]), []);
  }
}

async function checkReplies(createHarness) {
  const rt = execute(createHarness, ['GM.setValue', 'GM_getValue'], `
    const events = [];
    for (const k of ['a', 'b']) GM.setValue(k, 1).then(
      () => events.push(k + ':ok'), () => events.push(k + ':fail'));
    __onScriptRun(() => events.join(',') + '/' + GM_getValue('a', 0) + '/' + GM_getValue('b', 0));
  `);
  const [a, b] = expectOps(rt.exchange(), ['values', 'values']);
  assert.equal(rt.value(), '/1/1');
  expectOps(rt.exchange([{ id: a }]), []);
  await tick();
  assert.equal(rt.value(), 'a:ok/1/1');
  expectOps(rt.exchange([{ id: b, error: 'fixture', valuePatch: { b: null } }]), []);
  await tick();
  assert.equal(rt.value(), 'a:ok,b:fail/1/0');
  expectOps(rt.exchange([{ id: a, error: 'stale', valuePatch: { a: null } }]), []);
  await tick();
  assert.equal(rt.value(), 'a:ok,b:fail/1/0');

  // A publication timeout rejects the promise without undoing a committed value.
  const saved = execute(createHarness, ['GM.setValue', 'GM_getValue'], `
    const failed = GM.setValue('k', 11).then(() => false, () => true);
    __onScriptRun({ failed, read: () => GM_getValue('k', 0) });
  `);
  const [id] = expectOps(saved.exchange(), ['values']);
  expectOps(saved.exchange([{ id, error: 'sync timeout', valuePatch: { k: '{"value":11}' } }]), []);
  assert.equal(await saved.value.failed, true);
  assert.equal(saved.value.read(), 11);
}

// V05-V09: commits stay ordered. Only the delivery of the two replies changes.
async function checkWriteOrder(createHarness) {
  const scenarios = [
    ['V05', true, true, 2], ['V06', false, true, 2], ['V07', true, false, 1],
    ['V08', false, false, 0], ['V09', true, false, 'missing'],
  ];
  const failures = [];
  for (const [id, firstOk, secondOk, expected] of scenarios) {
    for (const mode of ['full', 'patch', 'bare']) for (const reverse of [false, true]) {
      const rt = execute(createHarness, ['GM.setValue', 'GM.deleteValue', 'GM_getValue'], `
        const events = [];
        const watch = (n, p) => p.then(() => events.push(n + ':ok'), () => events.push(n + ':fail'));
        watch(1, ${id === 'V09' ? "GM.deleteValue('k')" : "GM.setValue('k', 1)"});
        watch(2, GM.setValue('k', 2));
        __onScriptRun(() => [events.join(','), GM_getValue('k', 'missing')]);
      `);
      const [first, second] = expectOps(rt.exchange(), ['values', 'values']);
      const result = (request, ok, value) => {
        const patch = { k: value === 'missing' ? null : JSON.stringify({ value }) };
        if (ok) return mode === 'bare' ? { id: request } : { id: request, valuePatch: patch };
        return mode !== 'patch' ? { id: request, error: 'fixture', values: value === 'missing' ? {} : patch }
          : { id: request, error: 'fixture', valuePatch: patch };
      };
      const replies = [result(first, firstOk, id === 'V09' ? 'missing' : firstOk ? 1 : 0),
        result(second, secondOk, expected)];
      const events = [firstOk ? '1:ok' : '1:fail', secondOk ? '2:ok' : '2:fail'];
      if (reverse) { replies.reverse(); events.reverse(); }
      for (const reply of replies) { expectOps(rt.exchange([reply]), []); await tick(); }
      const [order, value] = rt.value();
      assert.equal(order, events.join(','));
      if (value !== expected) failures.push({ id, mode, reverse, value, expected });
    }
  }
  assert.deepEqual(failures, []);
}

async function checkWriteBurst(createHarness) {
  const grants = ['GM_setValue', 'GM.setValue', 'GM_getValue'];
  const source = '__onScriptRun({ put: GM_setValue, set: GM.setValue, get: GM_getValue });';
  const rt = execute(createHarness, grants, source);
  for (let i = 0; i < 66; i++) rt.value.put('k' + i, i);
  assert.equal(rt.value.get('k65'), 65);
  const barrier = rt.value.set('end', true);
  const saved = Object.create(null);
  let replies = [];
  for (let round = 0; round < 10; round++) {
    const requests = rt.exchange(replies);
    if (!requests.length) break;
    assert(requests.length <= 16);
    const payloads = rt.requestData();
    replies = requests.map(({ id, op }, i) => {
      assert.equal(op, 'values');
      const { set, confirm } = payloads[i];
      if (confirm) assert.equal(Object.keys(saved).length, 66);
      Object.assign(saved, set);
      return { id, valuePatch: set };
    });
  }
  assert.equal(await barrier, null);
  assert.equal(await rt.value.set('k65', 65), undefined);
  expectOps(rt.exchange(), []);
  const h = createHarness({ readyState: 'complete', documentElement: {} });
  h.runScript(false, { runAt: 'document-end', grants, source, values: saved });
  const reopened = h.counts().lastSeenTag;
  for (let i = 0; i < 66; i++) assert.equal(reopened.get('k' + i), i);
}

async function checkWriteBackpressure(createHarness) {
  const rt = execute(createHarness, ['GM_setValue', 'GM.setValue', 'GM_getValue', 'GM.deleteValue'], `
    __onScriptRun({ put: GM_setValue, set: GM.setValue, get: GM_getValue, remove: GM.deleteValue });
  `);
  // Reuse a single key to exercise bridge capacity independently of the storage size.
  const { put, get, set, remove } = rt.value;
  for (let i = 0; i < 64 + 1024; i++) put('busy', i);
  const active = [];
  for (let i = 0; i < 4; i++) active.push(...rt.exchange());
  assert.equal(active.length, 64);
  expectOps(rt.exchange(), []);
  assert.throws(() => put('retry', 9), /Too many queued GM writes/);
  assert.equal(get('retry', 'missing'), 'missing');
  await assert.rejects(remove('busy'), /Too many queued GM writes/);
  assert.equal(get('busy'), 1087);
  const [next] = expectOps(rt.exchange([{ id: active.shift().id }]), ['values']);
  assert.equal(rt.requestData()[0].set.busy, 'n64');
  const retry = set('retry', 9);
  let replies = [...active.map(({ id }) => ({ id })), { id: next }];
  for (let round = 0; round < 64; round++) {
    const requests = rt.exchange(replies);
    assert.equal(requests.length, 16);
    replies = requests.map(({ id }) => ({ id }));
  }
  assert.equal(rt.requestData()[15].set.retry, 'n9');
  expectOps(rt.exchange(replies), []);
  assert.equal(await retry, null);
  assert.equal(get('busy'), 1087);
  assert.equal(get('retry'), 9);

  // Cancelling an unsent request must not let a new write overtake a queued one.
  const mixed = execute(createHarness, ['GM_xmlhttpRequest', 'GM_setValue'], `
    const task = GM_xmlhttpRequest({ url: '/fixture' });
    for (let i = 0; i < 64; i++) GM_setValue('counter', i);
    task.abort();
    GM_setValue('counter', 64);
    __onScriptRun(true);
  `);
  const order = [];
  replies = [];
  for (let round = 0; round < 5; round++) {
    replies = mixed.exchange(replies).map(({ id }) => ({ id }));
    for (const data of mixed.requestData()) order.push(data.set.counter);
  }
  assert.deepEqual(order, Array.from({ length: 65 }, (_, i) => 'n' + i));
}

async function checkSnapshotRollback(createHarness) {
  const h = createHarness({ readyState: 'complete' });
  const values = { ['__proto__']: 'n7', constructor: 'sok', legacy: '{"value":false}', k: 'n1' };
  const rt = h.runScript(false, { values, runAt: 'document-end',
    grants: ['GM_getValue', 'GM_listValues', 'GM.setValues', 'GM.deleteValues', 'GM_addValueChangeListener'],
    source: `
      const events = [];
      GM_addValueChangeListener('k', (key, old, value, remote) => events.push([old, value, remote]));
      __onScriptRun({ get: GM_getValue, keys: GM_listValues, set: GM.setValues, del: GM.deleteValues, events });
    ` });
  const { get, keys, set, del, events } = h.counts().lastSeenTag;
  assert.deepEqual([...keys()], Object.keys(values));
  assert.equal(get('toString', 'missing'), 'missing');
  assert.equal(get('legacy'), false);
  assert.equal(get('__proto__'), 7);
  assert.equal(get('constructor'), 'ok');
  let reads = 0;
  const write = set({ get k() { reads++; return 2; }, ['__proto__']: 42 });
  const remove = del(['k', 'constructor']);
  const [a, b] = expectOps(rt.exchange(), ['values', 'values']);
  expectOps(rt.exchange([{ id: b, error: 'rejected' }, { id: a, error: 'rejected' }]), []);
  await Promise.all([assert.rejects(write, /rejected/), assert.rejects(remove, /rejected/)]);
  assert.equal(reads, 1);
  assert.equal(get('k'), 1);
  assert.equal(get('__proto__'), 7);
  assert.equal(get('constructor'), 'ok');
  assert.deepEqual(structuredClone(events), [[1, 2, false], [2, undefined, false], [undefined, 1, true]]);
}

function checkStorageReplay(createHarness) {
  const h = createHarness({ readyState: 'loading', documentElement: {} });
  const rt = h.runScript(true, {
    grants: ['GM_getValue', 'GM_listValues', 'GM_addValueChangeListener'],
    values: { a: 'n1', gone: 'sremove', b: 'n2', ['__proto__']: 'n0' },
    valueEdits: [
      { a: null, gone: null, ['__proto__']: 's中文' },
      { a: '{"value":3}', b: 'n4', constructor: 'onull' },
    ],
    source: `
      const events = [];
      GM_addValueChangeListener('a', (key, old, value, remote) => events.push([old, value, remote]));
      const keys = GM_listValues();
      __onScriptRun({ keys, initial: keys.map(k => GM_getValue(k)), events });
    `,
  });
  const { keys, initial, events } = h.counts().lastSeenTag;
  assert.deepEqual([...keys], ['b', '__proto__', 'a', 'constructor']);
  assert.deepEqual([...initial], [4, '中文', 3, null]);
  expectOps(rt.exchange(), []);
  assert.equal(events.length, 0);
  expectOps(rt.exchange([], { 'ds-test': { a: 'n5' } }), []);
  assert.deepEqual(structuredClone(events), [[3, 5, true]]);
}

async function checkStorageEdges(createHarness) {
  const rt = execute(createHarness, ['GM_getValue', 'GM_getValues', 'GM_listValues', 'GM_setValues',
    'GM_setValue', 'GM_deleteValue', 'GM.setValues', 'GM.setValue', 'GM.getValues', 'GM_addValueChangeListener'], `
    const calls = [], cycle = {};
    cycle.self = cycle;
    GM_addValueChangeListener('a', (_, old, value) => calls.push(value));
    const read = () => [GM_getValue('k', 99), 'k' in GM_getValues(['k']),
      GM_getValues({ k: 99 }).k, GM_listValues().includes('k')];
    __onScriptRun({ calls, cycle, read, legacy: GM_setValues, batch: GM.setValues, set: GM.setValue,
      remove: GM_deleteValue, get: GM_getValues, modern: GM.getValues });
  `);
  const { calls, cycle, read, legacy, batch, set, remove, get, modern } = rt.value;
  for (const fn of [get, modern]) assert.throws(() => fn(), { name: 'TypeError' });
  assert.throws(() => legacy({ a: 1, cycle }), { name: 'Error' });
  assert.throws(() => batch({ a: 2, cycle }), { name: 'Error' });
  assert.throws(() => set('k', 1n), { name: 'TypeError' });
  assert.deepEqual([...calls], [1, 2]);
  assert.equal(get(['a']).a, 2);
  expectOps(rt.exchange(), []);
  const absent = [99, false, 99, false];
  assert.deepEqual([...read()], absent);
  for (const [input, tag] of [[undefined, '{}'], [null, 'onull'], [false, 'bfalse'], [0, 'n0'],
    ['', 's'], [NaN, 'nNaN'], [Infinity, 'nInfinity'], [-Infinity, 'n-Infinity'], [7, 'n7'], [undefined, '{}']]) {
    const pending = set('k', input);
    const expected = input === undefined ? [99, false, 99, true] : [input, true, input, true];
    assert.deepEqual([...read()], expected);
    const [id] = expectOps(rt.exchange(), ['values']);
    assert.equal(rt.requestData()[0].set.k, tag);
    expectOps(rt.exchange([{ id, valuePatch: { k: input === undefined ? null : tag } }]), []);
    assert.equal(await pending, null);
    assert.deepEqual([...read()], expected);
    assert.equal(await set('k', input), undefined);
  }
  remove('k');
  expectOps(rt.exchange(), []);
  assert.deepEqual([...read()], absent);
  const seedTask = set('k', 5);
  const [seed] = expectOps(rt.exchange(), ['values']);
  expectOps(rt.exchange([{ id: seed }]), []);
  await seedTask;
  const reset = batch({ k: undefined });
  const [id] = expectOps(rt.exchange(), ['values']);
  expectOps(rt.exchange([{ id, error: 'fixture', valuePatch: { k: '{"value":5}' } }]), []);
  await assert.rejects(reset, /fixture/);
  assert.deepEqual([...read()], [5, true, 5, true]);
}

async function checkListenerOrder(createHarness) {
  // V10/V11: snapshot the listener list; post nested writes before continuing the outer batch.
  const rt = execute(createHarness, ['GM_addValueChangeListener', 'GM_removeValueChangeListener',
    'GM_setValue', 'GM_setValues', 'GM_getValue', 'GM_deleteValue'], `
    const events = [];
    const first = () => {
      GM_removeValueChangeListener(second);
      GM_setValue('b', 2);
    };
    const id = GM_addValueChangeListener('a', first);
    const duplicate = GM_addValueChangeListener('a', first);
    const second = GM_addValueChangeListener('a', () => events.push('second'));
    GM_addValueChangeListener('b', (k, old, val, remote) => events.push([old, val, remote]));
    GM_setValues({ a: 1, b: 1 });
    __onScriptRun({ same: id === duplicate, events, read: () => GM_getValue('b'),
      again: () => GM_setValue('a', 2), remove: () => GM_deleteValue('b') });
  `);
  assert(rt.value.same);
  const [inner, outer] = expectOps(rt.exchange(), ['values', 'values']);
  expectOps(rt.exchange([{ id: inner }, { id: outer }]), []);
  assert.equal(rt.value.read(), 1);
  rt.value.again();
  const [again, same] = expectOps(rt.exchange(), ['values', 'values']);
  expectOps(rt.exchange([{ id: again }, { id: same }]), []);
  rt.value.remove();
  const [remove] = expectOps(rt.exchange(), ['values']);
  expectOps(rt.exchange([{ id: remove, error: 'fixture', values: { b: '{"value":2}' } }]), []);
  assert.deepEqual(structuredClone(rt.value.events), [[undefined, 2, false], 'second',
    [2, 1, false], [1, 2, false], [2, undefined, false], [undefined, 2, true]]);
  assert.equal(rt.value.read(), 2);
}

function checkValueEncoding(createHarness) {
  const rt = execute(createHarness, ['GM_setValue', 'GM_addValueChangeListener'], `
    const events = [];
    GM_addValueChangeListener('k', (_, old, value, remote) => events.push([value, remote]));
    __onScriptRun({ events, write: value => GM_setValue('k', value) });
  `);
  const local = { path: 'a/b', scale: 0.00001 };
  const saved = '{"value":{"path":"a\\/b","scale":1.0E-5}}';
  rt.value.write(local);
  const [id] = expectOps(rt.exchange(), ['values']);
  expectOps(rt.exchange([{ id, valuePatch: { k: saved } }]), []);
  rt.value.write(local);
  expectOps(rt.exchange(), []);
  const remote = { ...local, path: 'a/c' };
  expectOps(rt.exchange([], { 'ds-test': { k: JSON.stringify({ value: remote }) } }), []);
  expectOps(rt.exchange([], { 'ds-test': {} }), []);
  assert.deepEqual(structuredClone(rt.value.events), [[local, false], [remote, true], [undefined, true]]);
}

// V12: retire the writer before acknowledgement. Only the live peer receives the
// persisted change. A reopened document starts from the same snapshot, without replay.
function checkReopen(createHarness) {
  const open = values => {
    const h = createHarness({ readyState: 'complete' });
    const rt = h.runScript(false, { runAt: 'document-end', values,
      grants: ['GM_getValue', 'GM_setValue', 'GM_addValueChangeListener'],
      source: `
        const changes = [];
        GM_addValueChangeListener('k', (key, old, val, remote) => changes.push([old, val, remote]));
        __onScriptRun({ changes, write: () => GM_setValue('k', 2), read: () => GM_getValue('k') });
      ` });
    assert.equal(rt.snapshot().error, '');
    return { ...rt, ...h.counts().lastSeenTag };
  };
  const peer = open({ k: '{"value":1}' });
  const startWrite = () => {
    const writer = open({ k: '{"value":1}' });
    writer.write();
    return expectOps(writer.exchange(), ['values'])[0];
  };
  const oldId = startWrite();
  const saved = { k: 'n2' };
  for (let i = 0; i < 2; i++) expectOps(peer.exchange([], { 'ds-test': saved }), []);
  assert.deepEqual(structuredClone(peer.changes), [[1, 2, true]]);
  const reopened = open(saved);
  expectOps(reopened.exchange([{ id: oldId, values: { k: '{"value":1}' } }]), []);
  assert.equal(reopened.changes.length, 0);
  assert.equal(reopened.read(), 2);
  assert.equal(peer.read(), 2);
}

// R01-R03: validation happens before anything can reach the host, including HTTP downloads.
// F02, F04, F06 and F07: only a final host reply can confirm publication.
async function checkDownloadResults(createHarness) {
  // Exercise the CDP reader beyond 32 bits with a virtual Blob and a real three-byte slice.
  const tail = 2 ** 32 + 17;
  class LargeBlob extends Blob {
    get size() { return super.size + tail + 3; }
    slice(start, end) {
      assert.equal(start, tail);
      assert.equal(end, tail + 3);
      return new Blob([new Uint8Array([0, 127, 255])]);
    }
  }
  const large = execute(opts => createHarness({ ...opts, pageGlobals: { Blob: LargeBlob } }),
    ['GM_download'], `__onScriptRun(url => GM_download({ url, name: 'large.bin' }));`);
  const handle = large.value(new LargeBlob());
  await tick();
  const [largeId] = expectOps(large.exchange(), ['download']);
  assert.equal(large.requestData()[0].streamSize, tail + 3);
  assert.equal(large.readUpload(largeId, tail, 4), null);
  assert.equal(await large.readUpload(largeId, tail, 3), 'AH//');
  handle.abort();
  assert.equal(large.readUpload(largeId, tail, 1), null);
  for (const name of ['GM_download', 'GM.download']) {
    const modern = name === 'GM.download';
    const rt = execute(createHarness, [name], `
      __onScriptRun(options => {
        const events = [];
        const task = ${name}({ url: '/fixture', name: 'fixture.bin', ...options,
          onload() { events.push('load'); }, onabort() { events.push('abort'); },
          onerror(e) { events.push(e instanceof Error ? 'invalid' : e.error); },
          onprogress() { events.push('progress'); }, onloadend() { events.push('end'); } });
        task?.then?.(() => events.push('resolve'), () => events.push('reject'));
        return { events, task };
      });
    `);
    const prefix = '界'.repeat(59);
    for (const options of [{ name: '' }, { name: '.' }, { name: '..' }, { name: 'a/b' }, { name: 'a\\b' },
      { name: prefix + 'abcd' }, { conflictAction: 'overwrite' }, { conflictAction: 'prompt' }, { name: '   ' }]) {
      const { events, task } = rt.value(options);
      await tick();
      assert.equal(rt.exchange().length, 0, 'invalid filename or policy dispatched');
      assert.equal(events.join(), 'invalid');
      assert.equal(typeof task?.abort, 'undefined');
    }
    for (const phase of ['write', 'publish', 'picker', 'success']) {
      const { events, task } = rt.value({ saveAs: phase === 'picker', conflictAction: 'uniquify',
        name: prefix + (phase === 'write' ? 'ab' : 'abc') });
      const [id] = expectOps(rt.exchange(), ['download']);
      const progress = { id, more: true, event: 'downloadProgress', sequence: 1, loaded: 1, total: 1 };
      expectOps(rt.exchange([progress, progress]), []);
      if (phase === 'picker') expectOps(rt.exchange([{ id, more: true, event: 'downloadSaving' }]), []);
      assert.equal(events.join(), 'progress');
      const done = { id, result: { loaded: 1, status: 200 } };
      if (phase === 'picker') {
        task.abort(); task.abort();
        const [cancel] = expectOps(rt.exchange(), ['abort']);
        expectOps(rt.exchange([{ id: cancel }]), []);
      } else expectOps(rt.exchange([phase === 'success' ? done : { id, error: phase }]), []);
      expectOps(rt.exchange([done, { ...progress, sequence: 2 }]), []);
      task.abort();
      await tick();
      const terminal = phase === 'success' ? 'load' : phase === 'picker' ? 'abort' : 'not_succeeded';
      const settlement = modern && phase !== 'picker' ? (phase === 'success' ? ',resolve' : ',reject') : '';
      assert.equal(events.join(), 'progress,' + terminal + ',end' + settlement);
      expectOps(rt.exchange(), []);
    }
    // The host pulls only the requested ranges, including the short final chunk.
    const bytes = new Uint8Array(384 * 1024 + 1);
    bytes.set([0, 127, 255], bytes.length - 3);
    const file = rt.value({ url: new Blob([bytes]) });
    await tick();
    const [source] = expectOps(rt.exchange(), ['download']);
    const [data] = rt.requestData();
    assert.equal(data.streamSize, bytes.length);
    assert.equal(data.progress, true);
    assert(!('base64' in data || 'uploadSize' in data));
    assert.equal(rt.readUpload(source, 0, 1, 'other'), null);
    assert.equal(rt.readUpload(source, 0, bytes.length), null);
    assert.equal(rt.readUpload(source, bytes.length, 1), null);
    assert.equal(await rt.readUpload(source, bytes.length - 3, 3), 'AH//');
    assert.equal(await rt.readUpload(source, bytes.length - 1, 1), '/w==');
    expectOps(rt.exchange([{ id: source, more: true, event: 'downloadProgress',
      sequence: 1, loaded: bytes.length, total: bytes.length },
    { id: source, result: { loaded: bytes.length } }]), []);
    assert.equal(rt.readUpload(source, 0, 1), null);
    if (modern) {
      const result = await file.task;
      assert.deepEqual(new Uint8Array(await result.response.arrayBuffer()), bytes);
    }
    await tick();
    assert.equal(file.events.join(), 'progress,load,end' + (modern ? ',resolve' : ''));
    // A local file uses one request slot. Abort invalidates its reader immediately.
    const local = rt.value({ url: new Blob(['fixture']) });
    await tick();
    const [transfer] = expectOps(rt.exchange(), ['download']);
    assert.equal(await rt.readUpload(transfer, 0, 7), 'Zml4dHVyZQ==');
    local.task.abort(); local.task.abort();
    assert.equal(rt.readUpload(transfer, 0, 1), null);
    const [cancel] = expectOps(rt.exchange(), ['abort']);
    expectOps(rt.exchange([{ id: transfer, result: { loaded: 7 } }, { id: cancel }]), []);
    await tick();
    assert.equal(local.events.join(), 'abort,end');
    expectOps(rt.exchange(), []);
    const early = rt.value({ url: new Blob(['fixture']) });
    early.task.abort(); early.task.abort();
    await tick();
    assert.equal(early.events.join(), 'abort,end');
    expectOps(rt.exchange(), []);
  }
}


// Drive the same host replies through all five entry points, including reentrant aborts.
async function checkTransferContract(createHarness) {
  for (const name of ['GM_xmlhttpRequest', 'GM.xmlHttpRequest', 'GM.xmlhttpRequest', 'GM_download', 'GM.download']) {
    const download = name.endsWith('download'), modern = name === 'GM.xmlHttpRequest' || name === 'GM.download';
    const rt = execute(createHarness, [name], `
      __onScriptRun(mode => {
        const trace = [], context = {};
        let task, terminal;
        function record(kind, result) {
          terminal = result;
          trace.push(kind, result.context === context, result.readyState, result.status);
          task.abort();
          if (mode === 'throw') throw Error('sync');
        }
        const input = {
          url: '/fixture', name: 'fixture.bin', context,
          onloadstart() { trace.push('start'); if (mode === 'cancel') task.abort(); },
          onload: r => record('load', r), onerror: r => record('error', r),
          ontimeout: r => record('timeout', r), onabort: r => record('abort', r),
          async onloadend() { trace.push('end'); if (mode === 'throw') throw new TypeError('async'); }
        };
        task = ${name}(input);
        input.onerror = input.onload = () => trace.push('mutated');
        task.then?.(r => trace.push('resolve', r === terminal), r => trace.push('reject', r === terminal));
        return { task, trace };
      });
    `);
    for (const [mode, reply, event] of [
      ['throw', { result: { status: 200 } }, 'load'],
      ['cancel', { result: { status: 200 } }, 'abort'],
      ['timeout', { timeout: true }, 'timeout'],
      ['empty', { error: '' }, 'error'],
      ['truncated', { streamed: true, result: { status: 200, loaded: 3 } }, 'error'],
    ]) {
      const { task, trace } = rt.value(mode);
      const [id] = expectOps(rt.exchange(), [download ? 'download' : 'xhr']);
      await tick();
      const cancels = expectOps(rt.exchange(), mode === 'cancel' ? ['abort'] : []);
      const done = { id, ...reply };
      expectOps(rt.exchange([done, done, { id, error: 'late' }, ...cancels.map(id => ({ id }))]), []);
      task.abort();
      await tick();
      const success = event === 'load';
      const expected = ['start', event, true, 4, success ? 200 : 0, 'end'];
      if (modern && (success || event === 'error')) expected.push(success ? 'resolve' : 'reject', true);
      assert.deepEqual(Array.from(trace), expected, name + '/' + mode);
      expectOps(rt.exchange(), []);
      assert.deepEqual(rt.errors(), mode === 'throw' ? [['TypeError', 1]] : [], name + '/' + mode);
      assert.equal(rt.snapshot().status, 'injected');
    }
  }
}

// Observe callback delivery independently from the returned task.
async function checkCallbackRejections(createHarness) {
  for (const name of ['GM.xmlHttpRequest', 'GM.xmlhttpRequest', 'GM.download']) {
    const download = name === 'GM.download';
    const rt = execute(createHarness, [name], `
      __onScriptRun((event, valid) => {
        const seen = [];
        const options = { name: 'fixture.bin', [event]: error => seen.push(error) };
        if (valid) options.url = '/fixture';
        return { task: ${name}(options), seen };
      });
    `);
    for (const [event, reply] of [
      ['onerror', null], ['onerror', { error: 'offline' }], ['ontimeout', { timeout: true }],
      ['onabort', { aborted: true }],
    ]) {
      const { task, seen } = rt.value(event, !!reply);
      let settled;
      if (reply) {
        assert.equal(typeof task.abort, 'function');
        assert.equal(typeof task.then, name === 'GM.xmlhttpRequest' ? 'undefined' : 'function');
        task.then?.(() => { settled = 'load'; }, e => { settled = e; });
        const [id] = expectOps(rt.exchange(), [download ? 'download' : 'xhr']);
        expectOps(rt.exchange([{ id, ...reply }]), []);
      } else {
        assert.equal(task, undefined);
        expectOps(rt.exchange(), []);
      }
      await tick();
      assert.equal(seen.length, 1, name + '/' + event);
      assert.equal(settled, reply?.error && task.then ? seen[0] : undefined);
    }
  }
}

async function checkCallbackIsolation(createHarness) {
  const rt = execute(createHarness, ['GM_setClipboard', 'GM_notification', 'GM_addValueChangeListener',
    'GM_setValue', 'GM_cookie', 'GM_registerMenuCommand', 'GM_openInTab'], `
    const calls = [];
    const fail = async name => { calls.push(name); await 0; throw TypeError(name); };
    GM_registerMenuCommand('broken', () => fail('menu'));
    GM_addValueChangeListener('key', () => fail('value'));
    GM_setValue('key', 1);
    GM_setClipboard('fixture', 'text', () => fail('clipboard'));
    GM_notification({text:'fixture', onclick: () => fail('click'), ondone: () => fail('close')});
    GM_cookie.list({}, () => fail('cookie'));
    GM_openInTab('/test').onclose = () => fail('child');
    __onScriptRun(calls);
  `);
  const ids = expectOps(rt.exchange(), ['values', 'clipboard', 'notification', 'cookie', 'openTab']);
  const tab = rt.requestData()[ids.length - 1].tab;
  assert.equal(rt.command('broken'), true);
  const replies = ids.map((id, i) => ({ id, result: i === 2 ? true : null }));
  replies.push({ event: 'tabClosed', tab });
  expectOps(rt.exchange(replies), []);
  await tick();
  assert.equal(rt.value.join(), 'value,menu,clipboard,click,close,cookie,child');
  expectOps(rt.exchange(replies), []);
  assert.deepEqual(rt.errors(), [['TypeError', 7]]);
  assert.equal(rt.snapshot().status, 'injected');
  await tick();
  expectOps(rt.exchange(), []);
  assert.deepEqual(rt.errors(), []);
}

async function checkRequestValidation(createHarness) {
  for (const name of ['GM_xmlhttpRequest', 'GM.xmlHttpRequest', 'GM.xmlhttpRequest', 'GM_download', 'GM.download']) {
    const download = name.endsWith('download');
    const modern = name === 'GM.xmlHttpRequest' || name === 'GM.download';
    const rt = execute(createHarness, [name], `
      __onScriptRun((options, onerror, events = []) => {
        const task = ${name}({name:'fixture.txt', ...options, onerror,
          onloadend() { events.push('end'); }});
        task?.catch?.(error => events.push(error));
        return task;
      });
    `);
    const failure = new RangeError('callback');
    assert.throws(() => rt.value({}, () => { throw failure; }), error => error === failure);
    assert.throws(() => rt.value({}), /url/i);
    let missing;
    assert.equal(rt.value({}, e => { missing = e; }), undefined);
    assert.match(missing.message, /url/i);
    expectOps(rt.exchange(), []);

    const invalid = [{ url: '' }, { method: 'bad method' }, { headers: { 'bad name': 'x' } }];
    for (const method of ['GET', 'HEAD', 'POST']) invalid.push({ method, data: new FormData() });
    for (const bad of invalid) {
      const events = [];
      const task = rt.value({ url: '/fixture', ...bad }, e => events.push(e), events);
      assert.equal(typeof task.abort, 'function');
      assert.equal(typeof task.then, modern ? 'function' : 'undefined');
      assert.deepEqual(events, []);
      await tick();
      assert.equal(events[0]?.name, 'Error');
      if (bad.data) assert.match(events[0].message, /FormData object could not be cloned/);
      assert.deepEqual(events, modern ? [events[0], events[0]] : [events[0]]);
      task.abort();
      expectOps(rt.exchange(), []);
    }
    for (const [timeout, expected, redirect, fetch] of [
      [-1, 0, 'manual', false], [3200.5, 3200, 'error', true], [2147483648, 2147483647, 'unknown', false],
    ]) {
      const task = rt.value({ url: '/fixture', timeout, redirect, fetch, synchronous: true,
        cookie: '', cookiePartition: {}, nocache: true, revalidate: true, withCredentials: false });
      expectOps(rt.exchange(), [download ? 'download' : 'xhr']);
      const [data] = rt.requestData();
      assert.equal(data.anonymous, true);
      for (const opt of ['redirect', 'cookiePartition', 'cookie', 'fetch', 'returnBody']) assert(!(opt in data));
      assert(!Object.keys(data.headers).some(k => /^(cache-control|pragma)$/i.test(k)));
      assert(data.timeout <= expected && data.timeout >= expected - 100 && (expected || data.timeout === 0));
      task.abort();
      const [id] = expectOps(rt.exchange(), ['abort']);
      expectOps(rt.exchange([{ id }]), []);
    }
  }
}

async function checkRequestBodies(createHarness) {
  const rt = execute(createHarness, ['GM.xmlHttpRequest'], `
    __onScriptRun((data, binary) => GM.xmlHttpRequest({url:'/fixture', method:'POST',
      responseType:'stream', data, binary}));
  `);
  for (const [input, binary, expected] of [
    [{a: 1}, false, '[object Object]'], ['é', true, 'é'], [Uint8Array.of(65, 66), true, '65,66'],
    [new URLSearchParams({a:'b c'}), false, 'a=b+c'], [Uint8Array.of(1, 65, 66).subarray(1), false, 'AB'],
  ]) {
    const task = rt.value(input, binary);
    const [id] = expectOps(rt.exchange(), ['xhr']);
    const [data] = rt.requestData();
    const bytes = data.body ? Buffer.from(data.body, 'base64') : Buffer.from(data.data);
    assert.deepEqual(bytes, Buffer.from(expected));
    rt.exchange([{id, result:{status:200, responseText:'ok'}}]);
    assert.equal((await task).response, 'ok');
  }
}

async function checkChunkedBodies(createHarness) {
  for (const name of ['GM.xmlHttpRequest', 'GM.download']) {
    const rt = execute(createHarness, [name], `
      __onScriptRun(data => ${name}({url:'/upload', method:'POST', name:'file.bin', data}));
    `);
    const input = new Uint8Array(700003).fill(65);
    const original = Buffer.from(input);
    for (const body of [input, new Blob([original]), new ReadableStream({
      start(c) { c.enqueue(new Uint8Array(original)); c.close(); }
    }), 'A'.repeat(input.length)]) {
      const task = rt.value(body);
      input.fill(66);
      await tick();
      const [id] = expectOps(rt.exchange(), [name === 'GM.download' ? 'download' : 'xhr']);
      const [data] = rt.requestData();
      assert.equal(data.uploadSize, original.length);
      assert(!('body' in data || 'data' in data));
      assert.equal(rt.readUpload(id, 0, 1, 'another-script'), null);
      assert.equal(rt.readUpload(id, original.length, 1), null);
      assert.equal(rt.readUpload(id, 0, original.length), null);
      const read = async (offset, size) => Buffer.from(await rt.readUpload(id, offset, size), 'base64');
      for (let offset = 0; offset < original.length; offset += 192 * 1024) {
        const part = original.subarray(offset, offset + 192 * 1024);
        assert.deepEqual(await read(offset, part.length), part);
      }
      assert.deepEqual(await read(0, 3), original.subarray(0, 3));
      task.abort();
      assert.equal(rt.readUpload(id, 0, 1), null);
      const [abort] = expectOps(rt.exchange(), ['abort']);
      rt.exchange([{id:abort}]);
    }
  }
}

async function checkArrayBufferChunks(createHarness) {
  const rt = execute(createHarness, ['GM.xmlHttpRequest'], `
    __onScriptRun(() => GM.xmlHttpRequest({url:'/binary',responseType:'arraybuffer'}));
  `);
  for (const total of [5, 0, 4, 6]) {
    const task = rt.value();
    const [id] = expectOps(rt.exchange(), ['xhr']);
    const result = {status:200, bodyStream:true, total, lengthComputable:!!total};
    rt.exchange([{id, more:true, event:'xhrEvent', phase:'headers', result}]);
    const chunk = {id, more:true, event:'xhrData', offset:0, base64:'AQID'};
    rt.exchange([chunk, chunk, {...chunk, offset:3, base64:'BAU='}]);
    rt.exchange([{id, streamed:true, result:{...result, loaded:5}}]);
    if (total === 4 || total === 6) await assert.rejects(task, e => e.status === 0);
    else assert.deepEqual(Array.from(new Uint8Array((await task).response)), [1,2,3,4,5]);
  }
}

async function checkUploadPreparation(createHarness) {
  for (const name of ['GM.xmlHttpRequest', 'GM.download']) {
    const rt = execute(createHarness, [name], `
      __onScriptRun((data, timeout, events) => {
        const task = ${name}({url:'/upload', method:'POST', name:'test.bin', data, timeout,
          ontimeout(){events.push('timeout')}, onerror(){events.push('error')},
          onabort(){events.push('abort')}, onloadend(){events.push('end')}});
        task.then(() => events.push('success'), () => events.push('rejected'));
        return task;
      });
    `);
    for (const reason of ['', Object.create(null), { get message() { throw Error('unreadable'); } }]) {
      const events = [];
      const body = new ReadableStream({ start(c) { c.error(reason); } });
      const task = rt.value(body, 1000, events);
      await tick();
      assert.deepEqual(events, ['error', 'end', 'rejected'], name);
      assert(!body.locked, name);
      task.abort();
      await tick();
      assert.equal(events.length, 3);
      expectOps(rt.exchange(), []);
    }
    for (const overflow of [false, true]) {
      let cancelled = false;
      const events = [];
      const body = new ReadableStream({
        start(c) {
          if (overflow) {
            c.enqueue(new Uint8Array(16 * 1024 * 1024));
            c.enqueue(new Uint8Array(1));
          }
        },
        cancel() { cancelled = true; },
      });
      const task = rt.value(body, overflow ? 0 : 30, events);
      await new Promise(resolve => setTimeout(resolve, 90));
      assert.deepEqual(events, overflow ? ['error', 'end', 'rejected'] : ['timeout', 'end'], name);
      assert(cancelled && !body.locked, name);
      task.abort();
      await tick();
      assert.equal(events.length, overflow ? 3 : 2);
      expectOps(rt.exchange(), []);
    }
  }
}

// R04/R06/R07: deliver both orders explicitly, including a duplicate completion and late progress.
async function checkTerminals(createHarness, name) {
  const rt = execute(createHarness, [name], `
    __onScriptRun((responseType, faulty) => {
      const events = [], context = {};
      const record = (type, e) => events.push([type, e.context === context, e.status, e.response]);
      const task = ${name}({ url: '/fixture', responseType, context,
        onprogress() { events.push(['progress']); if (faulty) throw Error('fixture progress'); },
        onload(e) { record('load', e); if (faulty) return Promise.reject(Error('fixture load')); },
        onerror(e) { record('error', e); }, ontimeout(e) { record('timeout', e); },
        onloadend() { events.push(['end']); } });
      task.then?.(e => record('resolve', e), e => record('reject', e));
      return { events, abort: task.abort };
    });
  `);
  for (const [type, text, expected, status] of [
    ['json', '{"ok":true}', { ok: true }, 404], ['json', '{', null, 200], ['', '', '', 200],
    ['', 'late', null, 0],
  ]) {
    const request = rt.value(type, status === 404);
    const [id] = expectOps(rt.exchange(), ['xhr']);
    const progress = { id, more: true, event: 'xhrEvent', sequence: 1, phase: 'progress', result: { loaded: 1 } };
    const load = { id, result: { status: status || 200, responseText: text } };
    const timeout = { id, timeout: true, error: 'fixture timeout' };
    if (status === 404) expectOps(rt.exchange([progress]), []);
    const first = status ? load : timeout;
    expectOps(rt.exchange([first]), []);
    request.abort();
    expectOps(rt.exchange([status ? timeout : load, first, { ...progress, sequence: 2 }]), []);
    await tick();
    const events = [[status ? 'load' : 'timeout', true, status, expected], ['end']];
    if (status === 404) events.unshift(['progress']);
    if (name === 'GM.xmlHttpRequest' && status) events.push(['resolve', true, status, expected]);
    assert.deepEqual(JSON.parse(JSON.stringify(request.events)), events, name);
  }
}

async function checkSmallResponseEvents(createHarness, name) {
  const rt = execute(createHarness, [name], `
    const trace = [];
    const task = ${name}({url:'/fixture', method:'POST', data:'hello',
      upload:{onprogress(e){ trace.push('up'+e.loaded); }},
      onloadstart(e){ trace.push('start'+e.readyState); },
      onreadystatechange(e){ trace.push(e.readyState); },
      onprogress(e){ trace.push('progress'+e.readyState, e.responseText); },
      onload(e){ trace.push('mime' in e, e.response); },
      onloadend(){ trace.push('end'); }});
    __onScriptRun({task,trace});
  `);
  const [id] = expectOps(rt.exchange(), ['xhr']);
  const data = {status:200, bodyStream:true, mime:'text/plain', lengthComputable:true, total:5};
  const event = {id, more:true, event:'xhrEvent'};
  rt.exchange([{...event, phase:'upload', loaded:0, total:5}, {...event, phase:'upload', loaded:5, total:5},
    {...event, phase:'headers', result:data}, {id, more:true, event:'xhrData', offset:0, base64:'aGVsbG8='},
    {id, streamed:true, result:{...data,loaded:5}}]);
  assert.deepEqual(Array.from(rt.value.trace), ['start1','up5',2,4,'progress4','hello',false,'hello','end']);
  if (name === 'GM.xmlHttpRequest') assert.equal((await rt.value.task).response, 'hello');
}

async function checkTextProgress(createHarness, name) {
  // Count how often decoded chunks are consumed, independent of machine speed.
  let consumed = 0;
  class CountingDecoder extends TextDecoder {
    decode(...args) {
      const text = super.decode(...args);
      return { toString() { consumed += text.length; return text; } };
    }
  }
  const h = createHarness({ readyState: 'complete', documentElement: {}, pageGlobals: { TextDecoder: CountingDecoder } });
  const rt = h.runScript(false, { runAt: 'document-end', grants: [name], source: `
    const progress = [], states = [];
    const task = ${name}({ url: '/fixture', responseType: 'json',
      onreadystatechange(e) { if (e.readyState === 3) states.push(e); },
      onprogress(e) { progress.push(e); },
      onload(e) { states.push(e); } });
    __onScriptRun({ task, progress, states });
  ` });
  const { task, progress, states } = h.counts().lastSeenTag;
  const [id] = expectOps(rt.exchange(), ['xhr']);
  const result = { status: 200, bodyStream: true, mime: 'application/json' };
  expectOps(rt.exchange([{ id, more: true, event: 'xhrEvent', sequence: 1, phase: 'headers', result }]), []);
  const text = '{"label":"大文本","n":12345}';
  const bytes = Buffer.from(text);
  // Single-byte chunks also split UTF-8 characters across callbacks.
  for (let offset = 0; offset < bytes.length; offset++) {
    expectOps(rt.exchange([{ id, more: true, event: 'xhrData', offset,
      base64: bytes.subarray(offset, offset + 1).toString('base64') }]), []);
  }
  expectOps(rt.exchange([{ id, streamed: true, result: { ...result, loaded: bytes.length } }]), []);
  if (name === 'GM.xmlHttpRequest') assert.equal((await task).responseText, text);
  assert.equal(progress.length, bytes.length);
  assert.equal(states.length, bytes.length + 1);
  assert.ok(consumed <= text.length, name + ': progress rebuilt earlier text chunks ' + consumed);
  // Read saved events after completion, newest first, including partial JSON.
  const decoder = new TextDecoder();
  const prefixes = [];
  let prefix = '';
  for (const byte of bytes) prefixes.push(prefix += decoder.decode(Uint8Array.of(byte), { stream: true }));
  for (let i = bytes.length - 1; i >= 0; i--) {
    assert.equal(progress[i].loaded, i + 1);
    assert.equal(progress[i].responseText, prefixes[i]);
    assert.equal(states[i].responseText, prefixes[i]);
    assert.equal(progress[i].response, states.at(-1).response);
  }
  assert.equal(states.at(-1).responseText, text);
  assert.equal(JSON.stringify(states.at(-1).response), text);
  assert.equal(progress.at(-1).response, states.at(-1).response);
}

// A typed response read during progress or DONE must still be available to load and await.
async function checkImmediateResponse(createHarness, name) {
  const text = '{"n":42}';
  for (const type of ['', 'text', 'json']) for (const phase of ['control', 'progress', 'done']) {
    const rt = execute(createHarness, [name], `
      const reads = [];
      const task = ${name}({url:'/fixture', responseType:'${type}',
        onprogress(e) { if ('${phase}' === 'progress') reads.push(e.response); },
        onreadystatechange(e) { if ('${phase}' === 'done' && e.readyState === 4) reads.push(e.response); },
        onload(e) { reads.push(e.response); }});
      __onScriptRun({task, reads});
    `);
    const [id] = expectOps(rt.exchange(), ['xhr']);
    const result = { status: 200, bodyStream: true, mime: 'application/json' };
    rt.exchange([{ id, more: true, event: 'xhrEvent', phase: 'headers', result }]);
    rt.exchange([{ id, more: true, event: 'xhrData', offset: 0, base64: Buffer.from(text).toString('base64') }]);
    rt.exchange([{ id, streamed: true, result: { ...result, loaded: text.length } }]);
    const { task, reads } = rt.value;
    assert.equal(reads.length, phase === 'control' ? 1 : 2);
    assert.equal(type === 'json' ? JSON.stringify(reads[0]) : reads[0], text);
    assert.equal(reads.at(-1), reads[0], name + ' ' + type + ' ' + phase);
    if (name === 'GM.xmlHttpRequest') assert.equal((await task).response, reads[0]);
  }
}

// Native policy is tested separately. Here only the shape and lifetime of replies are under test.
async function checkCookieReplies(createHarness) {
  for (const method of ['list', 'set', 'delete']) {
    const list = method === 'list';
    const rt = execute(createHarness, ['GM.cookie', 'GM_cookie'], `
      const calls = [];
      __onScriptRun({ calls, invoke() {
        const options = { name: 'fixture' };
        const result = GM.cookie.${method}(options).catch(e => [e instanceof Error, e.message]);
        const returned = GM_cookie.${method}(options, (...args) => { calls.push(args); throw Error('fixture callback'); });
        const post = GM_cookie.${method}(options);
        return { result, returned, post };
      } });
    `);
    for (const error of ['inactive tab', list ? 'result limit' : 'permission denied', undefined]) {
      const { result, returned, post } = rt.value.invoke();
      assert.equal(returned, undefined);
      assert.equal(post, undefined);
      const ids = expectOps(rt.exchange(), ['cookie', 'cookie', 'cookie']);
      const replies = ids.map((id, i) => ({ id, ...(error && i !== 2 ? { error } : { result: list ? [] : null }) }));
      expectOps(rt.exchange(replies), []);
      expectOps(rt.exchange(replies), []);
      await tick();
      assert.equal(rt.value.calls.length, 1);
      const args = rt.value.calls.pop();
      assert.equal(args.length, list ? 2 : 1);
      assert.equal(args.at(-1), error);
      if (list) assert.equal(JSON.stringify(args[0]), error ? undefined : '[]');
      assert.equal(JSON.stringify(await result), error ? JSON.stringify([true, error]) : list ? '[]' : 'null');
    }
  }
}

async function checkAbort(createHarness, name) {
  const rt = execute(createHarness, [name], `
    const events = [];
    const methods = [typeof GM_xmlhttpRequest, typeof GM.xmlHttpRequest, typeof GM.xmlhttpRequest,
      typeof GM_xmlHttpRequest];
    const task = ${name}({ url: '/fixture', onabort: () => events.push('abort'),
      onload: () => events.push('load'), onloadend: () => events.push('end') });
    if (task instanceof Promise) task.then(() => events.push('ok'), () => events.push('fail'));
    __onScriptRun({ methods: methods.join(','), abort: task.abort, then: typeof task.then,
      promise: task instanceof Promise, trace: () => events.join(',') });
  `);
  const modern = name === 'GM.xmlHttpRequest' || name === 'GM.download';
  assert.equal(rt.value.methods, ['GM_xmlhttpRequest', 'GM.xmlHttpRequest', 'GM.xmlhttpRequest',
    'GM_xmlHttpRequest'].map(key => key === name ? 'function' : 'undefined').join(','));
  assert.equal(rt.value.promise, modern);
  assert.equal(rt.value.then, modern ? 'function' : 'undefined');
  const [id] = expectOps(rt.exchange(), ['xhr']);
  await tick();
  const { abort } = rt.value;
  abort();
  abort();
  const [cancel] = expectOps(rt.exchange(), ['abort']);
  expectOps(rt.exchange([{ id, result: { status: 200 } }, { id: cancel }]), []);
  await tick();
  assert.equal(rt.value.trace(), 'abort,end');
}

// Batch 6: keep all generated clipboard and notification data inside the mock transport.
async function checkSystemActions(createHarness, prefix) {
  const notify = prefix + 'notification';
  const rt = execute(createHarness, [notify], `
    const events = [];
    __onScriptRun({ events, create: opts => ${notify}({ text: 'fixture', ...opts,
      onclick(e) { e.preventDefault(); events.push('click'); }, ondone() { events.push('done'); } }) });
  `);
  const { create, events } = rt.value;
  for (const [key, limit] of [['text', 4096], ['title', 160], ['tag', 128], ['timeout', 86400000], ['zombieTimeout', 86400000]]) {
    const option = n => ({ [key]: key.toLowerCase().endsWith('timeout') ? n : 'x'.repeat(n) });
    assert.throws(() => create(option(limit + 1)));
    expectOps(rt.exchange(), []);
    create(option(limit));
    const [id] = expectOps(rt.exchange(), ['notification']);
    expectOps(rt.exchange([{ id, error: 'denied' }]), []);
  }
  assert.throws(() => create({ highlight: true }));
  assert.equal(events.length, 0);
  const handle = create({ tag: 'fixture' });
  const [id] = expectOps(rt.exchange(), ['notification']);
  const first = handle.remove();
  assert.equal(first, handle.remove());
  const [failed] = expectOps(rt.exchange(), ['notificationRemove']);
  expectOps(rt.exchange([{ id: failed, error: 'fixture' }]), []);
  await assert.rejects(first, /fixture/);
  const retry = handle.remove();
  const [removed] = expectOps(rt.exchange(), ['notificationRemove']);
  expectOps(rt.exchange([{ id: removed }, { id }, { id, result: true }]), []);
  await retry;
  await handle.remove();
  expectOps(rt.exchange(), []);
  create({});
  const [click] = expectOps(rt.exchange(), ['notification']);
  expectOps(rt.exchange([{ id: click, result: true, link: 'fixture' }, { id: click }]), []);
  assert.equal(events.join(), 'done,click,done');

  const clipboard = prefix + 'setClipboard';
  const clip = execute(createHarness, [clipboard], `
    let count = 0;
    __onScriptRun({ count: () => count, copy: (text, type) => ${clipboard}(text, type, () => count++) });
  `);
  const sample = '界'.repeat(21845);
  assert.throws(() => clip.value.copy(sample + 'ab', 'text'), /64 KiB/);
  assert.throws(() => clip.value.copy('fixture', 'image/png'));
  expectOps(clip.exchange(), []);
  let n = 0;
  for (const [type, mime] of [['text', 'text/plain'], ['html', 'text/html'], [{ type: 'html' }, 'text/html'],
    [{ mimetype: 'text/plain' }, 'text/plain'], ['text/html', 'text/html']]) {
    assert.equal(clip.value.copy(n % 2 ? sample : sample + 'a', type), undefined);
    const [id] = expectOps(clip.exchange(), ['clipboard']);
    assert.equal(clip.requestData()[0].mime, mime);
    expectOps(clip.exchange([{ id }, { id }]), []);
    assert.equal(clip.value.count(), ++n);
  }
  clip.value.copy('fixture', 'text');
  const [denied] = expectOps(clip.exchange(), ['clipboard']);
  expectOps(clip.exchange([{ id: denied, error: 'unavailable' }]), []);
  assert.equal(clip.value.count(), n);
}

function checkTabLifecycle(createHarness, prefix) {
  const open = prefix + 'openInTab';
  const rt = execute(createHarness, [open], `
    const closed = [];
    __onScriptRun({ closed, open(options) {
      const tab = ${open}('/fixture', options);
      tab.onclose = () => closed.push(tab.closed);
      return tab;
    } });
  `);
  assert.throws(() => rt.value.open({ pinned: true }), /pinned/);
  expectOps(rt.exchange(), []);
  for (const [opts, expected] of [[undefined, [true, true, true]], [true, [false, true, true]],
    [false, [true, true, true]], [{ active: false, insert: false, setParent: false }, [false, false, false]]]) {
    const handle = rt.value.open(opts);
    const [id] = expectOps(rt.exchange(), ['openTab']);
    const { active, insert, setParent, tab } = rt.requestData()[0];
    assert.deepEqual([active, insert, setParent], expected);
    const closed = { event: 'tabClosed', tab };
    const count = rt.value.closed.length;
    if (opts === false) expectOps(rt.exchange([{ id, error: 'unavailable' }]), []);
    else {
      if (opts !== true) {
        handle.close(); handle.close();
        const [first] = expectOps(rt.exchange(), ['closeTab']);
        assert.equal(rt.requestData()[0].tab, tab);
        expectOps(rt.exchange([{ id }, { id: first, error: 'retry' }]), []);
        assert.equal(handle.closed, false);
        handle.close();
        const [retry] = expectOps(rt.exchange(), ['closeTab']);
        expectOps(rt.exchange([{ id: retry }]), []);
        assert.equal(handle.closed, false);
      } else expectOps(rt.exchange([{ id }]), []);
      expectOps(rt.exchange([closed, closed]), []);
    }
    assert(handle.closed);
    assert.equal(rt.value.closed.length, count + 1);
    assert(rt.value.closed[count]);
    handle.close();
    expectOps(rt.exchange(), []);
  }
}

function checkWindowGrants(createHarness) {
  for (const grant of ['window.close', 'window.focus']) {
    for (const grants of [['none'], [grant]]) {
      const rt = execute(createHarness, grants, `
        if (typeof ${grant} === 'function') ${grant}();
        __onScriptRun(true);
      `);
      const requests = rt.exchange();
      if (grants[0] === 'none') expectOps(requests, []);
      else {
        assert.equal(requests.length, 1);
        assert.match(requests[0].op, grant === 'window.close' ? /close/i : /focus/i);
        expectOps(rt.exchange([{ id: requests[0].id, error: 'inactive tab' }]), []);
      }
    }
  }
}

function checkNavigation(createHarness) {
  const rt = execute(createHarness, ['window.onurlchange'], `
    const events = [];
    window.addEventListener('urlchange', e => events.push([e.oldUrl, e.url, e.oldURL, e.newURL].join(':')));
    __onScriptRun(events);
  `);
  const event = { event: 'urlchange', navigation: 2, oldUrl: 'a', url: 'b' };
  expectOps(rt.exchange([event, event, { ...event, navigation: 1 }]), []);
  expectOps(rt.exchange([event, { ...event, navigation: 3, oldUrl: 'b', url: 'a' }]), []);
  assert.equal(rt.value.join(), 'a:b:a:b,b:a:b:a');
}

function checkLogIsolation(createHarness, prefix) {
  const log = prefix + 'log';
  const rt = execute(createHarness, [log], `
    const value = {}; value.self = value;
    ${log}({ fixture: 1 });
    ${log}(value);
    ${log}({ toJSON() { ${log}('nested'); throw Error('fixture'); } });
    __onScriptRun(() => ${log}('after'));
  `);
  expectOps(rt.exchange(), []);
  assert.equal(rt.logCount(), 3);
  rt.value();
  expectOps(rt.exchange(), []);
  assert.equal(rt.logCount(), 1);
  const off = execute(createHarness, ['none'], `
    if (typeof ${log} === 'function') ${log}('disabled');
    __onScriptRun(true);
  `);
  expectOps(off.exchange(), []);
  assert.equal(off.logCount(), 0);
}

function checkMenuUpdates(createHarness, prefix) {
  const add = prefix + 'registerMenuCommand', remove = prefix + 'unregisterMenuCommand';
  const rt = execute(createHarness, [add, remove], `
    const calls = [];
    __onScriptRun({ calls, add: (title, id, value, extra) => ${add}(title, () => calls.push(value),
      { id, autoClose: false, ...extra }), remove: ${remove} });
  `);
  const api = rt.value;
  api.add('same', 'a', 1); api.add('same', 'b', 2); api.add('same', 'a', 3);
  assert.equal(rt.snapshot().menus.map(row => row.id).join(), 'a,b');
  assert.equal(rt.command('a', 'other'), false);
  assert.equal(rt.command('a'), true);
  assert.equal(api.calls.join(), '3');
  api.remove('a'); api.remove('same');
  assert(!rt.command('a') && !rt.command('b'));
  for (let i = 0; i < 50; i++) api.add('item', 'k' + i, i);
  api.add('x'.repeat(161), 'k0', 51, { title: 'y'.repeat(513) });
  const row = rt.snapshot().menus[0];
  assert.deepEqual([row.title.length, row.hint.length, row.autoClose], [160, 512, false]);
  for (let i = 50; i < 128; i++) api.add('item', 'k' + i, i);
  assert.equal(rt.snapshot().menus.length, 128);
  assert.equal(rt.snapshot(0).menuCount, 128);
  assert.equal(rt.snapshot(0).menus.length, 0);
  assert.equal(rt.snapshot(24).menus.length, 24);
  assert.equal(rt.snapshot(72).menus[50].id, 'k50');
  assert(rt.command('k50'));
  api.add('updated', 'k127', 128);
  assert(rt.command('k127'));
  api.remove('k127');
  assert(!rt.command('k127'));
  assert(rt.command('k0'));
  assert.equal(api.calls.join(), '3,50,128,51');
  assert.equal(rt.snapshot().menus.length, 127);
  assert.equal(rt.snapshot(0).menuCount, 127);
  const icon = 'data:image/png;base64,' + 'A'.repeat(270000);
  api.add('icon', 'k1', 1, { icon });
  api.add('icon', 'k2', 2, { icon });
  const rows = rt.snapshot().menus;
  assert.equal(rows[1].icon.length, icon.length);
  assert.equal(rows[2].icon, '');
  api.remove('k1');
  api.add('icon', 'k2', 2, { icon });
  assert.equal(rt.snapshot().menus[1].icon.length, icon.length);
  api.add('icon', 'k2', 2, { icon: icon + 'A'.repeat(90000) });
  assert.equal(rt.snapshot().menus[1].icon, '');
}

export async function runGmBaseline(createHarness) {
  const rows = inventory();
  // Fault controls: make sure the checker rejects a missing, duplicate or reordered task.
  const pair = [{ id: 'a', op: 'xhr' }, { id: 'b', op: 'abort' }];
  for (const invalid of [pair.slice(1), [pair[0], pair[0]], [...pair].reverse()]) {
    assert.throws(() => expectOps(invalid, ['xhr', 'abort']), assert.AssertionError);
  }
  for (const row of rows) checkExposure(createHarness, row);
  await checkRequestValidation(createHarness);
  await checkRequestBodies(createHarness);
  await checkTransferContract(createHarness);
  await checkCallbackRejections(createHarness);
  await checkCallbackIsolation(createHarness);
  console.log('PASS shared GM transfer lifecycle and callback isolation');
  await checkChunkedBodies(createHarness);
  await checkArrayBufferChunks(createHarness);
  await checkUploadPreparation(createHarness);
  await checkDownloadResults(createHarness);
  console.log('PASS GM download validation, publication, failure and cancellation');
  checkGrants(createHarness);
  await checkGmExtensions(createHarness);
  checkInfo(createHarness);
  await checkResourceSpellings(createHarness);
  checkResults(createHarness);
  await checkPendingElements(createHarness);
  await checkPageResources(createHarness);
  checkSandboxHelpers(createHarness);
  console.log('PASS GM DOM lifecycle, resource modes and sandbox helpers');
  checkMembers(createHarness);
  for (const prefix of ['GM_', 'GM.']) {
    checkTabLifecycle(createHarness, prefix);
    checkLogIsolation(createHarness, prefix);
    checkMenuUpdates(createHarness, prefix);
    await checkSystemActions(createHarness, prefix);
  }
  checkWindowGrants(createHarness);
  checkNavigation(createHarness);
  console.log('PASS GM tab lifecycle, navigation, menus, notifications, clipboard and logs');
  await checkReplies(createHarness);
  await checkWriteBurst(createHarness);
  await checkWriteBackpressure(createHarness);
  await checkSnapshotRollback(createHarness);
  checkStorageReplay(createHarness);
  await checkStorageEdges(createHarness);
  await checkWriteOrder(createHarness);
  await checkListenerOrder(createHarness);
  checkValueEncoding(createHarness);
  checkReopen(createHarness);
  console.log('PASS V01-V12: value semantics, serialization, 30 delivery cases, listeners');
  for (const name of ['GM_xmlhttpRequest', 'GM.xmlhttpRequest', 'GM.xmlHttpRequest']) {
    await checkAbort(createHarness, name);
    await checkTerminals(createHarness, name);
    await checkSmallResponseEvents(createHarness, name);
    await checkTextProgress(createHarness, name);
    await checkImmediateResponse(createHarness, name);
  }
  await checkCookieReplies(createHarness);
  console.log('PASS GM request validation, terminal order, response cancellation and Cookie replies');
  console.log('PASS G01-G08: grants, info, name isolation, abort, resource spellings and handles');
  console.log(`PASS GM baseline: ${rows.length} names x 4 configurations, returns, replies, cancel`);
}
