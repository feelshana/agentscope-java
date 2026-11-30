import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { groupTraceNodes, summarizeTrace } from '../src/utils/chatTrace.ts';
import { scopedStarterQuestions } from '../src/utils/chatProvenance.ts';
import TaskTrace from '../src/components/TaskTrace.tsx';
import ToolCallBlock, { ToolRetryGroup } from '../src/components/ToolCallBlock.tsx';

const okResult = JSON.stringify({ rows: [{ total: 42 }], columns: ['total'] });
const errResult = 'error: empty result from caliber view';

test('groupTraceNodes collapses consecutive same-tool failures and marks recovered retries', () => {
  const nodes = [
    { kind: 'text', id: 'n0', text: '我先查一下口径指标。' },
    { kind: 'tool', id: 't1', tool: { id: 't1', name: 'wren_query_cube', result: errResult } },
    { kind: 'tool', id: 't2', tool: { id: 't2', name: 'wren_query_cube', result: errResult } },
    { kind: 'tool', id: 't3', tool: { id: 't3', name: 'wren_query_cube', result: okResult } },
  ];

  const grouped = groupTraceNodes(nodes, { turnFinished: true, turnFailed: false });
  assert.equal(grouped.length, 3);
  assert.equal(grouped[0].kind, 'text');
  assert.equal(grouped[1].kind, 'retry_group');
  assert.equal(grouped[1].tools.length, 2);
  assert.equal(grouped[1].recovered, true);
  assert.equal(grouped[2].kind, 'tool');
  assert.equal(grouped[2].recovered, false);

  const summary = summarizeTrace(nodes, { turnFinished: true, turnFailed: false });
  assert.deepEqual(summary, { stepCount: 3, recoveredRetryCount: 2, unrecoveredErrorCount: 0 });
});

test('groupTraceNodes keeps unrecovered consecutive failures distinct from recovered retries', () => {
  const nodes = [
    { kind: 'tool', id: 't1', tool: { id: 't1', name: 'wren_query_cube', result: errResult } },
    { kind: 'tool', id: 't2', tool: { id: 't2', name: 'wren_query_cube', result: errResult } },
    { kind: 'tool', id: 't3', tool: { id: 't3', name: 'wren_query_cube', result: errResult } },
    { kind: 'text', id: 'n1', text: '我改用语义层核对一次。' },
    { kind: 'tool', id: 't4', tool: { id: 't4', name: 'wren_run_sql', result: errResult } },
  ];

  const grouped = groupTraceNodes(nodes, { turnFinished: true, turnFailed: false });
  assert.equal(grouped.length, 3);
  assert.equal(grouped[0].kind, 'retry_group');
  assert.equal(grouped[0].tools.length, 3);
  assert.equal(grouped[0].recovered, false);
  assert.equal(grouped[1].kind, 'text');
  assert.equal(grouped[2].kind, 'tool');
  assert.equal(grouped[2].recovered, false);

  const summary = summarizeTrace(nodes, { turnFinished: true, turnFailed: false });
  assert.deepEqual(summary, { stepCount: 4, recoveredRetryCount: 0, unrecoveredErrorCount: 4 });
});

test('TaskTrace displays concise step count, duration, and retry status pills', () => {
  const recoveredHtml = renderToStaticMarkup(React.createElement(TaskTrace, {
    running: false, active: true, stepCount: 4, recoveredRetryCount: 2, elapsedMs: 6400,
  }, null));
  assert.match(recoveredHtml, /已完成/);
  assert.match(recoveredHtml, /4 步/);
  assert.match(recoveredHtml, /6秒/);
  assert.match(recoveredHtml, /含 2 次重试/);
  assert.doesNotMatch(recoveredHtml, /未成功/);

  const unrecoveredHtml = renderToStaticMarkup(React.createElement(TaskTrace, {
    running: false, active: true, stepCount: 18, recoveredRetryCount: 4, unrecoveredErrorCount: 10,
  }, null));
  assert.match(unrecoveredHtml, /18 步/);
  assert.match(unrecoveredHtml, /10 步未成功/);
});

test('ToolCallBlock and ToolRetryGroup render muted recovered badges instead of red failures', () => {
  const recoveredSingle = renderToStaticMarkup(React.createElement(ToolCallBlock, {
    finished: true, recovered: true, toolName: 'wren_query_cube', toolCallId: 'c1', result: errResult,
  }));
  assert.match(recoveredSingle, /da-toolcall-status recovered/);
  assert.match(recoveredSingle, /已重试/);
  assert.doesNotMatch(recoveredSingle, /失败/);

  const unrecoveredGroup = renderToStaticMarkup(React.createElement(ToolRetryGroup, {
    toolName: 'wren_query_cube',
    tools: [
      { id: 'c1', name: 'wren_query_cube', result: errResult },
      { id: 'c2', name: 'wren_query_cube', result: errResult },
    ],
    recovered: false,
  }));
  assert.match(unrecoveredGroup, /连续失败 2 次/);
  assert.match(unrecoveredGroup, /aria-expanded="false"/);

  const recoveredGroup = renderToStaticMarkup(React.createElement(ToolRetryGroup, {
    toolName: 'wren_query_cube',
    tools: [
      { id: 'c1', name: 'wren_query_cube', result: errResult },
      { id: 'c2', name: 'wren_query_cube', result: errResult },
    ],
    recovered: true,
  }));
  assert.match(recoveredGroup, /已重试 2 次/);
});

test('scopedStarterQuestions deduplicates identical questions across knowledge bases', () => {
  const res = scopedStarterQuestions({
    allStarters: [
      { groupId: 'g1', groupName: '库A', question: '2026-05-01 至 2026-10-31 每天的净销售额', shared: false },
      { groupId: 'g2', groupName: '库B', question: '2026-05-01 至 2026-10-31 每天的净销售额', shared: false },
      { groupId: 'g3', groupName: '库C', question: '2025-01-01 至 2025-09-28 每天的订单数量', shared: false },
    ],
    groupId: null,
  });
  assert.equal(res.locked, false);
  assert.equal(res.items.length, 2);
  assert.equal(res.items[0].groupName, '库A');
  assert.equal(res.items[1].groupName, '库C');
});
