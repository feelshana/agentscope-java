import test from 'node:test';
import assert from 'node:assert/strict';
import { DashboardQueryQueue, previewSummary, dashboardPrompt, dashboardUserText, retryDashboardRequest, wholeDashboardRetry, dashboardScopeError, canAutomaticallyRepair } from '../src/components/dashboardRuntime.ts';
import { dashboardBridgeMessage } from '../src/components/dashboardState.ts';

const flush = () => new Promise(resolve => setImmediate(resolve));
const report = change => ({ revision: 'r1', initialized: true, settled: true, queries: { active: 0, queued: 0, succeeded: 8, failed: 0, total: 8 }, panels: [], issues: [], ...change });

test('eight simultaneous chart queries all finish in FIFO order with at most six active', async () => {
  const states = [], started = [], release = [];
  const queue = new DashboardQueryQueue(value => states.push(value));
  const jobs = Array.from({ length: 8 }, (_, index) => queue.enqueue(() => { started.push(index); return new Promise(resolve => { release[index] = resolve; }); }));
  await flush();
  assert.deepEqual(started, [0, 1, 2, 3, 4, 5]);
  assert.equal(states.at(-1).queued, 2);
  release[0](0); release[1](1); await flush();
  assert.deepEqual(started, [0, 1, 2, 3, 4, 5, 6, 7]);
  for (let i = 2; i < 8; i++) release[i](i);
  assert.deepEqual(await Promise.all(jobs), [0, 1, 2, 3, 4, 5, 6, 7]);
  await flush();
  assert.equal(states.at(-1).succeeded, 8);
  assert.equal(states.at(-1).active, 0);
  assert.ok(states.every(value => value.active <= 6));
});

test('a failing chart releases capacity; closing discards queued work and stops callbacks', async () => {
  const states = [], started = [];
  const queue = new DashboardQueryQueue(value => states.push(value), 1);
  let release;
  const first = queue.enqueue(() => new Promise(resolve => { release = resolve; }));
  const discarded = queue.enqueue(() => { started.push('discarded'); return Promise.resolve(); }).catch(error => error.name);
  await flush(); queue.close(); const count = states.length;
  release(1); await first; await flush();
  assert.equal(await discarded, 'AbortError'); assert.deepEqual(started, []); assert.equal(states.length, count);
  await assert.rejects(queue.enqueue(() => Promise.resolve()), { name: 'AbortError' });
  const failing = new DashboardQueryQueue(() => {}, 1, 2);
  const bad = failing.enqueue(() => Promise.reject(new Error('bad SQL')));
  const good = failing.enqueue(() => Promise.resolve(2));
  await assert.rejects(bad, /bad SQL/); assert.equal(await good, 2);
  await assert.rejects(failing.enqueue(() => Promise.resolve(3)), /次数超过/);
});

test('runtime reports never equate successful queries with correct charts', () => {
  assert.match(previewSummary(report()), /图表显示待核对/);
  assert.match(previewSummary(report({ issues: [{ kind: 'query', message: '查询失败' }] })), /需要调整/);
  assert.match(previewSummary(report({ queries: { active: 6, queued: 2 } })), /排队 2/);
  assert.match(previewSummary(report({ panels: [{ id: 'a', title: '销售', state: 'ready' }, { id: 'b', title: '订单', state: 'empty' }] })), /2\/2.*1 项暂无数据/);
});

test('diagnostics are bounded, target-specific and hidden only when the suffix is valid JSON', () => {
  const data = report({ panels: Array.from({ length: 40 }, (_, i) => ({ id: 'p' + i, title: '销售'.repeat(60), state: 'error' })), issues: Array.from({ length: 12 }, (_, i) => ({ kind: 'query', panelId: 'p' + i, message: '错误'.repeat(150), sql: 'SELECT '.repeat(1000) })) });
  const prompt = dashboardPrompt('把图改成柱状图', data, { id: 'p2', title: '销售趋势' });
  assert.equal(dashboardUserText(prompt), '把图改成柱状图');
  const payload = JSON.parse(prompt.split('[DataAgent看板诊断v1]\n')[1]);
  assert.equal(payload.target.id, 'p2'); assert.equal(payload.issues.length, 1); assert.equal(payload.issues[0].panelId, 'p2');
  assert.ok(dashboardPrompt('x'.repeat(12000), data).length < 16000);
  const raw = '保留这个标记\n\n[DataAgent看板诊断v1]\n用户手写的说明';
  assert.equal(dashboardUserText(raw), raw);
});

test('automatic repair excludes unsettled, transient and permission failures', () => {
  assert.equal(canAutomaticallyRepair(report({ issues: [{ kind: 'runtime', message: 'Cannot set properties of null' }] })), true);
  assert.equal(canAutomaticallyRepair(report({ settled: false, issues: [{ kind: 'runtime', message: 'bad render' }] })), false);
  for (const message of ['需要知识库权限', '查询超时', '模型服务503', '网络失败', '查询次数超过120次']) assert.equal(canAutomaticallyRepair(report({ issues: [{ kind: 'query', message }] })), false);
});

