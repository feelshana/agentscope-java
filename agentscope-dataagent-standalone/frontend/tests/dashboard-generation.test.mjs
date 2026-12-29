import test from 'node:test';
import assert from 'node:assert/strict';
import { startDashboardGeneration } from '../src/api/dashboards.ts';
import { dashboardUnchangedLabel, generationActive, generationMessages } from '../src/components/dashboardRuntime.ts';
import { dashboardMessages } from '../src/components/dashboardState.ts';

const task = change => ({ id: 'r1', status: 'RUNNING', message: '生成概览', answer: '正在生成', startedAt: '2026-11-17T10:00:00Z', ...change });
test('generation requests only set readOnly when explicitly selected, even for identical messages', async t => {
  const calls = [];
  const fetch = async (_, init) => { calls.push(JSON.parse(init.body)); return Response.json({}); };
  for (const [name, value] of [['fetch', fetch], ['sessionStorage', { getItem: () => null }], ['window', { location: new URL('https://example.invalid/') }]]) {
    const previous = Object.getOwnPropertyDescriptor(globalThis, name);
    t.after(() => { if (previous) Object.defineProperty(globalThis, name, previous); else delete globalThis[name]; });
    Object.defineProperty(globalThis, name, { configurable: true, value });
  }
  const payload = { requestId: 'request', revision: 'v1', panelId: 'province', message: '只读检查选中的面板' };
  for (const flag of [undefined, false, true]) {
    await startDashboardGeneration('board', payload.requestId, payload.revision, payload.message, undefined, payload.panelId, flag);
  }
  assert.deepEqual(calls, [payload, payload, { ...payload, readOnly: true }]);
});

test('unchanged drafts identify inspections and ordinary replies only on successful matching revisions', () => {
  const inspected = task({ status: 'SUCCEEDED', readOnly: true, baseRevision: 'v2', resultRevision: 'v2', checkpointRevision: 'v1' });
  assert.equal(dashboardUnchangedLabel(inspected, 'v2'), '检查完成，草稿未变化');
  assert.equal(dashboardUnchangedLabel(inspected, 'v3'), null);
  assert.equal(dashboardUnchangedLabel({ ...inspected, baseRevision: 'v1' }, 'v2'), null);
  assert.equal(dashboardUnchangedLabel({ ...inspected, resultRevision: null }, 'v2'), null);
  assert.equal(dashboardUnchangedLabel(null, 'v2'), null);
  for (const readOnly of [false, undefined]) {
    assert.equal(dashboardUnchangedLabel({ ...inspected, readOnly }, 'v2'), '本轮对话已结束，草稿未修改');
  }
  for (const status of ['RUNNING', 'FAILED', 'CHECK_FAILED', 'INTERRUPTED', 'CANCELLED']) {
    assert.equal(dashboardUnchangedLabel({ ...inspected, status }, 'v2'), null);
  }
});
test('clarifications and unchanged replies stay visible, including a claim of saving without an actual change', () => {
  const current = task({ status: 'SUCCEEDED', baseRevision: 'v2', resultRevision: 'v2', checkpointRevision: 'v1', answer: '请确认展示口径' });
  const history = [
    { id: 'u', role: 'user', text: current.message, timestampMs: Date.parse(current.startedAt) },
    { id: 'a', role: 'assistant', text: '请确认展示口径\n\n技术说明\n您需要的省份口径是哪一种？' },
  ];
  for (const readOnly of [true, false]) {
    const restored = generationMessages(history, { ...current, readOnly });
    assert.deepEqual(restored[1], { ...history[1], unchanged: true });
    const live = generationMessages([], { ...current, readOnly, answer: '已保存' });
    assert.equal(live[1].text, '已保存');
    assert.equal(live[1].unchanged, true);
    assert.equal(live[1].unconfirmed, undefined);
  }
  assert.deepEqual(generationMessages(history, { ...current, resultRevision: 'v3' }), history);
  assert.equal(generationMessages([], { ...current, status: 'FAILED' })[1].unchanged, undefined);
});
test('unsuccessful replies remain available but do not present model claims as the actual outcome', () => {
  const saved = task({ answer: '已修改' });
  const history = [
    { id: 'u', role: 'user', text: saved.message, timestampMs: Date.parse(saved.startedAt) },
    { id: 'a', role: 'assistant', text: '已完成修改，完整回复' },
    { id: 'other', role: 'user', text: '另一轮' },
    { id: 'reply', role: 'assistant', text: '另一轮回答' },
  ];
  for (const status of ['FAILED', 'CHECK_FAILED', 'INTERRUPTED', 'CANCELLED']) {
    const failed = { ...saved, status };
    const live = generationMessages([], failed);
    assert.equal(live[1].text, saved.answer);
    assert.equal(live[1].unconfirmed, true);
    const restored = generationMessages(history, failed);
    assert.deepEqual(restored[1], { ...history[1], unconfirmed: true });
    assert.deepEqual(restored.slice(2), history.slice(2));
    const unanswered = [history[0], ...history.slice(2)];
    assert.deepEqual(generationMessages(unanswered, failed), unanswered);
    assert.equal(history[1].unconfirmed, undefined);
  }
  for (const status of ['RUNNING', 'SUCCEEDED']) {
    assert.equal(generationMessages([], { ...saved, status })[1].unconfirmed, undefined);
  }
});
test('restored running task has one user turn and a growing bounded reply', () => {
  const current = task();
  const local = [{ id: 'generation-user-r1', role: 'user', text: current.message }];
  assert.equal(generationMessages(local, current).length, 2);
  assert.equal(generationMessages(local, { ...current, answer: '页面文件已写入' })[1].text, '页面文件已写入');
  assert.equal(generationActive(current), true);
  for (const status of ['SUCCEEDED', 'FAILED', 'CANCELLED', 'INTERRUPTED']) assert.equal(generationActive(task({ status })), false);
});
test('native completed transcript wins; repeating an older question does not remove its answer', () => {
  const recent = [{ id: 'u', role: 'user', text: '生成概览', timestampMs: Date.parse('2026-11-17T10:00:01Z') }, { id: 'a', role: 'assistant', text: '完整的原生回复' }];
  assert.deepEqual(generationMessages(recent, task({ status: 'SUCCEEDED', answer: '较短快照' })), recent);
  const old = recent.map(item => ({ ...item, timestampMs: Date.parse('2026-11-16T10:00:01Z') }));
  assert.equal(generationMessages(old, task()).length, 4);
});
test('compaction context is hidden by reserved identity, not by ordinary user wording', () => {
  const history = [{ id: 'u', role: 'USER', content: '请解释summary是什么意思' }, { id: '__compaction_summary__:generated', role: 'USER', content: 'private summary' }, { id: 'a', role: 'ASSISTANT', content: '它是摘要' }];
  assert.deepEqual(dashboardMessages(history), [{ id: 'u', role: 'user', text: '请解释summary是什么意思' }, { id: 'a', role: 'assistant', text: '它是摘要' }]);
});
