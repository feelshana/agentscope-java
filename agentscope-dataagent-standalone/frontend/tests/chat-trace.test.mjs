import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { groupTraceNodes, summarizeTrace } from '../src/utils/chatTrace.ts';
import { uniqueStarterQuestions } from '../src/utils/chatProvenance.ts';
import TaskTrace from '../src/components/TaskTrace.tsx';
import ToolCallBlock, { ToolErrorGroup } from '../src/components/ToolCallBlock.tsx';

const okResult = JSON.stringify({ rows: [{ total: 42 }], columns: ['total'] });
const errResult = 'error: empty result from caliber view';
const call = (id, result, extra = {}) => ({
  kind: 'tool', id, tool: { id, name: 'query_cube', result, ...extra },
});
const header = props => renderToStaticMarkup(React.createElement(TaskTrace, {
  running: false, active: true, ...props,
}, null));

test('a later successful query for another table cannot erase earlier errors', () => {
  const grouped = groupTraceNodes([
    { kind: 'text', id: 'n', text: '先查看表说明。' },
    call('a', errResult, { name: 'open_table', input: '{"table":"video"}' }),
    call('b', okResult, { name: 'open_table', input: '{"table":"music"}' }),
    call('c', undefined),
    call('d', '{"isError":true}'),
  ]);
  assert.deepEqual(summarizeTrace(grouped), { stepCount: 4, errorCount: 2 });
  assert.equal(grouped[1].failed, true);
  assert.equal(grouped[2].failed, false);
  assert.equal(grouped[3].failed, false);
  assert.equal(grouped[4].failed, true);
  const html = header(summarizeTrace(grouped));
  assert.match(html, /本轮已结束/);
  assert.match(html, /2 次调用报错/);
  assert.doesNotMatch(html, /重试|恢复|执行失败|部分完成|已完成/);
});

test('group only adjacent errors with the same tool and parent, preserving their details', () => {
  const grouped = groupTraceNodes([
    call('a', errResult),
    call('b', errResult),
    call('c', errResult),
    call('d', errResult, { parentCallId: 'other' }),
    { kind: 'text', id: 'n', text: '核对其他数据。' },
    call('e', errResult, { name: 'wren_call_tool', input: '{"tool_name":"run_sql"}' }),
    call('f', errResult, { name: 'wren_call_tool', input: '{"tool_name":"get_context"}' }),
  ]);
  assert.deepEqual(grouped.map(item => item.kind), ['error_group', 'tool', 'text', 'tool', 'tool']);
  assert.deepEqual(grouped[0].tools.map(tool => tool.id), ['a', 'b', 'c']);
  assert.deepEqual(summarizeTrace(grouped), { stepCount: 6, errorCount: 6 });
  const html = renderToStaticMarkup(React.createElement(ToolErrorGroup, grouped[0]));
  assert.match(html, /3 次调用报错/);
  assert.match(html, /aria-expanded="false"/);
  assert.doesNotMatch(html, /重试|恢复/);
});

test('a confirmed stop is visible even with a collapsed trace and an unknown limit', () => {
  const nodes = Array.from({ length: 37 }, (_, i) => call(String(i), i < 10 ? errResult : okResult));
  const html = header({ ...summarizeTrace(groupTraceNodes(nodes)), iterationLimit: 20, elapsedMs: 140651 });
  assert.match(html, /部分完成/);
  assert.match(html, /37 步/);
  assert.match(html, /2分21秒/);
  assert.match(html, /10 次调用报错/);
  assert.match(html, /已达本轮执行上限（20 轮）/);
  assert.match(html, /可继续追问/);
  assert.doesNotMatch(html, /重试|恢复|已完成|da-trace-body/);
  const unknown = header({ iterationLimit: 0 });
  assert.match(unknown, /已达本轮执行上限。/);
  assert.doesNotMatch(unknown, /0 轮/);
  assert.match(header({ iterationLimit: 35 }), /（35 轮）/);
});

test('never infer a stop from step count and preserve interrupted, failed or streaming states', () => {
  assert.match(header({ stepCount: 20 }), /已完成/);
  assert.match(header({ stepCount: 50, iterationLimit: null }), /已完成/);
  for (const [props, expected] of [
    [{ interrupted: true }, /已中断/],
    [{ hasError: true }, /执行失败/],
    [{ running: true }, /执行中/],
  ]) {
    const html = header({ iterationLimit: 20, ...props });
    assert.match(html, expected);
    assert.doesNotMatch(html, /部分完成|执行上限/);
  }
});

test('a single failed tool is labelled as failed without claiming a retry', () => {
  const html = renderToStaticMarkup(React.createElement(ToolCallBlock, {
    finished: true, toolName: 'query_cube', toolCallId: 'c1', result: errResult,
  }));
  assert.match(html, /da-toolcall-status failed/);
  assert.match(html, /失败/);
  assert.doesNotMatch(html, /重试|恢复/);
});

test('starter questions keep their source knowledge bases and deduplicate identical questions', () => {
  const starters = uniqueStarterQuestions([
    { groupId: 'g1', groupName: '库A', question: '2026-05-01 至 2026-10-31 每天的净销售额', shared: false },
    { groupId: 'g2', groupName: '库B', question: '2026-05-01 至 2026-10-31 每天的净销售额', shared: false },
    { groupId: 'g3', groupName: '库C', question: '2025-01-01 至 2025-09-28 每天的订单数量', shared: false },
  ]);
  assert.deepEqual(starters.map(({ groupId, groupName }) => [groupId, groupName]), [
    ['g1', '库A'],
    ['g3', '库C'],
  ]);
});
