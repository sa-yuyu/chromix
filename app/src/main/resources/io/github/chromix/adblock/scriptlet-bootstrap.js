// SPDX-License-Identifier: GPL-3.0-or-later
(() => {
  const config = __CONFIG__;
  try {
    if (!config.enabled || self.origin === 'null') return;
    const rawUrl = new URL(location.href);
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
    if (config.root) {
      const roots = [config.root, config.root.replace('://127.0.0.1:', '://localhost:')];
      const urlOk = isBlankSubframe
        ? roots.some(root => new URL(root).origin === url.origin)
        : roots.some(root => url.href.startsWith(root));
      if (!urlOk || !roots.some(root => new URL(root).origin === top.origin)) return;
    } else if (!isBlankSubframe && url.protocol === 'http:' && url.hostname === '127.0.0.1' && url.pathname.startsWith('/__chrome_userscripts_selftest/')) return;
    // Site pause belongs to the top page, including all cross-origin descendants.
    if (config.disabledSites.some(host => host.toLowerCase() === top.hostname.toLowerCase())) return;
    if (globalThis[config.key]) return;
    if (config.root && url.pathname.endsWith('/scriptlet-frame')) {
      globalThis.__adblockTestRuns = (globalThis.__adblockTestRuns || 0) + 1;
    }
    const report = { state: 'running', invoked: 0, errors: 0 };
    Object.defineProperty(globalThis, config.key, { value: report, configurable: true });
    const scriptletGlobals = { report, topOrigin, effectiveOrigin: url.origin };
    try {
      __PROGRAM__
    } catch (_) { report.errors++; }
    report.state = 'done';
  } catch (_) { /* Unsupported or departing documents do not stop navigation. */ }
})();
