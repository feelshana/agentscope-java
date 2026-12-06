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
