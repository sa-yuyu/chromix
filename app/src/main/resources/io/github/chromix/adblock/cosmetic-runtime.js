// SPDX-License-Identifier: GPL-3.0-or-later

const normalizedURL = value => { const url = new URL(value); url.hash = ''; return url.href; };

/** Per-document CSS transport consumer. The host supplies an authenticated query port. */
class CosmeticRuntime {
    #document;
    #documentId;
    #query;
    #observer;
    #classes = new Set();
    #ids = new Set();
    #surveySize = 0;
    #styles = [];
    #epoch = 0;
    #revision = -1;
    #session;
    #timer;
    #closed = false;
    #started = false;
    #status = { state: 'idle' };
    #truncated = false;
    #pagehide;
    #pageshow;
    #paused = false;
    #queryTimeout;
    #request;
    #styleSink;
    #shadowRoots = new Set();
    #shadowObservers = new WeakMap();
    #shadowStyles = new WeakMap();
    #shadowSheets = new WeakMap();
    #shadowFailures = 0;
    #shadowScan;
    #lastPlanCss = [];
    #lastShadowSheets = null;

    constructor({ document, documentId, query, queryTimeoutMs = 5000, styleSink }) {
        if (!document?.defaultView || typeof documentId !== 'string' || !documentId || documentId.length > 256 ||
            typeof query !== 'function' || !Number.isInteger(queryTimeoutMs) || queryTimeoutMs < 1 || queryTimeoutMs > 60000) {
            throw new TypeError('Document identity, query port and bounded timeout are required');
        }
        this.#document = document; this.#documentId = documentId; this.#query = query;
        this.#queryTimeout = queryTimeoutMs; this.#styleSink = styleSink;
        this.#observer = new document.defaultView.MutationObserver(records => {
            if (records.some(record => record.removedNodes?.length)) this.#pruneShadows();
            let changed = false;
            for (const record of records) {
                if (this.#styles.some(style => style === record.target || style.contains(record.target))) continue;
                if (record.type === 'attributes') changed = this.#survey(record.target, false) || changed;
                for (const node of record.addedNodes || []) {
                    if (this.#styles.includes(node)) continue;
                    changed = this.#survey(node) || changed;
                }
            }
            if (changed) this.#schedule();
        });
        this.#pagehide = event => {
            if (!event.persisted) { this.dispose(); return; }
            this.#shadowScan = undefined;
            this.#epoch++; this.#paused = true; this.#request?.abort();
            clearTimeout(this.#timer); this.#timer = undefined; this.#observer.disconnect();
            for (const shadow of this.#shadowRoots) this.#shadowObservers.get(shadow)?.disconnect();
            this.#status = { state: 'paused' };
        };
        this.#pageshow = event => {
            if (event.persisted && this.#paused && !this.#closed) {
                this.#paused = false;
                this.#pruneShadows();
                for (const shadow of [...this.#shadowRoots]) {
                    this.#observeShadow(shadow);
                    this.#survey(shadow);
                }
                this.#observe();
                void this.refresh();
            }
        };
    }

    get status() { return { ...this.#status, truncatedSurvey: this.#truncated, shadowFailures: this.#shadowFailures }; }

    #observe() {
        this.#observer.observe(this.#document, { subtree: true, childList: true, attributes: true, attributeFilter: ['id', 'class'] });
    }

    #attr(node, name) {
        const fn = this.#document.defaultView?.Element?.prototype?.getAttribute;
        return typeof fn === 'function' ? fn.call(node, name) : node.getAttribute?.(name);
    }

    #shadowRoot(node) {
        const proto = this.#document.defaultView?.Element?.prototype;
        const getter = proto ? Object.getOwnPropertyDescriptor(proto, 'shadowRoot')?.get : null;
        const shadow = getter ? getter.call(node) : node.shadowRoot;
        const ShadowRootCtor = this.#document.defaultView?.ShadowRoot;
        return ShadowRootCtor ? (shadow instanceof ShadowRootCtor ? shadow : null) : shadow;
    }

