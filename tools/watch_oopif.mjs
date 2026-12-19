// Observe only the requested frames on the current regression server, never attach to them.
import { once } from 'node:events';
import { createInterface } from 'node:readline';

const port = process.argv[2];
const base = 'http://127.0.0.1:' + port;
const lines = createInterface({input: process.stdin});
const [spec] = await once(lines, 'line');
const [sitePort, expectedPath, mode] = spec.split(' ');
lines.close();
const version = await (await fetch(base + '/json/version', {signal: AbortSignal.timeout(3000)})).json();
const ws = new WebSocket('ws://127.0.0.1:' + port + new URL(version.webSocketDebuggerUrl).pathname);
await once(ws, 'open');
const frames = new Map();
let observed = false;
ws.addEventListener('message', ({data}) => {
  if (observed) return;
  const {method, params} = JSON.parse(data);
  if (method === 'Target.targetDestroyed') frames.delete(params.targetId);
  const info = params?.targetInfo;
  if (!info || info.type !== 'iframe' || !info.targetId) return;
  frames.delete(info.targetId);
  if (!URL.canParse(info.url)) return;
  const url = new URL(info.url);
  if (url.protocol !== 'http:' || url.port !== sitePort) return;
  if (mode === 'child') {
    if (url.href === 'http://localhost:' + sitePort + expectedPath) {
      observed = true;
      console.log('child');
      ws.close();
    }
    return;
  }
  if (!url.pathname.endsWith('/scriptlet-frame')) return;
  if (expectedPath && url.pathname !== expectedPath) return;
  const kind = url.searchParams.get('case');
  if ((kind === 'cross' && url.hostname === 'localhost') ||
      (kind === 'nested' && url.hostname === '127.0.0.1')) frames.set(info.targetId, {kind, path:url.pathname});
  const live = [...frames.values()];
  if (live.some(a => a.kind === 'cross' && live.some(b => b.kind === 'nested' && a.path === b.path))) {
    observed = true;
    console.log('nested');
    ws.close();
  }
});
ws.send(JSON.stringify({id: 1, method: 'Target.setDiscoverTargets',
  params: {discover: true, filter: [{type: 'iframe'}]}}));
