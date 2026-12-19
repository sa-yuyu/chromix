// @noframes
// @inject-into __REALM__
// @run-at __RUN_AT__
// @grant GM.getValue
// @grant GM_getValue
// @grant GM_listValues
// @grant GM.setValue
// @grant GM.setValues
// @grant GM.deleteValue
// ==/UserScript==
(async () => {
  if (GM_info.injectInto !== '__REALM__') throw Error('wrong realm');
  if (role === 'a') {
    await GM.setValues({counter: 9, removed: true, moved: 'old', keep: 'stable'});
    await Promise.all([GM.setValue('counter', 10), GM.deleteValue('removed')]);
    await GM.deleteValue('moved');
    await GM.setValue('moved', '新值');
    await report('saved', {counter: GM_getValue('counter')});
    location.replace('b');
  } else {
    // Capture both reads before the first bridge exchange can correct a stale registration.
    const first = GM_getValue('counter', 0), removed = GM_getValue('removed', false);
    const keys = GM_listValues(), moved = GM_getValue('moved'), keep = GM_getValue('keep');
    const value = await GM.getValue('counter', 0);
    await GM.setValue('counter', first + 1);
    await report('incremented', {first, value, removed, keys, moved, keep, counter: GM_getValue('counter')});
  }
})();
