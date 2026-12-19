// @inject-into content
// @run-at document-start
// @grant GM_registerMenuCommand
// @grant GM_unregisterMenuCommand
// @grant GM.registerMenuCommand
// @grant GM_log
// @grant GM.log
// ==/UserScript==
document.addEventListener('DOMContentLoaded', () => {
  const [, run, path] = location.pathname.split('/');
  const role = path === 'probe' ? 'main' : path;
  const marker = 'cx-' + run;
  const title = 'cx-' + role + '-' + run;
  const report = phase => document.dispatchEvent(new Event('cx-' + phase));
  let ok = true;
  if (role === 'main') {
    // Route a command beyond the original per-script limit and remove it on click.
    for (let i = 0; i < 64; i++) {
      GM_registerMenuCommand('Item ' + i, () => report('wrong'), {id: 'item-' + i});
    }
    const id = GM_registerMenuCommand(title, () => {
      GM_unregisterMenuCommand(id);
      report('called');
    }, {id:marker, title:'cx-action', autoClose:false});
    const plain = GM_log(marker + '-plain');
    const json = GM.log({probe:marker + '-中文😀'});
    GM_log(marker + '-large ' + 'x'.repeat(10000));
    ok = id === marker && plain === undefined && json === undefined;
  } else {
    GM.registerMenuCommand(title, () => report('called'), {id:marker});
  }
  document.documentElement.dataset.cxOk = String(ok);
  report('ready');
}, {once:true});
