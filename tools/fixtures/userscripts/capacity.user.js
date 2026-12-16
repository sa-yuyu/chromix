// @noframes
// @inject-into content
// @run-at document-end
// @grant GM.setValues
// @grant GM.getValue
// @grant GM.getValues
// @grant GM.listValues
// ==/UserScript==
(async () => {
__CHECK__
  if (location.pathname.endsWith('/restore')) {
      await check('capacity_restore', async () => {
        const values = await GM.getValues(['capacity_value', 'capacity_key_299', '键'.repeat(600)]);
        assert(values.capacity_value === '容量😀'.repeat(300000), '大容量存储刷新后内容变化');
        assert(values.capacity_key_299 === 299 && values['键'.repeat(600)] === 'long key', '多键或长键读取失败');
      }, 60000);
  } else {
    await check('storage_capacity', async () => {
      const values = { capacity_value: '容量😀'.repeat(300000), ['键'.repeat(600)]: 'long key' };
      for (let i = 0; i < 300; i++) values['capacity_key_' + i] = i;
      await GM.setValues(values);
      assert((await GM.getValue('capacity_value')) === values.capacity_value, '大容量存储往返不一致');
      const invalid = await GM.setValues({ capacity_key_299: -1, ['x'.repeat(1025)]: 0 })
        .then(() => false, () => true);
      assert(invalid && await GM.getValue('capacity_key_299') === 299, '失败后没有校正旧值');
      assert((await GM.listValues()).filter(key => key.startsWith('capacity_key_')).length === 300, '多键存储丢失');
    }, 60000);
  }
  document.documentElement.dataset.complete = 'yes';
})();
