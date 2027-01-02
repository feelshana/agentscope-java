import test from 'node:test';
import assert from 'node:assert/strict';
import { addWish, barred, foreignText, lastOnes, unchecked } from '../src/utils/datasetPick.ts';

const list = ['a', 'b', 'c', 'd'].map(id => ({ id }));
const foreign = { a: ['status', 'cost_ms'], b: [], c: null };

test('a dataset with a field that has no Chinese name cannot be picked, one in use can', () => {
  assert.equal(barred('a', foreign, []), true);
  assert.equal(barred('a', foreign, ['a']), false);
  for (const id of ['b', 'c', 'd']) assert.equal(barred(id, foreign, []), false, id);
});

test('nothing starts before every chosen dataset was looked at', () => {
  assert.deepEqual(unchecked(['b', 'c', 'd'], foreign, []), ['c', 'd']);
  assert.deepEqual(unchecked(['b', 'c', 'd'], foreign, ['c', 'd']), []);
});

test('those that cannot be picked come last and nothing else moves', () => {
  assert.deepEqual(lastOnes(list, foreign, []).map(d => d.id), ['b', 'c', 'd', 'a']);
  assert.deepEqual(lastOnes(list, foreign, ['a']).map(d => d.id), ['a', 'b', 'c', 'd']);
});

test('the reason names the fields, a few of them when there are many', () => {
  assert.equal(foreignText(['status', 'cost_ms']), '2 个字段不是中文名：status、cost_ms');
  assert.equal(foreignText(['a', 'b', 'c', 'd']), '4 个字段不是中文名：a、b、c 等');
});

test('a question that is clicked is added to what was written, once', () => {
  assert.equal(addWish('', '每天的预订次数'), '每天的预订次数');
  assert.equal(addWish('哪些会议室最忙。', '每天的预订次数'), '哪些会议室最忙，每天的预订次数');
  assert.equal(addWish('每天的预订次数', '每天的预订次数'), '每天的预订次数');
});
