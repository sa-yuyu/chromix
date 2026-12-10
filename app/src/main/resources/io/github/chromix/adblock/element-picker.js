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
        this.#pointer = event => { if (this.#requireTrusted && !event.isTrusted) return; if (this.#state === 'selecting') this.#highlight(this.#resolvePoint(event)); };
        this.#click = event => {
            if (this.#requireTrusted && !event.isTrusted) return;
            if (!['selecting', 'selected', 'preview', 'saving'].includes(this.#state)) return;
            event.preventDefault(); event.stopImmediatePropagation();
            if (this.#state === 'preview' || this.#state === 'saving') return;
            try { this.select(this.#resolvePoint(event)); } catch (error) { this.#emit({ error: error.message }); }
        };
        this.#key = event => { if (this.#requireTrusted && !event.isTrusted) return; if (event.key === 'Escape') { event.preventDefault(); this.cancel(); } };
        this.#leave = () => this.cancel();
        this.#viewport = () => {
            if (['selecting', 'selected'].includes(this.#state) && this.#target?.isConnected) this.#highlight(this.#target);
        };
    }

    get state() { return { state: this.#state, selector: this.#selector, candidates: [...this.#candidates], count: this.#count,
        selectionId: this.#selectionId, anchorY: this.#anchorY }; }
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

    #resolvePoint(event) {
        let el = event.target;
        let x = event.clientX, y = event.clientY;
        // Descend into accessible same-origin iframes (up to 4 levels) so users can pick inner ad elements.
        for (let depth = 0; depth < 4 && el && el.localName === 'iframe'; depth++) {
            let doc;
            try { doc = el.contentDocument; } catch { break; }
            if (!doc || !doc.documentElement) break;
            const rect = el.getBoundingClientRect();
            const inner = doc.elementFromPoint(x - rect.left, y - rect.top);
            if (!inner || inner === doc.documentElement || inner === doc.body) break;
            x -= rect.left; y -= rect.top;
            el = inner;
        }
        return el;
    }

    #frameOffset(element) {
        let left = 0, top = 0, win = element.ownerDocument?.defaultView;
        while (win && win !== this.#document.defaultView) {
            const frame = win.frameElement;
            if (!frame) break;
            const r = frame.getBoundingClientRect();
            left += r.left; top += r.top;
            win = frame.ownerDocument?.defaultView;
        }
        return { left, top };
    }

    #validateElement(element) {
        if (!element || element.nodeType !== 1 || !element.isConnected) {
            throw new Error('Select an element inside the current document');
        }
        const doc = element.ownerDocument;
        if (!doc || (doc !== this.#document && doc.defaultView?.top !== this.#document.defaultView)) {
            throw new Error('Select an element inside the current document');
        }
        if (element.getRootNode() !== doc || [this.#host, doc.documentElement, doc.body].includes(element)) {
            throw new Error('Select an element inside the current document');
        }
    }

    #highlight(element) {
        try { this.#validateElement(element); } catch { if (this.#box) this.#box.style.display = 'none'; return; }
        const bounds = element.getBoundingClientRect();
        const offset = this.#frameOffset(element);
        const left = bounds.left + offset.left;
        const top = bounds.top + offset.top;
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
            const tag = element.localName || 'el';
            const idPart = element.id ? `#${element.id}` : '';
            const clsPart = !idPart && element.classList?.length ? `.${element.classList[0]}` : '';
            const dims = `${Math.round(bounds.width)}×${Math.round(bounds.height)}`;
            this.#badge.textContent = `${tag}${idPart}${clsPart} · ${dims}`;
            this.#badge.style.background = locked ? '#e51c35' : '#1a73e8';
            this.#badge.style.top = top < 28 ? '4px' : '-24px';
            this.#badge.style.left = top < 28 ? '4px' : '0px';
        }
    }

    select(element) {
        if (!['selecting', 'selected', 'preview'].includes(this.#state)) throw new Error('Picker is not active');
        this.#assertURL();
        this.#validateElement(element); this.#clearPreview();
        const targetDoc = element.ownerDocument;
        // Hex escapes also pass the host's CSS rule boundary checks for literal braces in IDs/classes.
        const escape = value => this.#document.defaultView.CSS.escape(value)
            .replace(/\\([{}])/g, (_, brace) => brace === '{' ? '\\7b ' : '\\7d ');
        const candidates = [];
        if (element.id) candidates.push(`#${escape(element.id)}`);
        const classes = Array.from(element.classList).filter(name => name.length <= 128).slice(0, 3);
        if (classes.length) candidates.push(`${escape(element.localName)}${classes.map(name => `.${escape(name)}`).join('')}`);
        const path = [];
        let node = element;
        while (node && node !== targetDoc.documentElement && path.length < 32) {
            const siblings = Array.from(node.parentElement?.children || []).filter(sibling => sibling.localName === node.localName);
            path.unshift(`${escape(node.localName)}:nth-of-type(${siblings.indexOf(node) + 1})`);
            const selector = path.join(' > ');
            const matches = targetDoc.querySelectorAll(selector);
            if (matches.length === 1 && matches[0] === element) { candidates.push(selector); break; }
            node = node.parentElement;
        }
        this.#candidates = Array.from(new Set(candidates)).filter(selector => {
            try { this.#checkedSelector(selector, targetDoc); return true; } catch { return false; }
        });
        if (!this.#candidates.length) throw new Error('Could not build a bounded selector');
        this.#target = element; this.#selector = this.#candidates[0]; this.#state = 'selected';
        // Snapshot before preview hides the target; native controls use it only as a docking hint.
        const bounds = element.getBoundingClientRect();
        const offset = this.#frameOffset(element);
        const viewport = this.#document.defaultView.visualViewport;
        const height = viewport?.height || this.#document.defaultView.innerHeight;
        const center = (bounds.top + offset.top + bounds.height / 2 - (viewport?.offsetTop || 0)) / height;
        this.#anchorY = Number.isFinite(center) ? Math.max(0, Math.min(1, center)) : null;
        this.#selectionId++;
        this.#highlight(element); this.#emit(); return this.state;
    }

    selectParent() {
        if (!this.#target) throw new Error('Select an element first');
        const parent = this.#target.parentElement;
        const targetDoc = this.#target.ownerDocument;
        if (!parent || parent === targetDoc.body || parent === targetDoc.documentElement) {
            const frameEl = targetDoc !== this.#document ? targetDoc.defaultView?.frameElement : null;
            if (frameEl) return this.select(frameEl);
        }
        return this.select(parent);
    }

    #checkedSelector(selector, targetDoc = this.#target?.ownerDocument || this.#document) {
        if (typeof selector !== 'string' || !selector.trim()) throw new TypeError('Empty selector');
        if (selector.length > 4096) throw new TypeError('Selector is too long');
        if (/[{}\r\n\0]/.test(selector)) {
            throw new TypeError('Invalid selector');
        }
        let nodes;
        try { nodes = targetDoc.querySelectorAll(selector); }
        catch { throw new TypeError('Invalid selector'); }
        if (!nodes.length) throw new Error('Selector does not match any elements');
        if (Array.from(nodes).some(node => [this.#host, targetDoc.body, targetDoc.documentElement].includes(node))) {
            throw new Error('Selector would hide the document or picker');
        }
        return { selector: selector.trim(), count: nodes.length };
    }

    preview(selector = this.#selector) {
        if (!['selected', 'preview'].includes(this.#state)) throw new Error('Select an element first');
        this.#assertURL();
        const checked = this.#checkedSelector(selector);
        this.#clearPreview();
        if (this.#styleSink) {
            const epoch = ++this.#epoch;
            return this.#styleSink.replace(checked.selector).then(() => {
                if (epoch !== this.#epoch) throw new Error('Preview was cancelled');
                this.#assertURL(); this.#previewActive = true;
                this.#selector = checked.selector; this.#state = 'preview'; this.#box.style.display = 'none';
                this.#count = checked.count;
                this.#emit({ count: checked.count }); return checked;
            });
        }
        this.#preview = this.#document.createElement('style');
        this.#preview.textContent = `${checked.selector}\n{display:none!important;}`;
        this.#document.documentElement.append(this.#preview);
        if (!this.#preview.sheet) { this.#clearPreview(); throw new Error('Preview stylesheet was blocked'); }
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
        const { selector } = this.#checkedSelector(this.#selector);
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
