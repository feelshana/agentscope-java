import test from 'node:test';
import assert from 'node:assert/strict';
import { measureLabel, replay, scoped, starterQuestions, unscoped } from '../src/utils/dataeaseAssist.ts';

test('measure names read the way people say them', () => {
  assert.equal(measureLabel('记录数*'), '记录数');
  assert.equal(measureLabel('操作人_copy'), '操作人数');
  assert.equal(measureLabel('销售额'), '销售额');
});

test('starter questions come from the date field and a real category', () => {
  const qs = starterQuestions([{ name: '分析云页面点击实时', dimensions: ['操作时间', '应用ID', '模块名称', '页面URL'], measures: ['操作人_copy', '记录数*'], dateFields: ['操作时间'] }]);
  assert.deepEqual(qs, ['直接生成一版看板', '每天的操作人数走势', '各模块名称的操作人数排行']);
  const two = starterQuestions([
    { name: 'A', dimensions: ['日期', '省份'], measures: ['销售额'], dateFields: ['日期'] },
    { name: 'B', dimensions: ['渠道'], measures: ['记录数*'], dateFields: [] },
  ]);
  assert.equal(two.length, 5);
  assert.ok(two.includes('A：每天的销售额走势'));
  assert.ok(!two.some(q => q.startsWith('B：每天')), 'no trend without a date field');
});

test('a picked chart scopes the message and shows back without the prefix', () => {
  const sent = scoped('换成折线图', '每日访问次数');
  assert.deepEqual(unscoped(sent), { text: '换成折线图', chart: '每日访问次数' });
  assert.equal(scoped('改标题'), '改标题');
});

test('stored turns replay as user words, steps and the final reply', () => {
  const lines = replay([
    { role: 'USER', content: '做个看板', toolName: null },
    { role: 'ASSISTANT', content: '我先看字段', toolName: null },
    { role: 'TOOL', content: null, toolName: 'de_save_dashboard' },
    { role: 'ASSISTANT', content: '已生成', toolName: null },
  ], { de_save_dashboard: '保存仪表盘' });
  assert.deepEqual(lines.map(l => l.role), ['user', 'assistant', 'tool', 'assistant']);
  assert.equal(lines[3].text, '已生成');
});
