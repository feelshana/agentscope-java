import test from 'node:test';
import assert from 'node:assert/strict';
import { dashboardInspectionComplete, generationActive, generationMessages } from '../src/components/dashboardRuntime.ts';
import { dashboardMessages } from '../src/components/dashboardState.ts';

const task = change => ({ id: 'r1', status: 'RUNNING', message: '生成概览', answer: '正在生成', startedAt: '2026-11-17T10:00:00Z', ...change });
test('only a completed inspection on the displayed, unchanged revision shows the read-only confirmation', () => {
  const inspected = task({ status: 'SUCCEEDED', readOnly: true, baseRevision: 'v2', resultRevision: 'v2', checkpointRevision: 'v1' });
  assert.equal(dashboardInspectionComplete(inspected, 'v2'), true);
  assert.equal(dashboardInspectionComplete(inspected, 'v3'), false);
  assert.equal(dashboardInspectionComplete({ ...inspected, baseRevision: 'v1' }, 'v2'), false);
  assert.equal(dashboardInspectionComplete({ ...inspected, readOnly: undefined }, 'v2'), false);
  for (const status of ['RUNNING', 'FAILED', 'INTERRUPTED', 'CANCELLED']) {
    assert.equal(dashboardInspectionComplete({ ...inspected, status }, 'v2'), false);
  }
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
