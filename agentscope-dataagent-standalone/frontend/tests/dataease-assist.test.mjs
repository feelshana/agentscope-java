import test from 'node:test';
import assert from 'node:assert/strict';
import { deleteDataEaseConversation } from '../src/api/dataease.ts';
import { replay, selfReportProjectName, unscoped } from '../src/utils/dataeaseAssist.ts';

test('the project name follows the session project, not the one last opened in the page', () => {
  const entries = [['lastProjectIdName', '大数据平台1'], ['mgwh/1/58/projectIdName', '大数据平台组'], ['mgwh/1/58/projectManager', '某人']];
  assert.equal(selfReportProjectName('58', entries), '大数据平台组');
  assert.equal(selfReportProjectName('963', entries), '大数据平台1');
  assert.equal(selfReportProjectName('963', [['lastProjectIdName', '大数据平台组'], ...entries.slice(1)]), '项目 963');
  assert.equal(selfReportProjectName('963', []), '项目 963');
  assert.equal(selfReportProjectName('', entries), '');
});

test('messages from before the outline show without their chart prefix', () => {
  assert.deepEqual(unscoped('【只改图表「每日访问次数」（图表ID 1333635684577185792），其余保持不变】换成折线图'), { text: '换成折线图', chart: '每日访问次数' });
  assert.deepEqual(unscoped('【只改图表「旧对话」，其余保持不变】只看前 5'), { text: '只看前 5', chart: '旧对话' });
  assert.deepEqual(unscoped('改标题'), { text: '改标题', chart: null });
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

test('deleting a listed dashboard calls the delete endpoint once and shows why it was refused', async t => {
  const storage = { getItem: () => null, setItem() {}, removeItem() {} };
  for (const [name, value] of [['fetch', undefined], ['localStorage', storage], ['sessionStorage', storage], ['window', { location: new URL('http://localhost/dataease-dashboards') }]]) {
    const previous = Object.getOwnPropertyDescriptor(globalThis, name);
    t.after(() => { if (previous) Object.defineProperty(globalThis, name, previous); else delete globalThis[name]; });
    Object.defineProperty(globalThis, name, { configurable: true, writable: true, value });
  }
  const calls = [];
  globalThis.fetch = async (url, init) => { calls.push([String(url), init?.method]); return new Response(null, { status: 204 }); };
  await deleteDataEaseConversation('a/b');
  assert.equal(calls.length, 1);
  assert.match(calls[0][0], /api\/dataease\/sessions\/a%2Fb$/);
  assert.equal(calls[0][1], 'DELETE');
  globalThis.fetch = async () => new Response(JSON.stringify({ message: '这个仪表盘建在另一个项目里' }), { status: 409 });
  await assert.rejects(deleteDataEaseConversation('c1'), /另一个项目/);
});
