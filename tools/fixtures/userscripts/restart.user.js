// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.getValue
// @grant GM.setValue
// @grant GM_setValue
// @grant GM.setValues
// @grant GM.listValues
// ==/UserScript==
(async () => {
  const trace = phase => fetch('trace/'+role, {method:'POST', body:JSON.stringify({phase})});
  trace('entered');
  const longKey = 'x'.repeat(1025);
  const old = await GM.getValue(longKey, 'none');
  trace('read');
  if (role === 'a') {
    // Reject the entire first batch, including its valid key, then commit a second write.
    const bad = GM.setValues({ recovered: 1, excess: '界'.repeat(3 * 1024 * 1024) }).then(() => false, () => true);
    const good = GM.setValue('recovered', 2);
    if (!await bad) throw new Error('oversize batch accepted');
    await good;
    if (await GM.getValue('recovered') !== 2) throw new Error('stale write correction');
    await GM.setValue('empty', 1);
    await GM.setValues({ empty: undefined, nan: NaN, inf: Infinity, neg: -Infinity });
    for (let i = 0; i < 66; i++) GM_setValue('burst' + i, i);
  } else {
    for (let i = 0; i < 66; i++) {
      if (await GM.getValue('burst' + i) !== i) throw new Error('lost burst value ' + i);
    }
    if (await GM.getValue('recovered') !== 2 || await GM.getValue('empty', 99) !== 99
        || (await GM.listValues()).includes('empty') || !Number.isNaN(await GM.getValue('nan'))
        || await GM.getValue('inf') !== Infinity || await GM.getValue('neg') !== -Infinity) {
      throw new Error('restart value mismatch');
    }
  }
  await GM.setValue(longKey, role);
  trace('written');
  await report(role, {old, value:await GM.getValue(longKey)});
})();
