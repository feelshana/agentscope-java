import test from 'node:test';
import assert from 'node:assert/strict';
import { findName, searchNames } from '../src/utils/pinyinSearch.ts';

const names = ['用户留存', '用户流程日志', '订单_明细 (新)', 'App 启动次数', '重庆增长报表', '女性用户'].map(name => ({ name }));
const found = query => searchNames(names, query).map(h => h.item.name);
const marked = (name, query) => { const f = findName(name, query); return f && name.slice(f.start, f.end); };

test('a name is found by its characters, its pinyin, its initials, or a mix', () => {
  for (const q of ['用户留存', 'yonghuliucun', 'yhlc', '用户lc', 'yong hu liu cun', 'YHLC', 'yonghlc']) assert.ok(found(q).includes('用户留存'), q);
  assert.deepEqual(found('yhlcr'), ['用户流程日志']);
  assert.deepEqual(found('yonghuliucheng'), ['用户流程日志']);
  assert.deepEqual(found('nvxing'), ['女性用户']);
  assert.deepEqual(found('zzz'), []);
  assert.equal(found('').length, names.length);
});

test('it is found while it is still being typed', () => {
  const whole = 'yonghuliucun';
  for (let n = 1; n <= whole.length; n++) assert.ok(found(whole.slice(0, n)).includes('用户留存'), whole.slice(0, n));
});

test('characters read in several ways are found by each', () => {
  for (const q of ['chongqing', 'zhongqing', 'cqzz', 'zengzhang', 'zengchang']) assert.ok(found(q).includes('重庆增长报表'), q);
});

test('signs and spaces inside a name do not get in the way, and the match can be marked', () => {
  assert.equal(marked('订单_明细 (新)', 'ddmx'), '订单_明细');
  assert.equal(marked('订单_明细 (新)', 'mxx'), '明细 (新');
  assert.equal(marked('App 启动次数', 'app启动'), 'App 启动');
  assert.equal(marked('App 启动次数', 'qdcs'), '启动次数');
  assert.equal(marked('用户留存', '留存'), '留存');
});

test('names that contain the very characters come first, the rest keep their order', () => {
  const list = [{ name: '啊报表' }, { name: '日报 bb' }, { name: 'bb 汇总' }, { name: '版本' }];
  assert.deepEqual(searchNames(list, 'bb').map(h => h.item.name), ['日报 bb', 'bb 汇总', '啊报表', '版本']);
});
