// Native drains this mailbox; optional CDP notifications only request an earlier drain.
// Selected API semantics follow Violentmonkey d53bb4a; see THIRD_PARTY_NOTICES.md.
(function (key, token, scripts, managerVersion, hostPlatform, execution) {
  'use strict';
  execution = execution || { __proto__: null };
  const S = (__SAFE_GLOBALS__)(globalThis);
  const { Object, Array, Map, Set, JSON, Promise, String, Number, Boolean, Error, TypeError,
    URL, Event, MouseEvent, TextEncoder, console, document, location } = S;
  const realm = execution.realm || 'content';
  const globals = (__GLOBAL_WRAPPER__)(S, realm);
  // Capability probe uses no dependencies or userscript source. A later script
  // compilation/runtime error is never a reason to retry in a different realm.
  if (execution.deferInstall) new S.NativeFunction('return 1')();
  const valueCore = (__GM_VALUES__)(S);
  const requestCore = (__GM_REQUESTS__)(S);
  const transfer = (__GM_TRANSFER__)(S, __GM_BODY_LIMIT__, requestCore);
  const android = (__GM_HOST__)(S, valueCore, requestCore, transfer);
  const page = (__GM_PAGE__)(S);
  const browser = (__GM_BROWSER__)(S, (__GM_TABS__)(S), (__GM_NOTIFICATIONS__)(S));
  const makeApi = (__GM_API__)(S), makeApiWrapper = (__GM_API_WRAPPER__)(S);
  const downloadNative = (__GM_DOWNLOAD__)(S, transfer, requestCore);
  const cookieBridge = (__GM_COOKIE__)(S);
  const listen = S.listen, schedule = S.schedule;
  const readReadyState = () => document.readyState;
  scripts = S.clone(scripts);
  hostPlatform = S.clone(hostPlatform || { __proto__: null });
  const signal = typeof execution.wake === 'function' ? execution.wake : null;
  let wakeScheduled = false;
  const wakeNative = () => {
    if (!signal || wakeScheduled) return;
    wakeScheduled = true;
    schedule(() => {
      wakeScheduled = false;
      try { signal(); } catch (_) { /* Native polling remains available. */ }
    }, 0);
  };
  if (S.own(globalThis, key)) return token;
  const records = new Map(), pending = new Map(), queue = S.array([]);
  // VM web/logs.js + content/logs.js: bounded output, separate from GM operations.
  const LOG_MAX = 8192, LOG_BATCH_MAX = 100, LOG_BATCH_BYTES = 32000;
  let logs = S.array([]), logBytes = 0, serializingLog = false, logWakeScheduled = false;
  const droppedLogs = new Map();
  function dropLog(id) {
    const count = droppedLogs.get(id) || 0;
    if (count < 2147483647 && (count || droppedLogs.size < LOG_BATCH_MAX)) droppedLogs.set(id, count + 1);
  }
  function logText(args) {
    const value = args.length === 1 ? args[0] : args;
    let text;
    try {
      text = typeof value === 'string' ? value : S.jsonStringify(value);
      if (text === undefined) text = '[unserializable: ' + typeof value + ' cannot be represented in JSON]';
    } catch (error) {
      let detail = 'value cannot be represented in JSON';
      try { detail = String(error?.message || error); } catch (_) {}
      text = '[unserializable: ' + detail + ']';
    }
    const suffix = '\u2026 [truncated]';
    return text.length > LOG_MAX ? S.slice(text, 0, LOG_MAX - suffix.length) + suffix : text;
  }
  function reportLog(id, args) {
    // A custom toJSON/getter may itself call GM_log. Do not recursively serialize it.
    if (serializingLog) { dropLog(id); return; }
    if (logs.length >= LOG_BATCH_MAX || logBytes >= LOG_BATCH_BYTES) dropLog(id);
    else {
      serializingLog = true;
      let text;
      try { text = logText(args); } finally { serializingLog = false; }
      const bytes = (id.length + text.length) * 2;
      if (logBytes + bytes > LOG_BATCH_BYTES) dropLog(id);
      else { logs.push({ __proto__: null, id, text }); logBytes += bytes; }
    }
    // Coalesce logging-only wakeups; normal storage/network calls retain their timing.
    if (signal && !logWakeScheduled) {
      logWakeScheduled = true;
      schedule(() => { logWakeScheduled = false; wakeNative(); }, 250);
    }
  }
  // Images are optional decoration. Unsupported sources retain the native fallback.
  const imageAddress = value => {
    if (!value) return '';
    const source = String(value);
    if (source.length > 350000) return '';
    if (S.regex(/^data:/i).test(source)) return S.regex(/^data:image\/(?:png|jpeg|jpg|gif|webp|bmp|x-icon|vnd\.microsoft\.icon)(?:;[^,]*)?,/i).test(source) ? source : '';
    try {
      const url = new URL(source, location.href);
      url.hash = '';
      return S.includes(S.array(['http:', 'https:']), url.protocol) && !url.username && !url.password && url.href.length <= 4096 ? url.href : '';
    } catch (_) { return ''; }
  };
  // Capture native accessors before any installed script executes. Never freeze or
  // expose Navigator/NavigatorUAData themselves through the per-script info object.
  const nativeReader = S.reader;
  const readUserAgent = nativeReader(globalThis.navigator, 'userAgent');
  const uaData = nativeReader(globalThis.navigator, 'userAgentData')();
  const readBrands = nativeReader(uaData, 'brands'), readMobile = nativeReader(uaData, 'mobile');
  const readPlatform = nativeReader(uaData, 'platform');
  const highEntropy = typeof uaData?.getHighEntropyValues === 'function'
    ? S.bind(uaData.getHighEntropyValues, uaData) : null;
  let sequence = 0, batchSequence = 0, outgoing = null, wire = null;
  const failures = new Map();
  const errorTypes = new Set(S.array(['Error', 'TypeError', 'RangeError', 'ReferenceError', 'SyntaxError', 'URIError', 'EvalError', 'DOMException', 'AggregateError']));
  function reportFailure(id, error) {
    let category = 'Error';
    try { const name = error && error.name; if (errorTypes.has(name)) category = name; } catch (_) {}
    const key = id + ':' + category;
    const report = failures.get(key);
    if (report) {
      if (report.count < 2147483647) report.count++;
    } else failures.set(key, { __proto__: null, id, category, count: 1 });
    wakeNative();
  }
  let navigationSequence = 0;
  let urlEvents = false;
  function enableUrlEvents() {
    if (urlEvents) return;
    urlEvents = true;
    globals.urlchange();
  }
  const own = S.own;
  const describeError = error => S.slice(String(error && error.message || error), 0, 240);
  // Leave room for escaped logs, errors, drop counters and the batch envelope.
  const requestLimit = 16 * 1024 * 1024 - 256 * 1024;
  const uploadLimit = __GM_WIRE_LIMIT__ - 256 * 1024;
  function request(script, op, data, done) {
    if (pending.size >= 64 || queue.length >= 64) throw new Error('Too many pending GM operations');
    const id = String(++sequence);
    const message = JSON.stringify({ __proto__: null, id, script: script.id, op, data });
    const upload = (op === 'xhr' || op === 'download') && data.body != null;
    if (message.length > (upload ? uploadLimit : requestLimit)) throw new Error('GM request exceeds bridge size limit');
    queue.push({ __proto__: null, id, message });
    pending.set(id, { __proto__: null, script: script.id, done });
    wakeNative();
    return id;
  }
  const safeJsonParse = JSON.parse;
  let started = false;
  const runtime = Object.freeze({ __proto__: null,
    start(error) {
      if (started) return;
      started = true;
      for (const script of S.iterate(scripts)) {
        if (error) script.error = error;
        install(script);
      }
    },
    exchangeWire(replyToken, id, offset, chunk, last) {
      if (replyToken !== token || typeof id !== 'string' || id.length > 100
          || !Number.isSafeInteger(offset) || offset < 0 || typeof chunk !== 'string' || chunk.length > 589824) return null;
      if (!wire || wire.id !== id) {
        if (offset !== 0) return null;
        wire = { __proto__: null, id, size: 0, parts: S.array([]), output: null };
      }
      if (offset < wire.size || wire.output !== null) {
        if (offset + chunk.length > wire.size) return null;
        return last && wire.output !== null ? { __proto__: null, next: wire.size, ...runtime.readWire(token, id, 0) }
          : { __proto__: null, next: offset + chunk.length };
      }
      if (offset !== wire.size) return null;
      wire.parts.push(chunk); wire.size += chunk.length;
      if (!last) return { __proto__: null, next: wire.size };
      const args = safeJsonParse(wire.parts.join('')); wire.parts = null;
      wire.output = JSON.stringify(runtime.exchange(...S.iterate(args)));
      return { __proto__: null, next: wire.size, ...runtime.readWire(token, id, 0) };
    },
    readWire(replyToken, id, offset) {
      if (replyToken !== token || !wire || wire.id !== id || wire.output === null
          || !Number.isSafeInteger(offset) || offset < 0 || offset > wire.output.length) return null;
      let end = offset + 589824 < wire.output.length ? offset + 589824 : wire.output.length;
      const tail = S.charCodeAt(wire.output, end - 1);
      if (end < wire.output.length && tail >= 0xd800 && tail <= 0xdbff) end--;
      const chunk = S.slice(wire.output, offset, end);
      return { __proto__: null, offset, chunk, done: offset + chunk.length === wire.output.length };
    },
    stringify(value) { return JSON.stringify(value); },
    snapshot(replyToken) {
      if (replyToken !== token) return null;
      return { __proto__: null, scripts: Array.from(records, ([id, record]) => ({ __proto__: null,
        id, status: record.status, error: record.error, injectInto: realm,
        menus: Array.from(record.menus, ([id, menu]) => ({ __proto__: null,
          id, title: menu.title, hint: menu.hint, icon: menu.icon, autoClose: menu.autoClose
        }))
      })) };
    },
    exchange(replyToken, replies, changes, acknowledgedBatch, partialValues = false, fullValues = S.array([])) {
      if (replyToken !== token) return null;
      replies = S.clone(replies); changes = S.clone(changes);
      for (const reply of S.iterate(replies)) {
        if (reply.event === 'urlchange' && reply.navigation > navigationSequence) {
          navigationSequence = reply.navigation;
          if (urlEvents) {
            const event = new Event('urlchange');
            Object.defineProperties(event, { __proto__: null, url: { __proto__: null, value: reply.url }, oldUrl: { __proto__: null, value: reply.oldUrl },
              newURL: { __proto__: null, value: reply.url }, oldURL: { __proto__: null, value: reply.oldUrl } });
            S.fire(globalThis, event);
          }
        }
        if (reply.event === 'tabClosed' && !reply.error) browser.tabClosed(reply.tab);
        const task = pending.get(reply.id);
        if (task) {
          if (!reply.more) pending.delete(reply.id);
          task.done(reply);
        }
      }
      for (const [id, values] of S.iterate(Object.entries(changes))) {
        const record = records.get(id);
        if (record) {
          if (partialValues && !S.includes(fullValues, id)) record.syncPartial(values);
          else record.sync(values);
        }
      }
      if (outgoing && outgoing.batch === acknowledgedBatch) outgoing = null;
      if (outgoing) return { __proto__: null, token, hidden: Boolean(document.hidden), ...outgoing };
      const requests = S.array([]); let size = 0;
      while (queue.length && requests.length < 16) {
        const length = queue[0].message.length;
        if (requests.length && size + length > 384 * 1024) break;
        size += length; requests.push(safeJsonParse(queue.shift().message));
      }
      const errors = S.array([]);
      for (const [key, report] of S.iterate(failures)) {
        errors.push(report);
        failures.delete(key);
        if (errors.length === 16) break;
      }
      const logDrops = Array.from(droppedLogs, ([id, count]) => ({ __proto__: null, id, count }));
      for (const id of S.iterate(droppedLogs.keys())) droppedLogs.delete(id);
      outgoing = { __proto__: null, batch: ++batchSequence, requests, errors, logs, logDrops };
      logs = S.array([]); logBytes = 0;
      if (queue.length || failures.size) wakeNative();
      return { __proto__: null, token, hidden: Boolean(document.hidden), ...outgoing };
    },
    command(scriptId, commandId) {
      const record = records.get(scriptId), menu = record?.commands?.[commandId];
      if (!menu) return false;
      // Preserve the command receiver when dispatching a synthetic menu click.
      return record.invoke(() => menu.cb(new MouseEvent('click', { __proto__: null, button: 0 })));
    }
  });
  function install(script) {
    if (records.has(script.id)) return;
    if (S.includes((script.grants || S.array([])), 'window.onurlchange')) enableUrlEvents();
    const record = { __proto__: null, status: 'pending', error: '', menus: new Map(),
      fail(error) {
        this.status = 'error';
        reportFailure(script.id, error);
        try { this.error = describeError(error); } catch (_) { this.error = 'Error'; }
      } };
    records.set(script.id, record);
    if (script.error) { record.fail(script.error); record.sync = record.syncPartial = () => {}; return; }
    const grants = new Set(script.grants);
    // Invoke inline so preventDefault and synchronous failures are visible to the caller.
    // A rejected callback is reported separately from the operation that delivered it.
    const invoke = (fn, ...args) => {
      try {
        Promise.resolve(S.apply(fn, undefined, args)).catch(callbackError);
        return true;
      } catch (error) { callbackError(error); return false; }
    };
    function callbackError(error) {
      reportFailure(script.id, error);
      try { console.error?.('[chromix callback]', error); } catch (_) {}
    }
    record.invoke = invoke;
    const backend = { __proto__: null, invoke, callbackError,
      request: (op, data, done) => request(script, op, data, done),
      forget: id => pending.delete(id),
      cancel(id) {
        pending.delete(id);
        const unsent = queue.findIndex(item => item.id === id);
        if (unsent >= 0) queue.splice(unsent, 1);
        else request(script, 'abort', { __proto__: null, id }, () => {});
      },
      fail: error => record.fail(error),
    };
    const storage = android.storage(script.values, backend);
    record.sync = storage.sync;
    record.syncPartial = storage.syncPartial;
    const xhr = (details, modern) => android.xhr(backend, details, modern);
    const { openInTab, notification, clipboard } = browser.forScript(script.id, script.info?.name, backend, imageAddress);
    const download = (details, modern, name) => downloadNative(backend, details, modern, name);
    const tabData = (op, value, callback, modern) => {
      if (!modern && op !== 'saveTab' && typeof callback !== 'function') throw new TypeError('Tab callback must be a function');
      if (op === 'saveTab') {
        if (!value || typeof value !== 'object' || Array.isArray(value)) throw new TypeError('Tab data must be a JSON object');
        const encoded = JSON.stringify(value);
        if (encoded === undefined) throw new TypeError('Tab data must be a JSON object');
        if (S.encode(new TextEncoder(), encoded).length > 32 * 1024) throw new Error('Tab data exceeds 32 KiB');
        value = JSON.parse(encoded);
        if (!value || typeof value !== 'object' || Array.isArray(value)) throw new TypeError('Tab data must be a JSON object');
      }
      let resolve, reject;
      const promise = modern ? new Promise((yes, no) => { resolve = yes; reject = no; }) : undefined;
      request(script, op, op === 'saveTab' ? { __proto__: null, value } : { __proto__: null }, reply => {
        if (reply.error) { if (reject) reject(new Error(reply.error)); else record.fail(reply.error); return; }
        if (resolve) resolve(S.publicData(reply.result));
        if (typeof callback === 'function') invoke(callback, S.publicData(reply.result));
      });
      return promise;
    };
    const freeze = value => {
      if (value && typeof value === 'object') {
        for (const descriptor of S.iterate(Object.values(Object.getOwnPropertyDescriptors(value)))) {
          if ('value' in descriptor) freeze(descriptor.value);
        }
        Object.freeze(value);
      }
      return value;
    };
    const info = { __proto__: null, scriptHandler: 'chromix', version: managerVersion, downloadMode: 'native',
      script: S.publicData(script.info), scriptMetaStr: script.meta, scriptSource: script.source,
      scriptWillUpdate: Boolean(script.willUpdate), scriptUpdateURL: script.updateUrl || '',
      uuid: script.uuid || script.id, isIncognito: false, injectInto: realm, sandboxMode: realm === 'page' ? 'MAIN_WORLD' : 'ISOLATED_WORLD',
      platform: { __proto__: null, ...hostPlatform, mobile: uaData ? Boolean(readMobile()) : S.regex(/Android|Mobile/).test(readUserAgent() || '') },
      ...(script.updatedAt ? { __proto__: null, scriptLastModified: script.updatedAt } : { __proto__: null }) };
    Object.defineProperties(info, { __proto__: null,
      userAgent: { __proto__: null, enumerable: true, get: readUserAgent },
      userAgentData: { __proto__: null, enumerable: true, get: () => uaData ? freeze({ __proto__: null,
        brands: S.publicData(Array.from(readBrands() || S.array([]), ({ brand, version }) => ({ __proto__: null, brand, version }))),
        mobile: Boolean(readMobile()), platform: readPlatform(),
        ...(highEntropy ? { __proto__: null, getHighEntropyValues: hints => Promise.resolve().then(() => S.then(highEntropy(hints), S.publicData)) } : { __proto__: null })
      }) : undefined }
    });
    S.publicObject(info); S.publicObject(info.platform);
    freeze(info);
    const tables = makeApi({ __proto__: null, id: script.id, storage, xhr, download, notification,
      cookieBridge: cookieBridge(backend),
      tabData: (op, value, callback, modern) => tabData(op, value, modern ? null : callback, modern),
      appendElement: page.appendElement, resources: page.resources(script), menus: page.menus(record.menus, imageAddress),
      clipboard, openInTab,
      log: (...args) => { console.log(...S.iterate(args)); reportLog(script.id, S.array(args)); },
    });
    record.commands = tables.commands;
    const local = makeApiWrapper(script.grants, tables, { __proto__: null, id: script.id, info,
      // Expose only the current realm's global to sandboxed scripts.
      unsafeWindow: grants.has('none') ? undefined : S.global,
      close: () => { backend.request('closeSelf', { __proto__: null }, reply => { if (reply.error) record.fail(reply.error); }); },
      focus: () => { backend.request('focusSelf', { __proto__: null }, reply => { if (reply.error) record.fail(reply.error); }); },
    });
    const compile = () => {
      const source = S.map((script.requires || S.array([])), text => text + '\n;\n').join('') + script.source;
      return globals.compile(source, 'chrome-userscript-' + script.id + '.js', local, grants.has('none'), script.topLevelAwait === true);
    };
    // Compile during the pre-site inspector evaluation, while the realm is clean.
    // Execution still waits for the requested run-at phase.
    let compiled;
    if (execution.early) {
      try { compiled = compile(); } catch (error) { record.fail(error); return; }
    }
    let dispatched = false;
    const run = () => {
      if (dispatched) return;
      dispatched = true;
      try {
        const fn = compiled || compile();
        Promise.resolve(fn()).catch(error => record.fail(error));
        record.status = 'injected';
      } catch (error) { record.fail(error); }
    };
    if (script.runAt === 'document-start') {
      if (!execution.early) {
        record.fail('document-start \u672a\u9884\u6ce8\u518c\uff0c\u8bf7\u5237\u65b0\u9875\u9762');
      } else {
        // Wait for documentElement (still before site scripts) so libraries
        // like jQuery/Sizzle can inspect documentElement immediately.
        // If loading finishes without a documentElement (e.g., root removed
        // or rootless document), stop waiting cleanly instead of running
        // against a null root.
        let observer;
        const onLoadEnd = () => {
          cleanup();
          if (document.documentElement) run();
        };
        const cleanup = () => {
          const current = observer;
          observer = null;
          if (current) S.disconnect(current);
          S.off(S.global, 'DOMContentLoaded', onLoadEnd, true);
        };
        const whenRoot = () => {
          if (!document.documentElement) return false;
          cleanup();
          run();
          return true;
        };
        try {
          if (!whenRoot() && readReadyState() === 'loading') {
            observer = new S.MutationObserver(whenRoot);
            S.observe(observer, false);
            listen('DOMContentLoaded', onLoadEnd, { __proto__: null, once: true, capture: true });
            if (!whenRoot() && readReadyState() !== 'loading') cleanup();
          }
        } catch (error) {
          cleanup();
          record.fail(error);
        }
      }
    } else if (script.runAt === 'document-body') {
      // Adapt VM content/util.js:onElement. A subtree observer also handles a
      // replaced documentElement; disconnect BEFORE executing user code.
      if (!execution.early && !execution.waitForDom) {
        record.fail('document-body \u672a\u9884\u6ce8\u518c\uff0c\u8bf7\u5237\u65b0\u9875\u9762');
      } else {
        let observer;
        const onLoadEnd = () => {
          cleanup();
          if (S.findBody()) run();
        };
        const cleanup = () => {
          const current = observer;
          observer = null;
          if (current) S.disconnect(current);
          S.off(S.global, 'DOMContentLoaded', onLoadEnd, true);
        };
        const whenBody = () => {
          if (!S.findBody()) return false;
          cleanup();
          run(); return true;
        };
        try {
          if (!whenBody() && readReadyState() === 'loading') {
            observer = new S.MutationObserver(whenBody);
            S.observe(observer, true);
            listen('DOMContentLoaded', onLoadEnd, { __proto__: null, once: true, capture: true });
            if (!whenBody() && readReadyState() !== 'loading') cleanup();
          }
        } catch (error) {
          cleanup();
          record.fail(error);
        }
      }
    } else if ((execution.early || execution.waitForDom) && readReadyState() === 'loading') {
      listen('DOMContentLoaded', () => script.runAt === 'document-end' ? run() : schedule(run, 0), { __proto__: null, once: true });
    } else if (script.runAt === 'document-end') run(); else schedule(run, 0);
  }
  if (!execution.deferInstall) runtime.start();
  return runtime;
})(__CONFIG__)
