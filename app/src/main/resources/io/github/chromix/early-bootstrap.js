// Registered by Page.addScriptToEvaluateOnNewDocument, before site scripts.
((metadata, valueText, valueEdits) => {
  'use strict';
  const primKey = __PAGE_PRIM_KEY__;
  const stageSecret = __PAGE_STAGE_SECRET__;
  const hasOwn = Object.prototype.hasOwnProperty;
  const prim = __PAGE_WORLD__ && primKey && hasOwn.call(globalThis, primKey)
    ? globalThis[primKey] : null;
  if (__PAGE_WORLD__ && !prim) return;
  const apply = prim ? prim.apply : Reflect.apply;
  const call = prim ? prim.call : Function.prototype.call.bind(Function.prototype.call);
  const parseJson = prim ? prim.parse : JSON.parse;
  const checkOwn = prim ? (o, k) => call(prim.hasOwn, o, k) : (o, k) => hasOwn.call(o, k);
  const split = prim ? (s, sep) => call(prim.strSplit, s, sep) : (s, sep) => s.split(sep);
  const endsWith = prim ? (s, suf) => call(prim.strEndsWith, s, suf) : (s, suf) => s.endsWith(suf);
  const startsWith = prim ? (s, pre) => call(prim.strStartsWith, s, pre) : (s, pre) => s.startsWith(pre);
  const indexOf = prim ? (s, sub, pos) => call(prim.strIndexOf, s, sub, pos) : (s, sub, pos) => s.indexOf(sub, pos);
  const lastIndexOf = prim ? (s, sub) => call(prim.strLastIndexOf, s, sub) : (s, sub) => s.lastIndexOf(sub);
  const slice = prim ? (s, a, b) => call(prim.strSlice, s, a, b) : (s, a, b) => s.slice(a, b);
  const strReplace = prim ? (s, p, r) => call(prim.strReplace, s, p, r) : (s, p, r) => s.replace(p, r);
  const toLower = prim ? s => call(prim.strLower, s) : s => s.toLowerCase();
  const arrSome = prim ? (a, fn) => call(prim.arrSome, a, fn) : (a, fn) => a.some(fn);
  const arrIncludes = prim ? (a, v) => call(prim.arrIncludes, a, v) : (a, v) => a.includes(v);
  const reExec = prim ? (re, s) => call(prim.reExec, re, s) : (re, s) => re.exec(s);
  const pageProto = prim && prim.readProto ? call(prim.readProto, location) : location.protocol;
  if (!reExec(/^https?:$/, pageProto)) return;
  const config = { __proto__: null, ...parseJson(metadata), values: valueText, valueEdits };
  if (config.info.noframes && window !== top) return;
  const pageUrl = prim && prim.readHref ? call(prim.readHref, location) : location.href;
  const url = prim ? new prim.URL(pageUrl) : new URL(pageUrl);
  const uUser = prim ? call(prim.urlUser, url) : url.username;
  const uPass = prim ? call(prim.urlPass, url) : url.password;
  if (uUser || uPass) return;
  const uProto = prim ? call(prim.urlProto, url) : url.protocol;
  const uHost = prim ? call(prim.urlHost, url) : url.hostname;
  const uPort = prim ? call(prim.urlPort, url) : url.port;
  const uPath = prim ? call(prim.urlPath, url) : url.pathname;
  const uSearch = prim ? call(prim.urlSearch, url) : url.search;
  const uHref = prim ? call(prim.urlHref, url) : url.href;
  const glob = (pattern, value) => {
    const parts = split(pattern, '*'); let offset = 0;
    if (parts.length > 1 && !endsWith(value, parts[parts.length - 1])) return false;
    for (let i = 0; i < parts.length; i++) {
      const part = parts[i], found = indexOf(value, part, offset);
      if (found < 0 || i === 0 && found !== 0) return false;
      offset = found + part.length;
    }
    return parts.length > 1 || offset === value.length;
  };
  const publicSuffix = suffix => {
    if (!suffix || endsWith(suffix, '.')) return false;
    const dot = indexOf(suffix, '.');
    if (dot < 0) return true;
    const rules = config.publicSuffixes;
    if (!rules) throw new Error('Missing public suffix list');
    const has = rule => indexOf(rules, ' ' + rule + ' ') >= 0;
    return !has('!' + suffix) && (has(suffix) || has('*' + slice(suffix, dot)));
  };
  const match = rule => {
    if (rule === '<all_urls>') return true;
    const parts = reExec(/^(\*|https?):\/\/([^/]+)(\/.*)$/i, rule);
    if (!parts) return false;
    let host = toLower(parts[2]), port = '';
    const colon = lastIndexOf(host, ':');
    if (colon > lastIndexOf(host, ']')) { port = slice(host, colon + 1); host = slice(host, 0, colon); }
    const hostMatch = (() => {
      if (host === '*') return true;
      const anySub = startsWith(host, '*.');
      const base = anySub ? slice(host, 2) : host;
      const tld = endsWith(base, '.tld'), star = endsWith(base, '*');
      const prefix = tld ? slice(base, 0, -3) : star ? slice(base, 0, -1) : base;
      const tail = candidate => tld ? startsWith(candidate, prefix) && publicSuffix(slice(candidate, prefix.length))
        : star ? startsWith(candidate, prefix) && (!endsWith(base, '.*') || candidate.length >= base.length)
        : candidate === base;
      if (tail(uHost)) return true;
      if (!anySub) return false;
      let dot = indexOf(uHost, '.');
      while (dot >= 0) {
        if (tail(slice(uHost, dot + 1))) return true;
        dot = indexOf(uHost, '.', dot + 1);
      }
      return false;
    })();
    return (parts[1] === '*' || toLower(parts[1]) + ':' === uProto)
      && (!port || port === '*' || strReplace(port, /^0+(?=\d)/, '') === (uPort || (uProto === 'https:' ? '443' : '80')))
      && hostMatch
      && glob(parts[3], uPath + uSearch);
  };
  const meta = config.info;
  const isRegex = rule => rule.length > 1 && startsWith(rule, '/') && endsWith(rule, '/');
  const regex = __URL_PATTERN__;
  const foldAscii = value => strReplace(value, /[A-Z]/g, letter => toLower(letter));
  const ReCtor = prim && prim.RegExp ? prim.RegExp : RegExp;
  const include = rule => {
    if (!isRegex(rule)) return glob(foldAscii(rule), foldAscii(uHref));
    if (checkOwn(config.regexPrograms, rule)) return regex(config.regexPrograms[rule], uHref);
    if (config.jsRegexRules && checkOwn(config.jsRegexRules, rule)) {
      return Boolean(reExec(new ReCtor(slice(rule, 1, -1), 'i'), uHref));
    }
    throw new Error('Missing URL rule program');
  };
  try {
    if (!(arrSome(meta.matches, match) || arrSome(meta.includes, include))
        || arrSome(meta.excludeMatches, match) || arrSome(meta.excludes, include)
        || arrSome(config.excludeMatch, rule => isRegex(rule) ? include(rule) : match(rule))
        || arrIncludes(config.disabledSites, uHost)) return;
  } catch (_) { return; } // Invalid exclusion rules must never widen execution scope.
  // Value-only replacements briefly overlap. Page scripts share one world, while
  // each content script has its own named isolated world in this document.
  if (prim) {
    if (!prim.claim(stageSecret, config.id)) return;
  } else if (primKey) {
    if (checkOwn(globalThis, primKey)) return;
    Object.defineProperty(globalThis, primKey, { __proto__: null, value: true });
  }
  // Capture announcement helpers before document-start userscripts can change the page.
  // The runtime separately captures its native methods and creates per-script global wrappers.
  const log = prim ? prim.log : console.debug;
  const logging = prim ? prim.logging : console;
  const timeOrigin = prim && prim.readTimeOrigin ? call(prim.readTimeOrigin, performance) : performance.timeOrigin;
  // This binding carries only a wake hint, never operations, credentials, or results.
  const wakeBindingName = __WAKE_BINDING__;
  const wakeBinding = !prim && wakeBindingName && checkOwn(globalThis, wakeBindingName) ? globalThis[wakeBindingName] : null;
  const notifyNative = prim
    ? () => prim.wake(stageSecret, __ANNOUNCE__)
    : (typeof wakeBinding === 'function' ? () => apply(wakeBinding, globalThis, [__ANNOUNCE__]) : null);
  // Build the private environment BEFORE compiling or executing any @require/user code.
  // Only this stage may request auto fallback; a userscript error must never run it twice.
  let runtime;
  try {
    const hasOpener = Boolean(prim && prim.readOpener ? call(prim.readOpener, window) : window.opener);
    // The host schedules these late scripts without a page bridge, including on subsequent navigations.
    if (__PAGE_WORLD__ && hasOpener && __PLAIN_POPUP__ && window === window.top &&
        window.opener.location.origin === location.origin) return;
    if (__PAGE_WORLD__ && (hasOpener || (__OPENED_WITH_OPENER__ && window === window.top))) {
      throw new Error('Page realm has an opener');
    }
    runtime = __RUNTIME__;
  } catch (_) {
    apply(log, logging, [__ANNOUNCE__, pageUrl, null, timeOrigin]);
    return;
  }
  // CDP retains the RemoteObject. No bridge property, token or DOM event is exposed.
  apply(log, logging, [__ANNOUNCE__, pageUrl, runtime, timeOrigin]);
  if (__PAGE_WORLD__ && __EARLY_MODE__ && prim) {
    prim.enqueue(stageSecret, () => runtime.start(config.environmentError || ''));
  } else {
    runtime.start(config.environmentError || '');
  }
})(__SCRIPT_CONFIG__)
