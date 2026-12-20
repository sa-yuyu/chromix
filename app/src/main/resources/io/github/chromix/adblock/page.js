// SPDX-License-Identifier: GPL-3.0-or-later

// This entire bundle runs in a named isolated world, never the page's main world.
function install(binding, key) {
    if (globalThis[key]) return;
    const send = globalThis[binding];
    const pending = new Map();
    let serial = 0, documentId, runtime, picker, rootObserver, dead = false, heartbeat = Date.now();
    const notify = (type, data = {}) => { if (!dead) send(JSON.stringify({ type, documentId, ...data })); };
    function request(type, data = {}, signal) {
        if (dead || signal?.aborted) return Promise.reject(new Error('Document operation cancelled'));
        if (pending.size >= 8) return Promise.reject(new Error('Too many document operations'));
        return new Promise((resolve, reject) => {
            const id = ++serial;
            const cancel = () => { notify('cancel', { id }); finish(undefined, new Error('Document operation cancelled')); };
            const timer = setTimeout(cancel, 5000);
            const finish = (value, error) => {
                if (!pending.delete(id)) return;
                clearTimeout(timer); signal?.removeEventListener('abort', cancel);
                if (error) reject(error); else resolve(value);
            };
            pending.set(id, finish); signal?.addEventListener('abort', cancel, { once: true });
            try { notify(type, { ...data, id }); } catch (error) { finish(undefined, error); }
        });
    }
    const ignore = promise => { promise.catch(() => {}); };
    const report = () => notify('status', { status: runtime?.status });
    function reset() {
        if (!documentId || dead) return;
        runtime?.dispose(); rootObserver?.disconnect();
        runtime = new CosmeticRuntime({ document, documentId,
            query: (details, { signal }) => request('query', details, signal),
            styleSink: {
                replace: (plan, { signal }) => request('apply', { ticket: plan.ticket }, signal),
                clear: () => ignore(request('clear')),
            },
        });
        const start = () => { rootObserver?.disconnect(); rootObserver = undefined; void runtime.start().then(report); };
        if (document.documentElement) start();
        else {
            rootObserver = new MutationObserver(() => { if (document.documentElement) start(); });
            rootObserver.observe(document, { childList: true });
        }
    }
    function stop() {
        if (dead) return;
        picker?.cancel(); runtime?.dispose(); rootObserver?.disconnect();
        for (const finish of Array.from(pending.values())) finish(undefined, new Error('Document closed'));
        dead = true; clearInterval(watchdog);
        globalThis.removeEventListener('pagehide', leave);
        globalThis.removeEventListener('pageshow', resume);
    }
    const leave = event => { if (!event.persisted) stop(); };
    const resume = () => { heartbeat = Date.now(); if (!dead) notify('ready'); };
    globalThis.addEventListener('pageshow', resume);
    globalThis.addEventListener('pagehide', leave);
    const watchdog = setInterval(() => { if (Date.now() - heartbeat > 15000) stop(); }, 3000);
    globalThis[key] = Object.freeze({
        start(id) {
            if (dead || documentId) return;
            documentId = id; reset();
            picker = new ElementPicker({ document, documentId,
                onChange: state => notify('picker', { state }),
                save: ({ selector, signal }) => request('save', { selector }, signal),
                styleSink: {
                    replace: selector => request('preview', { selector }),
                    clear: () => request('clearPreview'),
                },
            });
        },
        reply(id, value, error) { pending.get(id)?.(value, error ? new Error(error) : undefined); },
        reset,
        refresh() { picker?.cancel(); return runtime?.refresh().then(report); },
        heartbeat() { heartbeat = Date.now(); runtime?.discoverShadows(); report(); return !dead; },
        async action(action, selector) {
            switch (action) {
                case 'start': case 'reselect': picker.start(); break;
                case 'parent': case 'back':
                    // Wait for the host to unhide the element before measuring the next highlight.
                    if (picker.state.state === 'preview') await picker.cancelPreview();
                    if (action === 'parent') picker.selectParent();
                    else picker.selectBack();
                    break;
                case 'preview': await picker.preview(selector); break;
                case 'unpreview': await picker.cancelPreview(); break;
                case 'save': await picker.preview(selector); await picker.commit(); break;
                case 'cancel': picker.cancel(); break;
                default: throw new Error('Unknown picker action');
            }
            return picker.state;
        },
        dispose: stop,
    });
    notify('ready');
}
