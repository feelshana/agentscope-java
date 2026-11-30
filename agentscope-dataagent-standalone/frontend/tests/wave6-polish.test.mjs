import test from 'node:test';
import assert from 'node:assert/strict';
import { engineeringEntryDisplay, engineeringGroupOf } from '../src/components/modeling/EngineeringDirectory.tsx';
import { columnGroupOf } from '../src/components/DatasetReadOnlyTables.tsx';
import { scopedStarterQuestions } from '../src/utils/chatProvenance.ts';

test('F32: engineering files group by directory and show distinguishing path before filename', () => {
  assert.equal(engineeringGroupOf('models/用户/metadata.yml').id, 'models');
  assert.equal(engineeringGroupOf('relationships.yml').id, 'relationships');
  assert.equal(engineeringGroupOf('knowledge/calibers/用户.yml').id, 'knowledge');

  assert.deepEqual(engineeringEntryDisplay('models/用户/metadata.yml'), {
    primary: '用户',
    secondary: 'models/用户/metadata.yml',
  });
  assert.deepEqual(engineeringEntryDisplay('models/订单明细/metadata.yml'), {
    primary: '订单明细',
    secondary: 'models/订单明细/metadata.yml',
  });
  assert.deepEqual(engineeringEntryDisplay('knowledge/calibers/用户.yml'), {
    primary: 'calibers/用户.yml',
    secondary: 'knowledge/calibers/用户.yml',
  });
  assert.deepEqual(engineeringEntryDisplay('views/vip_monthly.sql'), {
    primary: 'vip_monthly.sql',
    secondary: 'views/vip_monthly.sql',
  });
  assert.deepEqual(engineeringEntryDisplay('relationships.yml'), {
    primary: 'relationships.yml',
    secondary: '根目录',
  });
});

test('F33: preview columns classify into time, metric, and dimension groups cleanly', () => {
  assert.equal(columnGroupOf({ name: 'register_date', originalName: 'register_date', sqlType: 'DATE', description: null }), 'time');
  assert.equal(columnGroupOf({ name: 'stat_month', originalName: 'stat_month', sqlType: 'VARCHAR(16)', description: null }), 'time');
  assert.equal(columnGroupOf({ name: 'amount', originalName: 'amount', sqlType: 'DECIMAL(12,2)', description: null }), 'metric');
  assert.equal(columnGroupOf({ name: 'user_id', originalName: 'user_id', sqlType: 'BIGINT', description: null }), 'dimension');
  assert.equal(columnGroupOf({ name: 'province_name', originalName: 'province_name', sqlType: 'VARCHAR(64)', description: null }), 'dimension');
});

test('F35: scoped chat locks starter questions to the selected knowledge base and excludes unrelated KBs', () => {
  const allStarters = [
    { groupId: 'kb-a', groupName: '电商库', question: '上月 GMV 是多少？', shared: false },
    { groupId: 'kb-b', groupName: '口径库', question: '统计月卡会员数', shared: false },
  ];
  const unlocked = scopedStarterQuestions({ allStarters, groupId: null });
  assert.equal(unlocked.locked, false);
  assert.equal(unlocked.items.length, 2);

  const locked = scopedStarterQuestions({
    allStarters,
    groupId: 'kb-b',
    groupName: '口径库',
    recommended: '各省份月卡会员分布如何？',
    browse: {
      id: 'kb-b',
      name: '口径库',
      description: null,
      publishedVersion: 1,
      models: [{ name: 'ds_用户', columns: [{ name: 'vip_type', type: 'VARCHAR', displayName: '会员类型' }] }],
      relationships: [],
      knowledge: [{ path: 'knowledge/calibers/用户.yml', content: 'subject: 统计注册用户数\n  - name: 免费用户\n  - name: 月卡会员' }],
    },
  });
  assert.equal(locked.locked, true);
  assert.ok(locked.items.every(i => i.groupId === 'kb-b'));
  assert.equal(locked.items[0].question, '各省份月卡会员分布如何？');
  assert.equal(locked.items[1].question, '统计月卡会员数');
  assert.equal(locked.items.length, 3);
});