    #firstElementChild(node) {
        const proto = this.#document.defaultView?.Element?.prototype;
        const getter = proto ? Object.getOwnPropertyDescriptor(proto, 'firstElementChild')?.get : null;
        return getter ? getter.call(node) : node.firstElementChild;
    }

    #survey(root, subtree = true) {
        if (![1, 9, 11].includes(root.nodeType)) return false;
        let changed = false;
        const add = (tokens, text) => {
            if (typeof text !== 'string' || !text || text.length > 4096) return;
            if (tokens.has(text)) return;
            const cost = JSON.stringify(text).length + 1;
            if (this.#classes.size + this.#ids.size >= 20000 || this.#surveySize + cost > 192 * 1024) {
                this.#truncated = true; return;
            }
            this.#surveySize += cost;
            tokens.add(text); changed = true;
        };
        const visit = node => {
            if (this.#styles.includes(node)) return;
            const id = this.#attr(node, 'id');
            if (id) add(this.#ids, id);
            const cls = this.#attr(node, 'class');
            if (cls) {
                for (const token of cls.split(/[\t\n\f\r ]+/)) {
                    if (token) add(this.#classes, token);
                }
            }
            const shadow = this.#shadowRoot(node);
            if (shadow) changed = this.#attachShadow(shadow) || changed;
        };
        if (root.nodeType === 1) visit(root);
        if (!subtree || (root.nodeType === 1 && !this.#firstElementChild(root))) return changed;
        let count = 0;
        const walker = this.#document.createTreeWalker(root, 1);
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
            if (++count > 100000) { this.#truncated = true; break; }
            visit(node);
        }
        return changed;
    }

    #attachShadow(shadow) {
        const ShadowRootCtor = this.#document.defaultView?.ShadowRoot;
        if ((ShadowRootCtor && !(shadow instanceof ShadowRootCtor))
            || !shadow?.host?.isConnected || shadow.host.ownerDocument !== this.#document
            || this.#shadowRoots.has(shadow)) return false;
        if (this.#shadowRoots.size >= 128) return false;
        this.#shadowRoots.add(shadow);
        const obs = new this.#document.defaultView.MutationObserver(records => {
            if (records.some(record => record.removedNodes?.length)) this.#pruneShadows();
            let changed = false;
            for (const record of records) {
                if (record.type === 'attributes') changed = this.#survey(record.target, false) || changed;
                for (const node of record.addedNodes || []) {
                    if (node.nodeType === 1) changed = this.#survey(node) || changed;
                }
            }
            if (changed) this.#schedule();
        });
        this.#shadowObservers.set(shadow, obs);
        this.#observeShadow(shadow);
        this.#applyShadowStyles(shadow, this.#lastPlanCss, this.#lastShadowSheets);
        return this.#survey(shadow, true);
    }

    // Creating an open root on an existing host produces no document mutation.
    // Advance a bounded scan on the existing heartbeat, including nested hosts.
    *#shadowHosts() {
        for (const root of [this.#document, ...this.#shadowRoots]) {
            if (!root.isConnected) continue;
            const nodes = this.#document.createNodeIterator(root, 1);
            for (let node; (node = nodes.nextNode());) yield node;
        }
    }

    discoverShadows() {
        if (this.#closed || this.#paused || !this.#started || this.#shadowRoots.size >= 128) return;
        this.#shadowScan ??= this.#shadowHosts();
        let changed = false;
        for (let i = 0; i < 2048; i++) {
            const next = this.#shadowScan.next();
            if (next.done) { this.#shadowScan = undefined; break; }
            const shadow = this.#shadowRoot(next.value);
            if (shadow) changed = this.#attachShadow(shadow) || changed;
            if (this.#shadowRoots.size >= 128) { this.#shadowScan = undefined; break; }
        }
        if (changed) this.#schedule();
    }

    #observeShadow(shadow) {
        this.#shadowObservers.get(shadow).observe(shadow,
            { subtree: true, childList: true, attributes: true, attributeFilter: ['id', 'class'] });
    }

    #pruneShadows() {
        for (const shadow of this.#shadowRoots) {
            if (shadow.host?.isConnected && shadow.host.ownerDocument === this.#document) continue;
            this.#shadowObservers.get(shadow)?.disconnect();
            this.#shadowObservers.delete(shadow);
            this.#applyShadowStyles(shadow, [], null);
            this.#shadowRoots.delete(shadow);
            this.#shadowScan = undefined;
        }
    }

    #buildShadowSheets(cssList) {
        const Ctor = this.#document.defaultView?.CSSStyleSheet;
        if (typeof Ctor !== 'function' || !cssList?.length) return null;
        const sheets = [];
        for (const css of cssList) {
            if (!css) continue;
            try {
                const sheet = new Ctor();
                sheet.replaceSync(css);
                sheets.push(sheet);
            } catch { return null; }
        }
        return sheets;
    }

    #applyShadowStyles(shadow, cssList, sharedSheets = this.#lastShadowSheets) {
        try {
            for (const style of this.#shadowStyles.get(shadow) || []) style.remove();
            this.#shadowStyles.delete(shadow);
            const previous = this.#shadowSheets.get(shadow);
            if (previous || sharedSheets?.length) {
                try {
                    const adopted = shadow.adoptedStyleSheets;
                    if (Array.isArray(adopted)) {
                        const keep = previous ? adopted.filter(sheet => !previous.has(sheet)) : adopted;
                        shadow.adoptedStyleSheets = [...keep, ...(sharedSheets || [])];
                        this.#shadowSheets.delete(shadow);
                        if (sharedSheets?.length) {
                            this.#shadowSheets.set(shadow, new Set(sharedSheets));
                            return;
                        }
                    }
                } catch { this.#shadowFailures++; }
            }
            if (!cssList?.length) return;
            const created = [];
            this.#shadowStyles.set(shadow, created);
            for (const css of cssList) {
                if (!css) continue;
                const style = this.#document.createElement('style');
                style.textContent = css;
                shadow.append(style);
                created.push(style);
                if (!style.sheet) this.#shadowFailures++;
            }
        } catch { this.#shadowFailures++; }
    }

    #syncAllShadows(cssList) {
        this.#pruneShadows();
        this.#lastPlanCss = cssList;
        this.#lastShadowSheets = this.#buildShadowSheets(cssList);
        for (const shadow of this.#shadowRoots) this.#applyShadowStyles(shadow, cssList);
    }

    #schedule() {
        if (this.#closed || this.#timer !== undefined || this.#paused) return;
        this.#timer = setTimeout(() => { this.#timer = undefined; void this.refresh(); }, 30);
    }

    start() {
        if (this.#closed) throw new Error('Cosmetic runtime is closed');
        if (!this.#started) {
            this.#started = true;
            this.#observe();
            this.#document.defaultView.addEventListener('pagehide', this.#pagehide);
            this.#document.defaultView.addEventListener('pageshow', this.#pageshow);
        }
        return this.refresh();
    }

    async refresh() {
        if (this.#closed || this.#paused) return false;
        clearTimeout(this.#timer); this.#timer = undefined;
        const epoch = ++this.#epoch;
        this.#request?.abort();
        const controller = new AbortController(); this.#request = controller;
        const url = normalizedURL(this.#document.location.href);
        this.#pruneShadows();
        this.#survey(this.#document);
        this.#status = { state: 'loading' };
        let deadline;
        try {
            const cancelled = new Promise((_, reject) => {
                controller.signal.addEventListener('abort', () => reject(controller.signal.reason), { once: true });
                deadline = setTimeout(() => controller.abort(new Error('Cosmetic query timed out')), this.#queryTimeout);
            });
            const plan = await Promise.race([
                this.#query({ url, documentId: this.#documentId, classes: [...this.#classes], ids: [...this.#ids] }, { signal: controller.signal }),
                cancelled,
            ]);
            if (this.#closed || epoch !== this.#epoch || normalizedURL(this.#document.location.href) !== url) return false;
            if (plan?.documentId !== this.#documentId || plan.url !== url || typeof plan.sessionId !== 'string' ||
                !Number.isSafeInteger(plan.revision) || plan.revision < 0 || typeof plan.enabled !== 'boolean' ||
                !Array.isArray(plan.css) || plan.css.length > 256 || !plan.css.every(css => typeof css === 'string') ||
                plan.css.reduce((size, css) => size + css.length, 0) > 4 * 1024 * 1024) throw new Error('Invalid cosmetic plan');
            if (this.#session && plan.sessionId !== this.#session) throw new Error('Engine session changed; recreate the document runtime');
            if (plan.revision < this.#revision) throw new Error('Stale cosmetic plan');
            this.#session = plan.sessionId;
            if (this.#styleSink) {
                const count = await this.#styleSink.replace(plan, { signal: controller.signal });
                if (this.#closed || epoch !== this.#epoch || normalizedURL(this.#document.location.href) !== url) return false;
                this.#syncAllShadows(plan.enabled ? plan.css : []);
                this.#revision = plan.revision;
                this.#status = { state: plan.enabled ? 'applied' : 'disabled', reason: plan.reason,
                    revision: plan.revision, stylesheetCount: count };
                return true;
            }
            const styles = [];
            try {
                for (const css of plan.enabled ? plan.css : []) {
                    const style = this.#document.createElement('style');
                    style.textContent = css;
                    styles.push(style);
                    // Stage styles without applying them, then switch generations synchronously.
                    style.media = 'not all';
                    if (!this.#document.documentElement) throw new Error('Document root is not ready');
                    this.#document.documentElement.append(style);
                    if (!style.sheet || (css.trim() && style.sheet.cssRules.length === 0)) {
                        throw new Error('Stylesheet was blocked or could not be parsed');
                    }
                }
            } catch (error) { for (const style of styles) style.remove(); throw error; }
            for (const style of this.#styles) style.remove();
            this.#styles = styles;
            for (const style of styles) style.media = 'all';
            this.#syncAllShadows(plan.enabled ? plan.css : []);
            this.#revision = plan.revision;
            this.#status = { state: plan.enabled ? 'applied' : 'disabled', reason: plan.reason,
                revision: plan.revision, stylesheetCount: styles.length };
            return true;
        } catch (error) {
            if (!this.#closed && epoch === this.#epoch) this.#status = { state: 'error', message: String(error.message || error) };
            return false;
        } finally {
            clearTimeout(deadline);
            if (this.#request === controller) this.#request = undefined;
        }
    }

    dispose() {
        if (this.#closed) return;
        for (const shadow of this.#shadowRoots) {
            this.#applyShadowStyles(shadow, [], null);
            this.#shadowObservers.get(shadow)?.disconnect();
        }
        this.#shadowScan = undefined;
        this.#lastShadowSheets = null;
        this.#shadowRoots.clear();
        this.#closed = true; this.#epoch++;
        this.#request?.abort(); this.#request = undefined;
        clearTimeout(this.#timer); this.#observer.disconnect();
        this.#document.defaultView.removeEventListener('pagehide', this.#pagehide);
        this.#document.defaultView.removeEventListener('pageshow', this.#pageshow);
        for (const style of this.#styles) style.remove();
        this.#styleSink?.clear();
        this.#styles = []; this.#classes.clear(); this.#ids.clear(); this.#status = { state: 'closed' };
    }
}
