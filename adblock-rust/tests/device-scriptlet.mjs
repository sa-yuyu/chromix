// Run with Node 22+, an active Chrome DevTools socket and one selected adb device.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { setTimeout as delay } from 'node:timers/promises';

const generator = process.argv[2];
assert.ok(generator, 'pass the arm64 document_script executable as the first argument');
const adb = (...args) => execFileSync('adb', args, { encoding: 'utf8' }).trim();
const bootstrap = readFileSync(new URL('../../app/src/main/resources/io/github/chromix/adblock/scriptlet-bootstrap.js', import.meta.url), 'utf8');
const firstScript = `<script>
    window.showAds = true;
    const parsed = JSON.parse('{"promotion":true,"article":42}');
    window.firstValue = parsed.article === 42 && 'promotion' in parsed && window.showAds;
    if (parsed.article !== 42) window.firstValue = 'lost article';
    </script>`;
const server = createServer((req, res) => {
    res.setHeader('Content-Type', 'text/html');
    res.setHeader('Cache-Control', 'no-store');
    res.end(firstScript + (req.url.startsWith('/?case=') ? `<script>
        window.results = { run: location.search, main: window.firstValue };
        onmessage = e => {
            for (const frame of document.querySelectorAll('iframe')) {
                if (frame.contentWindow === e.source) results[frame.id] = e.data;
            }
        };
        </script><iframe id="same" src="/child"></iframe><iframe id="cross"
        src="http://localhost:${server.address().port}/child"></iframe>`
        : '<script>parent.postMessage(firstValue, "*");</script>'));
});
server.listen(0, '127.0.0.1');
await once(server, 'listening');
const port = server.address().port;
const origin = 'http://127.0.0.1:' + port;
let forward, reverse, target, socket, deviceDir;
try {
    deviceDir = adb('shell', 'mktemp', '-d', '/data/local/tmp/chromix-scriptlet.XXXXXX');
    adb('push', generator, deviceDir + '/document_script');
    adb('shell', 'chmod', '700', deviceDir + '/document_script');
    adb('reverse', '--no-rebind', 'tcp:' + port, 'tcp:' + port);
    reverse = true;
    forward = adb('forward', 'tcp:0', 'localabstract:chrome_devtools_remote');
    const endpoint = 'http://127.0.0.1:' + forward;
    const start = origin + '/start';
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', start,
        '--ez', 'create_new_tab', 'true', '-p', 'com.android.chrome');
    for (let i = 0; i < 50 && !target; i++) {
        await delay(100);
        target = (await (await fetch(endpoint + '/json/list')).json()).find(t => t.url === start);
    }
    assert.ok(target, 'test tab missing');
    socket = new WebSocket(target.webSocketDebuggerUrl);
    await once(socket, 'open');
    let serial = 0;
    const pending = new Map();
    socket.onmessage = ({ data }) => {
        const reply = JSON.parse(data);
        if (!Number.isSafeInteger(reply?.id) || reply.id <= 0) return;
        const request = pending.get(reply.id);
        if (!request) return;
        request.resolve(reply);
    };
    async function command(method, params) {
        const id = ++serial;
        const signal = AbortSignal.timeout(5000);
        try {
            const reply = await new Promise((resolve, reject) => {
                pending.set(id, { resolve });
                signal.onabort = () => reject(new Error(method + ' timed out'));
                socket.send(JSON.stringify({ id, method, params }));
            });
            assert.ok(!reply.error, JSON.stringify(reply.error));
            return reply.result;
        } finally {
            pending.delete(id);
            signal.onabort = null;
        }
    }
    await command('Page.enable', {});
    const crossOrigin = 'http://localhost:' + port;
    const rule = '127.0.0.1##+js(set-constant, showAds, false)';
    const crossRule = 'localhost##+js(set-constant, showAds, false)';
    const cases = [
        ['main', [rule], false, true],
        ['cross', [crossRule], true, false],
        ['both', [rule, crossRule], false, false],
        ['cross-exception', [rule, crossRule, crossRule.replace('##', '#@#')], false, true],
        ['main-exception', [rule, rule.replace('##', '#@#')], true, true],
        ['disabled', [], true, true],
        ['json-prune', ['localhost##+js(json-prune, promotion)'], true, false],
    ];
    for (const [name, rules, main, cross] of cases) {
        const registrations = [];
        for (const documentOrigin of [origin, crossOrigin]) {
            const program = execFileSync('adb', ['shell', '-T', deviceDir + '/document_script', documentOrigin],
                { input: rules.join('\n'), encoding: 'utf8' });
            if (!program) continue;
            const registration = await command('Page.addScriptToEvaluateOnNewDocument', {
                source: bootstrap.replace('__CONFIG__', JSON.stringify({
                    key: '__chromixResourceTest', enabled: true, host: new URL(documentOrigin).hostname,
                    root: '', disabledSites: [],
                })).replace('__PROGRAM__', () => program),
            });
            registrations.push(registration);
        }
        const run = '?case=' + name;
        await command('Page.navigate', { url: origin + '/' + run });
        let values;
        for (let attempt = 0; attempt < 100; attempt++) {
            await delay(100);
            const result = await command('Runtime.evaluate', { expression: 'window.results', returnByValue: true });
            values = result.result.value;
            if (values?.run === run && Object.keys(values).length === 4) break;
        }
        assert.deepEqual(values, { run, main, same: main, cross });
        console.log(name, values);
        for (const registration of registrations) await command('Page.removeScriptToEvaluateOnNewDocument', registration);
    }
} finally {
    socket?.close();
    try {
        if (target) await fetch('http://127.0.0.1:' + forward + '/json/close/' + target.id);
    } finally {
        if (forward) adb('forward', '--remove', 'tcp:' + forward);
        if (reverse) adb('reverse', '--remove', 'tcp:' + port);
        if (deviceDir) {
            adb('shell', 'rm', '-f', deviceDir + '/document_script');
            adb('shell', 'rmdir', deviceDir);
        }
        server.closeAllConnections();
        server.close();
    }
}
