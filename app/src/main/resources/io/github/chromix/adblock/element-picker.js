// SPDX-License-Identifier: GPL-3.0-or-later
const pageURL = document => { const url = new URL(document.location.href); url.hash = ''; return url.href; };

/** One document's picker. Saving is delegated to a host that validates and persists rules. */
class ElementPicker {
    #document;
    #save;
    #notify;
    #host;
    #box;
    #badge;
    #preview;
    #target;
    #path = [];
    #candidates = [];
    #selector = '';
    #url;
    #state = 'idle';
    #epoch = 0;
    #pointer;
    #click;
    #key;
    #leave;
    #viewport;
    #saveController;
    #documentId;
    #styleSink;
    #previewActive = false;
    #count = 0;
    #selectionId = 0;
    #anchorY = null;
    #requireTrusted = true;

    constructor({ document, documentId, save, onChange = () => {}, styleSink, requireTrusted = true }) {
        if (!document?.defaultView || typeof documentId !== 'string' || !documentId || documentId.length > 256 ||
            typeof save !== 'function' || typeof onChange !== 'function') throw new TypeError('Document identity and save callback required');
        this.#document = document; this.#save = save; this.#notify = onChange;
        this.#documentId = documentId; this.#styleSink = styleSink;
        this.#requireTrusted = requireTrusted !== false;
        this.#pointer = event => { if (this.#requireTrusted && !event.isTrusted) return; if (this.#state === 'selecting') this.#highlight(event.target); };
        this.#click = event => {
            if (this.#requireTrusted && !event.isTrusted) return;
            if (!['selecting', 'selected', 'preview', 'saving'].includes(this.#state)) return;
            event.preventDefault(); event.stopImmediatePropagation();
            if (this.#state === 'preview' || this.#state === 'saving') return;
            try { this.select(event.target); } catch (error) { this.#emit({ error: error.message }); }
        };
        this.#key = event => { if (this.#requireTrusted && !event.isTrusted) return; if (event.key === 'Escape') { event.preventDefault(); this.cancel(); } };
        this.#leave = () => this.cancel();
        this.#viewport = () => {
            if (['selecting', 'selected'].includes(this.#state) && this.#target?.isConnected) this.#highlight(this.#target);
        };
    }

    get state() { return { state: this.#state, selector: this.#selector, candidates: [...this.#candidates], count: this.#count,
        selectionId: this.#selectionId, anchorY: this.#anchorY, canGoBack: this.#path.length > 0,
        canSelectParent: this.#canPick(this.#target && this.#parentElement(this.#target)) }; }
    #emit(extra = {}) {
        // A presentation callback must not turn a completed save into a retry.
        try { this.#notify({ ...this.state, ...extra }); } catch { /* Host UI owns notification failures. */ }
    }

    start() {
        if (this.#state === 'saving') throw new Error('Save is already in progress');
        this.cancel(false);
        if (!this.#document.documentElement || !/^https?:$/.test(this.#document.location.protocol)) throw new Error('Unsupported document');
        this.#url = pageURL(this.#document); this.#state = 'selecting';
        this.#host = this.#document.createElement('div');
        this.#host.style.cssText = 'all:initial!important;position:fixed!important;inset:0!important;z-index:2147483647!important;pointer-events:none!important;display:block!important;';
        const root = this.#host.attachShadow({ mode: 'closed' });
        this.#box = this.#document.createElement('div');
        this.#box.style.cssText = 'position:fixed;box-sizing:border-box;pointer-events:none;display:none;border-radius:3px;';
        this.#badge = this.#document.createElement('div');
        this.#badge.style.cssText = 'position:absolute;left:0;top:-24px;max-width:260px;padding:2px 7px;border-radius:4px;font:600 11px/16px system-ui,-apple-system,sans-serif;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;box-shadow:0 2px 6px rgba(0,0,0,.35);pointer-events:none;';
        this.#box.append(this.#badge);
        root.append(this.#box); this.#document.documentElement.append(this.#host);
        this.#document.addEventListener('pointermove', this.#pointer, true);
        this.#document.addEventListener('click', this.#click, true);
        this.#document.addEventListener('keydown', this.#key, true);
        this.#document.defaultView.addEventListener('pagehide', this.#leave);
        this.#document.defaultView.addEventListener('popstate', this.#leave);
        this.#document.defaultView.addEventListener('hashchange', this.#leave);
        this.#document.defaultView.addEventListener('scroll', this.#viewport, true);
        this.#document.defaultView.addEventListener('resize', this.#viewport);
        this.#emit();
    }

    #attr(element, name) {
        const fn = this.#document.defaultView?.Element?.prototype?.getAttribute;
        return typeof fn === 'function' ? fn.call(element, name) : element.getAttribute?.(name);
    }

    #classes(element) {
        const raw = this.#attr(element, 'class');
        if (typeof raw !== 'string' || !raw) return [];
        const unique = new Set();
        for (const token of raw.split(/[\t\n\f\r ]+/)) {
            if (token) unique.add(token);
        }
        return Array.from(unique);
    }

    #localName(element) {
        const proto = this.#document.defaultView?.Element?.prototype;
        const getter = proto ? Object.getOwnPropertyDescriptor(proto, 'localName')?.get : null;
        return getter ? getter.call(element) : element.localName;
    }

    #parentElement(element) {
        const proto = this.#document.defaultView?.Node?.prototype;
        const getter = proto ? Object.getOwnPropertyDescriptor(proto, 'parentElement')?.get : null;
        return getter ? getter.call(element) : element.parentElement;
    }

    #children(element) {
        const proto = this.#document.defaultView?.Element?.prototype;
        const getter = proto ? Object.getOwnPropertyDescriptor(proto, 'children')?.get : null;
        return element ? (getter ? getter.call(element) : element.children) : null;
    }

    #canPick(element) {
        const doc = this.#document;
        return element?.nodeType === 1 && element.isConnected && element.getRootNode() === doc
            && ![this.#host, doc.documentElement, doc.body].includes(element);
    }

    #validateElement(element) {
        if (!this.#canPick(element)) throw new Error('Select an element inside the current document');
    }

    #highlight(element) {
        try { this.#validateElement(element); } catch { if (this.#box) this.#box.style.display = 'none'; return; }
        const bounds = element.getBoundingClientRect();
        const left = bounds.left;
        const top = bounds.top;
        const locked = this.#state === 'selected';
        Object.assign(this.#box.style, locked ? {
            display: 'block',
            left: `${left}px`,
            top: `${top}px`,
            width: `${bounds.width}px`,
            height: `${bounds.height}px`,
            border: '3px solid #ff2e43',
            outline: '2px solid rgba(255,255,255,.95)',
            outlineOffset: '0px',
            background: 'repeating-linear-gradient(-45deg,rgba(255,46,67,.30) 0 6px,rgba(255,46,67,.16) 6px 12px)',
            boxShadow: '0 0 0 9999px rgba(0,0,0,.42), inset 0 0 0 1px rgba(255,255,255,.65)',
        } : {
            display: 'block',
            left: `${left}px`,
            top: `${top}px`,
            width: `${bounds.width}px`,
            height: `${bounds.height}px`,
            border: '3px solid #1a73e8',
            outline: '1.5px solid rgba(255,255,255,.92)',
            outlineOffset: '0px',
            background: 'rgba(26,115,232,.24)',
            boxShadow: '0 0 0 1px rgba(0,0,0,.25)',
        });
        if (this.#badge) {
            const tag = this.#localName(element) || 'el';
            const id = this.#attr(element, 'id');
            const idPart = id ? `#${id}` : '';
            const cls = !idPart ? this.#classes(element) : [];
            const clsPart = cls.length ? `.${cls[0]}` : '';
            const dims = `${Math.round(bounds.width)}×${Math.round(bounds.height)}`;
            this.#badge.textContent = `${tag}${idPart}${clsPart} · ${dims}`;
            this.#badge.style.background = locked ? '#e51c35' : '#1a73e8';
            this.#badge.style.top = top < 28 ? '4px' : '-24px';
            this.#badge.style.left = top < 28 ? '4px' : '0px';
        }
    }

    select(element, history = []) {
        if (!['selecting', 'selected', 'preview'].includes(this.#state)) throw new Error('Picker is not active');
        this.#assertURL();
        this.#validateElement(element); this.#clearPreview();
        const targetDoc = element.ownerDocument;
        // Hex escapes also pass the host's CSS rule boundary checks for literal braces in IDs/classes.
        const escape = value => this.#document.defaultView.CSS.escape(value)
            .replace(/\\([{}])/g, (_, brace) => brace === '{' ? '\\7b ' : '\\7d ');
        const candidates = [];
        const id = this.#attr(element, 'id');
        if (id) candidates.push(`#${escape(id)}`);
        const classes = this.#classes(element).filter(name => name.length <= 128).slice(0, 3);
        const tag = this.#localName(element);
        if (classes.length) candidates.push(`${escape(tag)}${classes.map(name => `.${escape(name)}`).join('')}`);
        const path = [];
        let node = element;
        while (node && node !== targetDoc.documentElement && path.length < 32) {
            const nodeTag = this.#localName(node);
            const siblings = Array.from(this.#children(this.#parentElement(node)) || [])
                .filter(sibling => this.#localName(sibling) === nodeTag);
            path.unshift(`${escape(nodeTag)}:nth-of-type(${siblings.indexOf(node) + 1})`);
            const selector = path.join(' > ');
            const matches = targetDoc.querySelectorAll(selector);
            if (matches.length === 1 && matches[0] === element) { candidates.push(selector); break; }
            node = this.#parentElement(node);
        }
        const valid = Array.from(new Set(candidates)).filter(selector => {
            try { this.#checkedSelector(selector); return true; } catch { return false; }
        });
        if (!valid.length) throw new Error('Could not build a bounded selector');
        this.#candidates = valid;
        this.#path = history;
        this.#target = element; this.#selector = this.#candidates[0]; this.#state = 'selected';
        // Snapshot before preview hides the target; native controls use it only as a docking hint.
        const bounds = element.getBoundingClientRect();
        const viewport = this.#document.defaultView.visualViewport;
        const height = viewport?.height || this.#document.defaultView.innerHeight;
        const center = (bounds.top + bounds.height / 2 - (viewport?.offsetTop || 0)) / height;
        this.#anchorY = Number.isFinite(center) ? Math.max(0, Math.min(1, center)) : null;
        this.#selectionId++;
        this.#highlight(element); this.#emit(); return this.state;
    }

    selectParent() {
        if (!this.#target) throw new Error('Select an element first');
        this.#validateElement(this.#target);
        return this.select(this.#parentElement(this.#target), [...this.#path, this.#target]);
    }

    selectBack() {
        this.#assertURL();
        const child = this.#path.at(-1);
        // A matching selector can now belong to a different sibling after a page update.
        if (!this.#canPick(child) || this.#parentElement(child) !== this.#target) {
            this.#path = [];
            this.#emit();
            throw new Error('Selected element changed');
        }
        return this.select(child, this.#path.slice(0, -1));
    }

    #checkedSelector(selector, target) {
        const targetDoc = this.#document;
        if (typeof selector !== 'string' || !selector.trim()) throw new TypeError('Empty selector');
        if (selector.length > 4096) throw new TypeError('Selector is too long');
        if (/[{}\r\n\0]/.test(selector)) {
            throw new TypeError('Invalid selector');
        }
        let nodes;
        try { nodes = targetDoc.querySelectorAll(selector); }
        catch { throw new TypeError('Invalid selector'); }
        // Save can echo the generated selector explicitly. Only a different, edited
        // selector may intentionally match elements other than the original pick.
        if (target && selector.trim() === this.#candidates[0] && !target.matches(selector)) {
            if (this.#state === 'preview' && this.#selector === selector.trim()) {
                this.#clearPreview();
                this.#restoreSelected();
            }
            throw new Error('Selected element changed');
        }
        if (!nodes.length) throw new Error('Selector does not match any elements');
        if (Array.from(nodes).some(node => [this.#host, targetDoc.body, targetDoc.documentElement].includes(node))) {
            throw new Error('Selector would hide the document or picker');
        }
        return { selector: selector.trim(), count: nodes.length };
    }

    #restoreSelected() {
        if (this.#state === 'preview') {
            this.#state = 'selected';
            if (this.#target) this.#highlight(this.#target);
            this.#emit();
        }
    }

    preview(selector = this.#selector) {
        if (!['selected', 'preview'].includes(this.#state)) throw new Error('Select an element first');
        this.#assertURL();
        this.#validateElement(this.#target);
        const checked = this.#checkedSelector(selector, this.#target);
        this.#clearPreview();
        if (this.#styleSink) {
            const epoch = ++this.#epoch;
            let pending;
            try {
                pending = Promise.resolve(this.#styleSink.replace(checked.selector));
            } catch (error) {
                if (epoch === this.#epoch) this.#restoreSelected();
                throw error;
            }
            return pending.then(() => {
                if (epoch !== this.#epoch) throw new Error('Preview was cancelled');
                this.#assertURL();
                try {
                    this.#validateElement(this.#target);
                    checked.count = this.#checkedSelector(checked.selector, this.#target).count;
                } catch (error) {
                    this.#clearPreview();
                    this.#state = 'selected';
                    if (this.#target) this.#highlight(this.#target);
                    this.#emit();
                    throw error;
                }
                this.#previewActive = true;
                this.#selector = checked.selector; this.#state = 'preview'; this.#box.style.display = 'none';
                this.#count = checked.count;
                this.#emit({ count: checked.count }); return checked;
            }, error => {
                if (epoch === this.#epoch && this.#state === 'preview') {
                    this.#clearPreview();
                    this.#restoreSelected();
                }
                throw error;
            });
        }
        this.#preview = this.#document.createElement('style');
        this.#preview.textContent = `${checked.selector}\n{display:none!important;}`;
        this.#document.documentElement.append(this.#preview);
        if (!this.#preview.sheet) {
            this.#clearPreview();
            this.#restoreSelected();
            throw new Error('Preview stylesheet was blocked');
        }
        this.#selector = checked.selector; this.#state = 'preview'; this.#box.style.display = 'none';
        this.#count = checked.count;
        this.#emit({ count: checked.count }); return checked;
    }

    async cancelPreview() {
        if (!['selected', 'preview'].includes(this.#state)) throw new Error('Select an element first');
        this.#assertURL();
        const epoch = ++this.#epoch;
        // Keep the preview state on failure so the user can retry clearing the host stylesheet.
        if (this.#styleSink) await this.#styleSink.clear();
        if (epoch !== this.#epoch) throw new Error('Preview was cancelled');
        this.#assertURL();
        this.#preview?.remove(); this.#preview = undefined;
        this.#previewActive = false; this.#count = 0; this.#state = 'selected';
        this.#highlight(this.#target); this.#emit();
        return this.state;
    }

    #assertURL() { if (pageURL(this.#document) !== this.#url) { this.cancel(); throw new Error('Document URL changed'); } }

    async commit() {
        if (!['selected', 'preview'].includes(this.#state)) throw new Error('Select an element first');
        this.#assertURL();
        this.#validateElement(this.#target);
        const { selector } = this.#checkedSelector(this.#selector, this.#target);
        const epoch = ++this.#epoch;
        this.#saveController = new AbortController();
        this.#state = 'saving'; this.#emit();
        try {
            const result = await this.#save({ url: this.#url, selector, documentId: this.#documentId, signal: this.#saveController.signal });
            if (epoch !== this.#epoch) return false;
            this.#assertURL();
            if (result?.saved !== true) throw new Error('Rule save was not acknowledged');
            this.#cleanup(); this.#state = 'saved'; this.#emit(); return result;
        } catch (error) {
            if (epoch !== this.#epoch) return false;
            if (epoch === this.#epoch) { this.#state = (this.#preview || this.#previewActive) ? 'preview' : 'selected'; this.#emit({ error: String(error.message || error) }); }
            throw error;
        }
    }

    #clearPreview() {
        this.#epoch++; this.#preview?.remove(); this.#preview = undefined;
        this.#previewActive = false; this.#count = 0;
        // Lifecycle cleanup is best effort; explicit cancelPreview waits for acknowledgement above.
        try { Promise.resolve(this.#styleSink?.clear()).catch(() => {}); } catch { }
    }
    #cleanup() {
        this.#path = [];
        this.#clearPreview(); this.#host?.remove(); this.#host = this.#box = this.#badge = undefined;
        this.#document.removeEventListener('pointermove', this.#pointer, true);
        this.#document.removeEventListener('click', this.#click, true);
        this.#document.removeEventListener('keydown', this.#key, true);
        this.#document.defaultView.removeEventListener('pagehide', this.#leave);
        this.#document.defaultView.removeEventListener('popstate', this.#leave);
        this.#document.defaultView.removeEventListener('hashchange', this.#leave);
        this.#document.defaultView.removeEventListener('scroll', this.#viewport, true);
        this.#document.defaultView.removeEventListener('resize', this.#viewport);
    }
    cancel(notify = true) {
        const wasActive = this.#state !== 'idle' && this.#state !== 'cancelled';
        this.#epoch++; this.#saveController?.abort(); this.#saveController = undefined;
        this.#cleanup(); this.#target = undefined; this.#candidates = []; this.#selector = ''; this.#anchorY = null;
        this.#state = 'cancelled'; if (wasActive && notify) this.#emit();
    }
}
