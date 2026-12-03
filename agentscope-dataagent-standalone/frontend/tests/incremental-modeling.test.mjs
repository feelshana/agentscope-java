import test from 'node:test';
import assert from 'node:assert/strict';
import { hasIncrementalModelingResult, latestCheckedAutoModeling } from '../src/components/modeling/incrementalModeling.ts';

const startedAt = Date.parse('2026-12-03T07:12:00Z');
const auto = { role: 'USER', content: '请加载官方 Wren 技能，按官方 Auto-pilot 完善模型。', timestampMs: startedAt };
const call = { role: 'TOOL', toolName: 'wren_cli', toolCallId: 'validate', toolInput: '{"arguments":["context","validate","--strict"]}' };
const result = { role: 'TOOL', toolName: 'wren_cli', toolCallId: 'validate', toolResult: 'Wren 官方 CLI\n退出码：0\n通过' };
const answer = { role: 'ASSISTANT', content: '建模已完成。' };
const dataset = { id: 'customers', createdAt: '2026-12-03T07:11:00Z' };

test('accepts a checked auto turn without having to write a draft file', () => {
  const checkedAt = latestCheckedAutoModeling([auto, call, result, answer]);
  assert.equal(checkedAt, startedAt);
  assert.equal(hasIncrementalModelingResult([dataset], [], checkedAt), true);
  assert.equal(hasIncrementalModelingResult([dataset, { id: 'products', createdAt: '2026-12-03T07:13:00Z' }], [], checkedAt), false);
  assert.equal(hasIncrementalModelingResult([], [], checkedAt), false);
});

test('does not treat a reply, another command, or an unsuccessful automatic check as completion', () => {
  assert.equal(latestCheckedAutoModeling([auto, answer]), null);
  assert.equal(latestCheckedAutoModeling([auto, call, result]), null);
  assert.equal(latestCheckedAutoModeling([auto, call, { ...result, toolResult: '退出码：1\n失败' }, answer]), null);
  assert.equal(latestCheckedAutoModeling([auto, call, { ...result, toolCallId: 'another-call' }, answer]), null);
  assert.equal(latestCheckedAutoModeling([auto, { ...auto, content: '校验一下模型' }, call, result, answer]), null);
  assert.equal(latestCheckedAutoModeling([auto, call, result, answer, auto, call]), null);
});

test('an added model written by auto is reviewable before the full publish-chain check', () => {
  const model = { path: 'models/customers/metadata.yml', kind: 'ADDED', sources: ['auto'], lastChangedAt: '2026-12-03T07:12:01Z' };
  assert.equal(hasIncrementalModelingResult([dataset], [model], null), true);
  assert.equal(hasIncrementalModelingResult([dataset], [{ ...model, sources: ['platform'] }], null), false);
  assert.equal(hasIncrementalModelingResult([dataset], [{ ...model, kind: 'MODIFIED' }], null), false);
});
