// @noframes
// @inject-into content
// @run-at document-end
// @grant GM_notification
// @grant GM.notification
// @grant GM_setClipboard
// @grant GM.setClipboard
// ==/UserScript==
(async () => {
  const key = 'cx-' + location.pathname.split('/')[1] + '-';
  const events = [];
  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
  const until = async name => {
    for (let i = 0; i < 160 && !events.includes(name); i++) await pause(50);
  };
  const stage = async name => {
    const response = await fetch(new URL('result', location.href), {
      method:'POST', body:JSON.stringify({name, events, doc:performance.timeOrigin})
    });
    if (!response.ok) throw Error('fixture stopped');
  };
  if (sessionStorage.getItem(key) === 'reload') {
    sessionStorage.removeItem(key);
    await stage('reloaded');
    return;
  }
  await stage('begin');
  const value = key + '中文 😀';
  await new Promise(resolve => GM_setClipboard(value, 'text', () => { events.push('text'); resolve(); }));
  await stage('text');
  await new Promise(resolve => GM.setClipboard('<b>'+value+'</b>', {type:'html'}, () => { events.push('html'); resolve(); }));
  await stage('html');
  function options(name, extra = {}) {
    return {title:'Chromix test', text:key+name, silent:true, timeout:30000,
      ondone() { events.push(name); }, ...extra};
  }
  const first = GM_notification(options('first', {tag:key}));
  await stage('first');
  const second = GM.notification(options('second', {tag:key}));
  await until('first');
  await stage('second');
  await first.remove();
  await stage('retained');
  const removal = second.remove();
  const concurrent = second.remove();
  if (removal !== concurrent) throw Error('duplicate notification removal');
  await Promise.all([removal, concurrent]);
  await second.remove();
  await until('second');
  await stage('removed');
  GM.notification(options('timeout', {timeout:3000}));
  await stage('timeout');
  await until('timeout');
  await stage('expired');
  GM.notification(options('click', {onclick(e) { e.preventDefault(); events.push('clicked'); }}));
  await stage('click');
  await until('click');
  await stage('clicked');
  GM.notification(options('leave'));
  await stage('leave');
  sessionStorage.setItem(key, 'reload');
  location.reload();
})();
