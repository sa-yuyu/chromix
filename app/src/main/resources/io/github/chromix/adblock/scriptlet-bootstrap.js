// SPDX-License-Identifier: GPL-3.0-or-later
(() => {
  const config = __CONFIG__;
  try {
    if (!config.enabled || self.origin === 'null') return;
    let rawUrl = new URL(location.href);
    if (config.popupOrigin) {
      const expected = new URL(config.popupOrigin);
      if (window !== window.top || !window.opener || location.href !== 'about:blank'
          || self.origin !== expected.origin || window.opener.location.origin !== expected.origin) return;
      rawUrl = expected;
    }
    const isBlankSubframe = window !== window.top
      && (location.href === 'about:blank' || location.href === 'about:srcdoc');
    if (!/^https?:$/.test(rawUrl.protocol) && !isBlankSubframe) return;
    const url = isBlankSubframe ? new URL(self.origin + '/') : rawUrl;
    if (!/^https?:$/.test(url.protocol)) return;
    if (url.hostname.toLowerCase() !== config.host) return;
    let topOrigin = url.origin;
    if (window !== window.top) {
      const ancestors = location.ancestorOrigins;
      if (!ancestors || !ancestors.length || Array.from(ancestors).some(origin => origin === 'null')) return;
      topOrigin = ancestors[ancestors.length - 1];
    }
    const top = new URL(topOrigin);
    if (!/^https?:$/.test(top.protocol)) return;
    // Site pause belongs to the top page, including all cross-origin descendants.
    if (config.disabledSites.some(host => host.toLowerCase() === top.hostname.toLowerCase())) return;
    if (Object.getOwnPropertyDescriptor(globalThis, config.key)) return;
    const report = { state: 'running', invoked: 0, errors: 0 };
    // Keep program state private. Only the immutable completion summary is observable.
    let summary = null;
    Object.defineProperty(globalThis, config.key, { get: () => summary });
    const scriptletGlobals = { report, topOrigin, effectiveOrigin: url.origin };
    try {
      __PROGRAM__
    } catch (_) { report.errors++; }
    summary = Object.freeze({ state: 'done', errors: report.errors });
  } catch (_) { /* Unsupported or departing documents do not stop navigation. */ }
})();