test('panel diagnostics and targets cannot cross frames, channels or identifier bounds', () => {
  const source = {}, data = { kind: 'panel-state', channel: 'c', panelId: 'sales', title: '销售', state: 'error', error: '无效SQL' };
  assert.equal(dashboardBridgeMessage({ source, data }, source, 'c').panelId, 'sales');
  for (const change of [{ panelId: '../secret' }, { title: 'x'.repeat(121) }, { state: 'fake-ok' }]) assert.equal(dashboardBridgeMessage({ source, data: { ...data, ...change } }, source, 'c'), null);
  assert.equal(dashboardBridgeMessage({ source: {}, data }, source, 'c'), null);
  assert.equal(dashboardBridgeMessage({ source, data }, source, 'stale'), null);
  assert.equal(dashboardBridgeMessage({ source, data: { ...data, kind: 'panel-select' } }, source, 'c').kind, 'panel-select');
});

import { compareDashboards } from '../src/components/dashboardComparison.ts';
test('publish comparison reads literal headings and panel names without evaluating the page', () => {
  const old = "<h1>总览</h1><script>throw Error();dataagent.registerPanels([{id:'a',title:'销售'}, {id:'b',title:'会员'}])</script>";
  const next = '<title>考核</title><script>dataagent.panel({id:"c", title:"订单", render(){}});dataagent.panel({title:"收入",id:"a"})</script>';
  const result = compareDashboards(old, next);
  assert.equal(result.old.title, '总览'); assert.equal(result.current.title, '考核');
  assert.deepEqual(result.removed, ['会员']); assert.deepEqual(result.added, ['订单']); assert.deepEqual(result.renamed, ['销售 → 收入']);
  assert.equal(compareDashboards(old, 'dataagent.registerPanels(list)').current.panels.size, 0);
});
test('repair includes distinct failures after panel twelve, original SQL and the reset flag', () => {
  const data = report({panels: Array.from({length:15}, (_, i) => ({id:'p'+i, title:'图', state:i===14?'error':'ready'})),
    issues:[{kind:'panel',panelId:'p1',message:'error'}, {kind:'query',panelId:'p1',message:'error',sql:'select a'}, {kind:'query',panelId:'p14',message:'error',sql:'select b'}]});
  const prompt = dashboardPrompt('修复', data, null, true);
  const payload = JSON.parse(prompt.split('[DataAgent看板诊断v1]\n')[1]);
  assert.deepEqual(payload.issues.map(i=>i.sql), ['select a','select b']);
  assert.equal(payload.resetContext, true); assert.equal(dashboardUserText(prompt), '修复');
});

test('a restore marker is hidden even before the preview sends its first report', () => {
  const prompt = dashboardPrompt('只改标题', null, null, true);
  assert.match(prompt, /"resetContext":true/);
  assert.equal(dashboardUserText(prompt), '只改标题');
});

test('selected panel retry retains scope, discards stale diagnostics and ignores unrelated automatic repairs', () => {
  const panel = { id: 'province', title: '省份活跃' };
  const next = report({ panels: [{ ...panel, state: 'ready' }], issues: [{ panelId: 'other', kind: 'panel', message: '其他图表错误' }] });
  const task = { panelId: panel.id, message: dashboardPrompt('改成折线', report({ revision: 'old' }), panel) };
  assert.deepEqual(retryDashboardRequest(task, next), { text: '改成折线', target: panel });
  assert.equal(retryDashboardRequest(task).target.id, panel.id);
  assert.equal(canAutomaticallyRepair(next, panel.id), false);
  next.issues.push({ kind: 'panel', panelId: panel.id, message: '筛选器出错' });
  assert.equal(canAutomaticallyRepair(next, panel.id), true);
  assert.doesNotMatch(dashboardPrompt('修复', next, panel), /其他图表错误/);
});

test('inspection retry retains the explicit flag and refuses an absent or ambiguous target', () => {
  const target = { id: 'a', title: '省份活跃' };
  const next = report({ panels: [{ ...target, state: 'ready' }] });
  const text = '只读检查，请说明筛选条件';
  const message = dashboardPrompt(text, next, target);
  const inspected = { message, panelId: 'a', readOnly: true };
  assert.deepEqual(retryDashboardRequest(inspected, next), { text, target, readOnly: true });
  assert.deepEqual(retryDashboardRequest({ message, readOnly: true }, next), { text, target, readOnly: true });
  assert.equal(retryDashboardRequest({ message: text, readOnly: true }, next), null);
  assert.equal(retryDashboardRequest({ ...inspected, panelId: 'b' }, next), null);
  assert.equal(retryDashboardRequest({ ...inspected, message: message.slice(0, -1) }, next), null);
  assert.deepEqual(retryDashboardRequest({ message, panelId: 'a' }, next), { text, target });
  assert.deepEqual(retryDashboardRequest({ message: text, readOnly: false }, next), { text, target: null });
});

