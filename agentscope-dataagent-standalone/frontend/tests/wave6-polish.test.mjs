import test from 'node:test';
import assert from 'node:assert/strict';
import { engineeringEntryDisplay, engineeringGroupOf } from '../src/components/modeling/EngineeringDirectory.tsx';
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
