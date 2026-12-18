import test from 'node:test';
import assert from 'node:assert/strict';
import { parseChecklist, playbookChecklists } from '../src/utils/playbookSteps.ts';

const checklist = (statuses) => `说明\n[PLAYBOOK_STEPS]${JSON.stringify({
  title: '活跃用户变化归因',
  steps: statuses.map((status, i) => ({ step: i + 1, text: `第${i + 1}步`, status, ...(status === 'pending' ? {} : { note: '发现', results: ['q1'] }) })),
})}\n步骤清单：`;

test('the checklist is read from plain, JSON-string and MCP text results', () => {
  const raw = checklist(['done', 'pending']);
  assert.equal(parseChecklist(raw).steps[0].status, 'done');
  assert.equal(parseChecklist(JSON.stringify(raw)).steps[1].status, 'pending');
  assert.equal(parseChecklist(JSON.stringify([{ type: 'text', text: raw }])).title, '活跃用户变化归因');
  assert.equal(parseChecklist('no checklist'), null);
  assert.equal(parseChecklist('[PLAYBOOK_STEPS]{broken'), null);
});

test('the latest result of each playbook is its state; other tools are ignored', () => {
  const lists = playbookChecklists([
    { name: 'open_playbook', result: checklist(['pending', 'pending']) },
    { name: 'query_cube', result: checklist(['done', 'done']) },
    { name: 'playbook_step', result: checklist(['skipped', 'pending']) },
    { name: 'playbook_step', result: checklist(['skipped', 'done']) },
  ]);
  assert.equal(lists.length, 1);
  assert.deepEqual(lists[0].steps.map(s => s.status), ['skipped', 'done']);
});
