import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import Markdown from '../src/components/Markdown.tsx';
import { isRateColumn, isSummary, percentOf, plainText, rehypeColumns, splitStatuses, statusOf } from '../src/utils/answerDecor.ts';

test('assessment states map to badges, longest word first', () => {
  assert.equal(statusOf('已达标').tone, 'met');
  assert.equal(statusOf(' 进行中·暂未达标 ').tone, 'running-unmet');
  assert.equal(statusOf('平台无数据').tone, 'offline');
  assert.equal(statusOf('✅ 已达标').tone, 'met');
  assert.equal(statusOf('达标率'), null);
  assert.equal(statusOf('查询无数据时'), null);
  const parts = splitStatuses('进行中·暂未达标（已到2期）');
  assert.equal(parts[0].status, '进行中·暂未达标');
  assert.equal(parts[1], '（已到2期）');
  assert.deepEqual(splitStatuses('咪咕视频'), ['咪咕视频']);
  assert.equal(splitStatuses('平台无数据')[0].tone, 'offline');
});

test('completion rates and summary quotes', () => {
  assert.equal(percentOf('102.2%'), 102.2);
  assert.equal(percentOf(' 85 % '), 85);
  assert.equal(percentOf('2151万户'), null);
  assert.ok(isRateColumn('完成率'));
  assert.ok(!isRateColumn('占比'));
  assert.ok(isSummary('📌 结论 本月达标 5 项'));
  assert.ok(isSummary('结论：'));
  assert.ok(!isSummary('注：数据截至 202611'));
  assert.equal(plainText(['完成', '率']), '完成率');
  assert.equal(plainText([{}]), null);
});

test('body cells carry their column header', () => {
  const cell = (text) => ({ type: 'element', tagName: 'td', properties: {}, children: [{ type: 'text', value: text }] });
  const th = (text) => ({ type: 'element', tagName: 'th', properties: {}, children: [{ type: 'text', value: text }] });
  const row = { type: 'element', tagName: 'tr', children: [cell('付费活跃'), cell('102.2%')] };
  const tree = { type: 'root', children: [{ type: 'element', tagName: 'table', children: [
    { type: 'element', tagName: 'thead', children: [{ type: 'element', tagName: 'tr', children: [th('口径'), th('完成率')] }] },
    { type: 'element', tagName: 'tbody', children: [row] },
  ] }] };
  rehypeColumns()(tree);
  assert.equal(row.children[1].properties.dataCol, '完成率');
  assert.equal(row.children[0].properties.dataCol, '口径');
});

// 2026-12-19: a cited number carries a superscript link, and a cell holding it lost its bar and badge.
test('a cited rate keeps its bar and a cited state its badge', () => {
  const text = '| 考核项 | 完成率 | 状态 |\n|---|---|---|\n| 播放时长 | 228.8%[²](cite://2/0) | 已达标 |\n\n**进行中·暂达标**[²](cite://2/1)';
  const html = renderToStaticMarkup(React.createElement(Markdown, { children: text, onCite: () => {} })).split('</style>')[1];
  assert.match(html, /claw-rate-ok/);
  assert.match(html, /claw-rate-text">228\.8%<sup class="da-cite">/);
  assert.match(html, /claw-status-met/);
  assert.match(html, /进行中·暂达标<\/span><sup class="da-cite">/);
});

test('selecting one citation does not highlight another number from the same report', () => {
  const text = '本期 902.75 万[¹](cite://1/0)户，上期 1012.35 万[¹](cite://1/1)户';
  const render = activeCitation => renderToStaticMarkup(React.createElement(Markdown, {
    children: text, onCite: () => {}, activeCitation,
  })).split('</style>')[1];
  assert.deepEqual([...render(0).matchAll(/aria-pressed="(true|false)"/g)].map(m => m[1]), ['true', 'false']);
  assert.deepEqual([...render(1).matchAll(/aria-pressed="(true|false)"/g)].map(m => m[1]), ['false', 'true']);
  assert.doesNotMatch(render(undefined), /aria-pressed="true"/);
});

// 2026-12-23: users copied 1224 cited by source 2 and pasted 12242.
test('a citation mark is not part of the text a user copies', () => {
  const text = '付费用户 1224[²](cite://2/0) 户，另有 87[?](cite://u/1) 户\n\n| 指标 | 数值 |\n|---|---|\n| 活跃 | 1224[²](cite://2/2) |';
  for (const onCite of [() => {}, undefined]) {
    const html = renderToStaticMarkup(React.createElement(Markdown, { children: text, onCite })).split('</style>')[1];
    const copied = html.replace(/<[^>]*>/g, '');
    assert.match(copied, /付费用户 1224 户，另有 87 户/);
    assert.doesNotMatch(copied, /12242|87\?/);
    assert.equal(html.match(/data-mark="2"/g).length, 2);
    assert.equal(html.match(/data-mark="\?"/g).length, 1);
    assert.match(html, /aria-label="来源 2，点击查看"/);
  }
});