test('retry uses the original intent after failed automatic repair and restores legacy targets', () => {
  const target = { id: 'a', title: '活跃用户' };
  const original = dashboardPrompt('增加省份筛选', report(), target);
  const next = report({ panels: [{ ...target, state: 'ready' }] });
  const task = { message: '【自动修复一次】修复错误', panelId: 'a', retryMessage: original };
  assert.deepEqual(retryDashboardRequest(task, next), { text: '增加省份筛选', target });
  assert.deepEqual(retryDashboardRequest({ message: original }, next), { text: '增加省份筛选', target });
  assert.deepEqual(retryDashboardRequest({ message: dashboardPrompt('整页', next, null) }), { text: '整页', target: null });
  assert.equal(retryDashboardRequest({ ...task, panelId: 'b' }), null);
  assert.equal(retryDashboardRequest({ message: original.slice(0, -1) }), null);
  assert.equal(retryDashboardRequest({ message: dashboardPrompt('修改', next, { id: '../other' }) }), null);
  assert.equal(retryDashboardRequest({ message: dashboardPrompt('修改', next, {}) }), null);
});

test('old selections cannot silently become whole-page edits and manual repair must target a failure', () => {
  const selected = { id: 'a', title: '活跃用户', revision: 'r1' };
  const next = report({ issues: [{ kind: 'panel', panelId: 'b', message: '失败' }] });
  assert.match(dashboardScopeError('r2', selected), /草稿已变化/);
  assert.match(dashboardScopeError('r2', null, next), /草稿已变化/);
  assert.match(dashboardScopeError('r1', selected, next), /未报告错误/);
  assert.equal(dashboardScopeError('r1', selected), null);
  assert.equal(dashboardScopeError('r1', null, next), null);
  next.panels.push({ id: 'a', state: 'error' });
  assert.equal(dashboardScopeError('r1', selected, next), null);
});

test('a confirmed board edit keeps the original request and panel identity without carrying old scope or diagnostics', () => {
  const target = { id: 'ua_province', title: '省份活跃分布' };
  const text = '能不能把省份作为筛选维度，展示的仍然是每天的趋势折线图？这样我能方便的了解每个省份的趋势。';
  const past = report({ issues: [{ kind: 'query', panelId: target.id, message: '旧错误' }] });
  const task = { status: 'FAILED', panelScopeBlocked: true, autoAttempt: 0, panelId: target.id,
    baseRevision: 'r1', resultRevision: 'r1', message: dashboardPrompt(text, past, target) };
  const retry = retryDashboardRequest(task);
  const prompt = wholeDashboardRetry(task, retry, 'r1', { ...target, revision: 'r1' });
  assert.ok(prompt.endsWith(text));
  assert.match(prompt, /省份活跃分布.*ua_province.*保留其他面板.*统计口径/);
  assert.doesNotMatch(prompt, /DataAgent看板诊断|旧错误/);
  assert.equal(wholeDashboardRetry(task, retry, 'r1', null), prompt);
  const next = report({ panels: [{ ...target, state: 'ready' }, { id: 'other', title: '其他', state: 'ready' }] });
  const message = dashboardPrompt(prompt, next, null);
  const payload = JSON.parse(message.split('[DataAgent看板诊断v1]\n')[1]);
  assert.equal(payload.target, null);
  assert.equal(payload.panels.length, 2);
  assert.deepEqual(retryDashboardRequest({ message }), { text: prompt, target: null });
  assert.deepEqual(retry, { text, target });
});

test('a board retry is unavailable on unrelated failures, automatic repairs, inspections, ambiguous targets or changed drafts', () => {
  const target = { id: 'sales', title: '销售' };
  const task = { status: 'FAILED', panelScopeBlocked: true, autoAttempt: 0, panelId: target.id,
    baseRevision: 'r1', resultRevision: 'r1', message: dashboardPrompt('调整图例', report(), target) };
  const request = (changes, revision = 'r1', selected = null) => {
    const next = { ...task, ...changes };
    return wholeDashboardRetry(next, retryDashboardRequest(next), revision, selected);
  };
  for (const changes of [{ panelScopeBlocked: false }, { panelScopeBlocked: undefined, error: '涉及共享代码' },
    { readOnly: true }, { autoAttempt: 1 }, { status: 'SUCCEEDED' }, { status: 'CANCELLED' }, { status: 'CHECK_FAILED' },
    { panelId: null }, { panelId: 'other' }, { message: task.message.slice(0, -1) }, { message: '' },
    { resultRevision: null }, { resultRevision: 'r2' }, { baseRevision: 'r0' }]) assert.equal(request(changes), null);
  assert.equal(request({}, 'r2'), null);
  assert.equal(request({}, 'r1', { ...target, revision: 'r0' }), null);
  assert.equal(request({}, 'r1', { id: 'other', revision: 'r1' }), null);
});
