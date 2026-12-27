import test from 'node:test';
import assert from 'node:assert/strict';
import { numberSlips, slipText, unitScale } from '../src/utils/numberTrace.ts';

const caliber = (unit) => ({ subject: '考核指标', list: 'calibers/kpi.yml', calibers: [{ name: '日均总Token数', unit }] });
const query = (rows, card) => `[WREN_QUERY_RECEIPT]${JSON.stringify({ tool: 'query_cube', ...(card ? { caliber: card } : {}) })}\n${JSON.stringify({ columns: ['caliber', 'period', 'kpi_amount'], rows })}`;
const kpi = query([['日均总Token数', '202610', 284089.04]], caliber('万'));

test('a value stored in 万 written 10^4 smaller is a unit slip', () => {
  const slips = numberSlips('10月日均总Token数为 28.41 万。', [kpi]);
  assert.equal(slips.length, 1);
  assert.equal(slips[0].factor, 10000);
  assert.match(slipText(slips), /「28.41 万」与取数结果 284089.04（单位：万）相差1万倍，单位疑似换算错误/);
});

test('correct renderings, rounding and thousand separators pass', () => {
  for (const text of ['284,089.04万', '28.41亿', '284089万', '28.4089亿']) assert.deepEqual(numberSlips(`为 ${text}。`, [kpi]), [], text);
  const plain = query([['x', '202610', 2840890.5]]);
  assert.deepEqual(numberSlips('共 284.09万 户', [plain]), []);
  // Only 10^4 and 10^8 slips are reported; other mismatches may be derived numbers.
  assert.deepEqual(numberSlips('共 2840.89万 户', [plain]), []);
  assert.equal(numberSlips('共 284.09 户', [plain]).length, 1);
});

test('periods, dates and numbers computed by run_python are not flagged', () => {
  assert.deepEqual(numberSlips('202610 账期，2026年10月，第2840期', [kpi]), []);
  const python = 'completion = 71.02\nprint(completion)\n71.02';
  assert.deepEqual(numberSlips('完成率 71.02%，Q4 月均 2840.89 亿', [kpi], [python + '\n2840.89']), []);
});

test('assessment rows carry their own unit column', () => {
  // 2026-12-06 acceptance: assessment results have no caliber card; the unit is a row column.
  const assessment = `[WREN_QUERY_RECEIPT]${JSON.stringify({ tool: 'query_cube' })}
${JSON.stringify({
    columns: ['caliber', 'unit', 'actual_value', 'target_value', 'completion_rate'],
    rows: [['付费活跃用户规模', '万户', '2198.156791', '2151.000000', '1.021923'], ['超高清占比', '%', '61.340000', '60.000000', '1.022333']],
  })}`;
  assert.deepEqual(numberSlips('完成值 2198.16 万户，目标 2151 万户，完成率 102.2%；超高清 61.34%，目标 60%。', [assessment]), []);
  assert.equal(numberSlips('完成值 2198.16 户', [assessment]).length, 1);
  assert.equal(numberSlips('完成值 0.2198 万户', [assessment]).length, 1);
});

test('value_unit applies to the converted value only, not to the stored measure', () => {
  // 2026-12-27 acceptance: 22955349 人 was flagged because the row also carried value_unit = 万户.
  const rowsOf = (columns, row) => `[WREN_QUERY_RECEIPT]${JSON.stringify({ tool: 'query_cube' })}\n${JSON.stringify({ columns, rows: [row] })}`;
  const answer = '付费活跃用户规模为 2295.5 万，共 22,955,349 人。';
  const stored = rowsOf(['caliber', 'period', 'kpi_index_value', 'value_unit'], ['付费活跃用户规模', '202611', 22955349, '万户']);
  assert.deepEqual(numberSlips(answer, [stored]), []);
  const both = rowsOf(['caliber', 'kpi_index_value', 'unit_value', 'value_unit'], ['付费活跃用户规模', 22955349, '2295.534900', '万户']);
  assert.deepEqual(numberSlips(answer, [both]), []);
  // Real slips of either column are still reported.
  assert.equal(numberSlips('共 2295.53 人', [stored]).length, 1);
  const converted = rowsOf(['caliber', 'unit_value', 'value_unit'], ['付费活跃用户规模', '2295.534900', '万户']);
  assert.deepEqual(numberSlips(answer, [converted]), []);
  assert.equal(numberSlips('共 2295.53 户', [converted]).length, 1);
  assert.equal(numberSlips('共 22,955,349 万户', [stored]).length, 1);
  // compute names its own columns: a gap in 万户 and a count in 人 are both fine beside value_unit.
  const compute = (row) => `[COMPUTE_RECEIPT]${JSON.stringify({ tool: 'compute' })}\n${JSON.stringify({ columns: ['caliber', 'gap', 'value_unit'], rows: [row] })}`;
  assert.deepEqual(numberSlips('减少 197.60 万户', [compute(['付费活跃用户规模', 197.6014, '万户'])]), []);
  assert.deepEqual(numberSlips('减少 1,976,014 人', [compute(['付费活跃用户规模', 1976014, '万户'])]), []);
});

test('bare table cells may use the unit named in the header', () => {
  // 2026-12-06 acceptance: "账期 | 付费活跃规模（万户）" rows printed 1072.44 for 1072.437 万户.
  const monthly = query([['咪咕游戏付费活跃规模', '202601', '1072.437000']], { ...caliber('万户'), calibers: [{ name: '咪咕游戏付费活跃规模', unit: '万户' }] });
  assert.deepEqual(numberSlips('| 账期 | 付费活跃规模（万户） |\n| 2026年1月 | 1072.44 |\n', [monthly]), []);
  assert.equal(numberSlips('1月为 1072.44 户', [monthly]).length, 1);
  // 2026-12-06: "在订会员数（万人）" rows printed 1941.50 for 19414959 人.
  const members = query([['体育会员', '20261205', 19414959]], { ...caliber('人'), calibers: [{ name: '体育会员', unit: '人' }] });
  assert.deepEqual(numberSlips('| 会员口径 | 在订会员数（万人） |\n| 体育会员 | 1941.50 |\n', [members]), []);
  assert.equal(numberSlips('| 会员口径 | 在订会员数（人） |\n| 体育会员 | 1941.50 |\n', [members]).length, 1);
});

test('unit scales', () => {
  assert.equal(unitScale('万户'), 1e4);
  assert.equal(unitScale('亿元'), 1e8);
  assert.equal(unitScale('%'), 0.01);
  assert.equal(unitScale('个'), 1);
  assert.equal(unitScale(undefined), 1);
});
