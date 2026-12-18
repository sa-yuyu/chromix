// @noframes
// @inject-into content
// @run-at __RUN_AT__
// @grant GM.getValue
// @grant GM_getValue
// @grant GM.setValue
// @grant GM.setValues
// @grant GM.deleteValue
// ==/UserScript==
(async () => {
  if (role === 'a') {
    await GM.setValues({counter: 9, removed: true});
    await Promise.all([GM.setValue('counter', 10), GM.deleteValue('removed')]);
    await report('saved', {counter: GM_getValue('counter')});
    location.replace('b');
  } else {
    // Capture both reads before the first bridge exchange can correct a stale registration.
    const first = GM_getValue('counter', 0), removed = GM_getValue('removed', false);
    const value = await GM.getValue('counter', 0);
    await GM.setValue('counter', first + 1);
    await report('incremented', {first, value, removed, counter: GM_getValue('counter')});
  }
})();
