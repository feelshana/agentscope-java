import test from 'node:test';
import assert from 'node:assert/strict';
import { engineeringEntryDisplay, engineeringGroupOf, engineeringNames } from '../src/components/modeling/EngineeringDirectory.tsx';
import { columnGroupOf } from '../src/components/DatasetReadOnlyTables.tsx';

test('F32: engineering files group by directory and show distinguishing path before filename', () => {
  assert.equal(engineeringGroupOf('calibers/sync_hhweb_video_vip_more_dimension_d.yml').id, 'calibers');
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

test('engineering files show business names read from their own content', () => {
  const caliber = 'model: vip_m\nname: vip\nscenario:\n  subject: 会员规模\n  measures: []\n';
  const view = 'name: vip_caliber\nstatement: |\n  SELECT 1\nproperties:\n  displayName: 会员规模口径\n  generated_by: calibers/vip.yml\n';
  const cube = 'name: vip_metrics\nmeasures: []\nproperties:\n  description: 会员规模。业务：咪咕视频\n  generated_by: calibers/vip.yml\n';
  const model = 'name: ds_1_2_vip_m\ncolumns:\n- name: a\n  properties:\n    displayName: 列A\nproperties:\n  description: 会员业务按月预统计汇总表，一行代表一个账期\n';
  const named = engineeringNames(new Map([
    ['calibers/vip.yml', caliber],
    ['views/vip_caliber/metadata.yml', view],
    ['cubes/vip_metrics/metadata.yml', cube],
    ['models/ds_1_2_vip_m/metadata.yml', model],
    ['knowledge/rules/calibers.md', '# x'],
    ['knowledge/rules/general.md', '# y'],
    ['relationships.yml', 'relationships: []'],
    ['knowledge/rules/other.md', '# z'],
  ]));
  assert.equal(named.get('calibers/vip.yml'), '会员规模 · 口径清单');
  assert.equal(named.get('views/vip_caliber/metadata.yml'), '会员规模 · 口径视图');
  assert.equal(named.get('cubes/vip_metrics/metadata.yml'), '会员规模 · 口径指标');
  // A column's displayName is not the model's; the model takes its description's first clause.
  assert.equal(named.get('models/ds_1_2_vip_m/metadata.yml'), '会员业务按月预统计汇总表');
  assert.equal(named.get('knowledge/rules/calibers.md'), '口径索引（平台生成，问数不读取）');
  assert.equal(named.get('knowledge/rules/general.md'), '业务规则');
  assert.equal(named.get('relationships.yml'), '表间关系');
  assert.equal(named.has('knowledge/rules/other.md'), false);
});

