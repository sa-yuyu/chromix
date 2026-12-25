// Only observe the regression tab. Never emit raw CDP events or URLs.
import { createInterface } from 'node:readline';

const lines = createInterface({input: process.stdin});
const timeout = setTimeout(() => process.exit(2), 30000);
let drain;
function disable() {
  clearTimeout(drain);
  drain = undefined;
  ws.send(JSON.stringify({id:2, method:'Network.disable'}));
}
const requests = new Map();
const results = [];
let stopping = false;
let ws;
lines.once('line', spec => {
  const [target, sitePort, prefix] = spec.split(' ');
  const base = 'http://localhost:' + sitePort + prefix + 'cancel?i=';
  ws = new WebSocket('ws://127.0.0.1:' + process.argv[2] + '/devtools/page/' + target);
  ws.onopen = () => ws.send(JSON.stringify({id:1, method:'Network.enable'}));
  ws.onerror = () => process.exit(3);
  ws.onclose = () => {
    if (!stopping) process.exit(4);
    clearTimeout(timeout);
  };
  ws.onmessage = ({data}) => {
    const {id, method, params:p, error} = JSON.parse(data);
    if (error) process.exit(5);
    if (id === 1) {
      console.log('ready');
      return;
    }
    if (id === 2) {
      console.log(JSON.stringify(results));
      stopping = true;
      ws.close();
      return;
    }
    if (method === 'Network.requestWillBeSent') {
      const url = p.request.url;
      if (requests.has(p.requestId)) process.exit(6);
      if (!url.startsWith(base)) return;
      const index = url.slice(base.length);
      if (!/^[0-7]$/.test(index) || p.type !== 'Document' || p.request.method !== 'GET' ||
          p.redirectResponse) process.exit(7);
      const row = {i:Number(index)};
      requests.set(p.requestId,row);
      results.push(row);
    } else if (method === 'Network.loadingFailed' || method === 'Network.loadingFinished') {
      const row = requests.get(p.requestId);
      if (!row) return;
      if (row.outcome) process.exit(8);
      row.outcome = method === 'Network.loadingFinished' ? 'finished' :
        p.canceled === true && p.errorText === 'net::ERR_ABORTED' && !p.blockedReason &&
        !p.corsErrorStatus ? 'aborted' : 'other-error';
      if (drain && complete()) disable();
    }
  };
});
const complete = () => results.length >= 8 && results.every(row => row.outcome);
lines.on('close', () => {
  if (ws?.readyState !== WebSocket.OPEN) process.exit(9);
  if (complete()) disable();
  else drain = setTimeout(disable, 3000);
});
