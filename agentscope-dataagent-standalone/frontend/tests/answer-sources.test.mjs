import test from 'node:test';
import assert from 'node:assert/strict';
import { answerSources, citeNumbers, markQuestion, superscript, truncatedResults, withCitations, CITE_REF } from '../src/utils/answerSources.ts';

const receipt = (extra) => `[WREN_QUERY_RECEIPT]${JSON.stringify({ tool: 'query_cube', sql: '', ...extra })}`;
const member = receipt({
  args: { cube: 'member_metrics', filters: ['period:eq:20261205'] },
  caliber: { subject: '在订会员', list: 'calibers/member.yml', calibers: [{ name: '在订会员数' }], period: '20261205', version: 3 },
  grounding: {
    table: 'member_metrics', period: '20261205', periodBasis: '用户指定', catalogPeriod: '20261216', unused: ['台球'],
    conditions: [
      { word: '黄金会员', column: '三级业务类型', value: '黄金会员', source: '用户原词' },
      { word: '话费付费', column: '支付一级', value: '话费支付', source: '模型理解' },
      { column: '二级业务类型', value: '标准会员', source: '平台补全的上级' },
    ],
  },
  companions: [{ label: '不拆分的总数（各组可能重叠，不能用各组相加代替）', args: {}, columns: ['members'], rows: [[11685814]] }],
}) + '\n' + JSON.stringify({ columns: ['period', 'channel', 'members'], rows: [['20261205', '省侧渠道', 511099], ['20261205', '端内渠道', 41850698]] });
const tools = [
  { name: 'query_cube', result: member },
  { name: 'run_python', input: JSON.stringify({ code: 'print(round(511099/41850698*100, 2))' }), result: '1.22' },
];

test('only explicitly truncated queries show a limit, with returned rows rather than the UI preview or request limit', () => {
  const query = (extra, data) => ({ name: 'query_cube',
    result: receipt({ sources: [{ table: 'play_d', reportName: '播放日报' }], limit: 10000, ...extra })
      + '\n' + JSON.stringify(data) + '\n\n**结果表（平台）：** q12（1,000 行 × 1 列）' });
  const rows = Array.from({ length: 1000 }, (_, i) => [i]);
  const limited = query({}, { rows, truncated: true });
  assert.deepEqual(truncatedResults([limited]), ['播放日报（q12）仅返回前 1,000 行']);
  assert.deepEqual(truncatedResults([
    query({}, { rows, truncated: false }), query({}, { rows }), query({}, { rows, truncated: 'true' }),
    query({}, { rows: rows.slice(0, 5), row_count: 1000, truncated: false }),
    { name: 'query_cube', result: 'error: {"truncated":true,"rows":[[1]]}' },
    { name: 'query_cube', result: 'response\n[TRUNCATED]' },
    { name: 'run_python', result: '{"truncated":true,"rows":[[1]]}' },
    { name: 'compute', result: '[COMPUTE_RECEIPT]{"inputs":[]}\n{"rows":[[1]],"row_count":300,"truncated":true}' },
  ]), []);
  const sample = query({ queryType: 'ANALYSIS' }, { rows: rows.slice(0, 5), row_count: 1000, truncated: true });
  assert.deepEqual(truncatedResults([sample]), ['播放日报（q12）仅返回前 1,000 行']);
  const indirect = { ...limited, name: 'wren_call_tool', input: '{"tool_name":"query_cube"}' };
  assert.deepEqual(truncatedResults([indirect]), truncatedResults([limited]));
});

test('only computations using truncated sources inherit their warnings, including indirect inputs', () => {
  const query = { name: 'run_sql', result: '{"rows":[[1]],"truncated":true}\n\n**结果表（平台）：** q1（1 行 × 1 列）' };
  const compute = (name, inputs) => ({ name: 'compute',
    result: '[COMPUTE_RECEIPT]' + JSON.stringify({ name, inputs }) + '\n{"rows":[[1]],"truncated":false}' });
  const steps = [query, compute('c1', ['q1']), compute('c2', ['c1', 'q1']), compute('c3', [])];
  const [source, c1, c2, c3] = answerSources(steps);
  assert.deepEqual(source.limits, ['SQL 查询（q1）仅返回前 1 行']);
  assert.deepEqual(c1.limits, source.limits);
  assert.deepEqual(c2.limits, source.limits);
  assert.deepEqual(c3.limits, []);
  assert.deepEqual(truncatedResults(steps), source.limits);
});

test('each query, companion and script is a numbered source', () => {
  const sources = answerSources(tools);
  assert.deepEqual(sources.map(s => [s.id, s.kind]), [[1, 'query'], [2, 'companion'], [3, 'python']]);
  assert.equal(sources[0].table, 'member_metrics');
  assert.equal(sources[0].conditions[1].source, '模型理解');
  assert.deepEqual(sources[0].unused, ['台球']);
  assert.deepEqual(sources[1].rows, [[11685814]]);
  assert.equal(sources[2].code, 'print(round(511099/41850698*100, 2))');
});

test('numbers point at the cell, a conversion, the companion or the script', () => {
  const sources = answerSources(tools);
  const answer = '12月5日省侧渠道 511,099 人，端内渠道约 4185.07 万人，不拆分的总数 11685814，占比 1.22%，另有 98765 人。';
  const cites = citeNumbers(answer, sources, '12月5日话费付费的黄金会员有多少');
  const by = Object.fromEntries(cites.map(c => [c.text, c]));
  assert.equal(by['511,099'].kind, 'query');
  assert.deepEqual(by['511,099'].cell, { row: 0, column: 2 });
  assert.equal(by['4185.07 万'].kind, 'conversion');
  assert.equal(by['11685814'].source, 2);
  assert.equal(by['1.22%'].kind, 'conversion');
  assert.equal(by['98765'].kind, 'unverified');
  // Dates and the question's own numbers are not cited.
  assert.ok(!cites.some(c => c.text.startsWith('12') && c.text.length <= 2));
});

test('a number computed only by the script is a computation', () => {
  const sources = answerSources(tools);
  const cites = citeNumbers('留存约 3.14159。', [...sources, { ...sources[2], id: 4, output: '3.14159' }]);
  assert.equal(cites[0].kind, 'computation');
});

test('citations become links after the numbers, never inside code', () => {
  const answer = '共 511099 人，代码 `511099` 不变。';
  const cites = citeNumbers(answer, answerSources(tools));
  const text = withCitations(answer, cites);
  assert.match(text, /511099\[¹\]\(cite:\/\/1\/0\) 人/);
  assert.match(text, /`511099` 不变/);
  assert.ok(CITE_REF.test('cite://1/0'));
  assert.ok(CITE_REF.test('cite://u/3'));
  assert.equal(superscript(12), '¹²');
});

test('the question shows condition words and unused words', () => {
  const [source] = answerSources(tools);
  const parts = markQuestion('台球的话费付费黄金会员', source);
  assert.deepEqual(parts.filter(p => p.mark).map(p => [p.text, p.mark]),
    [['台球', 'unused'], ['话费付费黄金会员', 'condition']]);
});

// 2026-12-19: assessment results carry their unit per row (actual_value 6864.66 in a 万小时 row) and
// the gap came from compute, so every number of a correct answer showed the "?" of an unverified one.
test('a row unit and a compute result count as sources', () => {
  const assessment = receipt({ args: { cube: 'assessment_results' }, grounding: { table: 'assessment_results' } }) + '\n'
    + JSON.stringify({
      columns: ['owner', 'caliber', 'unit', 'target_text', 'actual_value', 'target_value', 'completion_rate'],
      rows: [['咪咕视频', '自制内容播放时长', '万小时', '3000万小时', 6864.66, 3000, 2.2882], ['咪咕互娱', '市场化付费用户', '万户', '636万户', 568.6912, 636, 0.894],
        ['咪咕视频', '推荐用户覆盖率', '%', '20%', 47.405, 20, 2.37], ['咪咕数媒', '精品', '部', '166部', null, 166, null]],
    });
  const compute = '[COMPUTE_RECEIPT]' + JSON.stringify({ tool: 'compute', purpose: '与目标的差距', sql: 'SELECT target_value - actual_value AS gap FROM q1' })
    + '\n' + JSON.stringify({ columns: ['owner', 'unit', 'gap'], rows: [['咪咕互娱', '万户', 67.3088]] })
    + '\n\n**结果表（平台）：** c1（1 行 × 3 列）';
  const sources = answerSources([{ name: 'query_cube', result: assessment }, { name: 'compute', input: '{}', result: compute }]);
  assert.deepEqual(sources.map(s => s.kind), ['query', 'compute']);
  assert.equal(sources[1].label, '计算：与目标的差距');
  assert.deepEqual(sources[1].rows, [['咪咕互娱', '万户', 67.3088]]);
  const by = Object.fromEntries(citeNumbers('播放时长 6864.66 万小时，付费用户 568.69 万户，覆盖率 47.41%，还差 67.31 万户，目标 166部，另有 123.45 万户。', sources)
    .map(c => [c.text, c]));
  assert.equal(by['6864.66 万'].kind, 'query');
  assert.equal(by['568.69 万'].source, 1);
  assert.equal(by['47.41%'].kind, 'query');
  assert.equal(by['67.31 万'].kind, 'computation');
  assert.equal(by['67.31 万'].source, 2);
  assert.equal(by['166'].kind, 'query');
  assert.equal(by['123.45 万'].kind, 'unverified');
});

// 2026-12-27: value_unit is the unit of unit_value, not of the stored measure in the same row.
test('value_unit scales the converted value only', () => {
  const kpi = receipt({ args: { cube: 'kpi_index_2026_metrics' }, grounding: { table: 'kpi_index_2026_metrics' } }) + '\n'
    + JSON.stringify({ columns: ['caliber', 'kpi_index_value', 'unit_value', 'value_unit'], rows: [['付费活跃用户规模', 22955349, 2295.5349, '万户']] });
  const sources = answerSources([{ name: 'query_cube', result: kpi }]);
  const by = Object.fromEntries(citeNumbers('规模 2295.53 万户，共 22,955,349 人，误写为 22,955,349 万户。', sources).map(c => [c.text, c]));
  assert.equal(by['2295.53 万'].cell.column, 2);
  assert.equal(by['22,955,349'].cell.column, 1);
  assert.equal(by['22,955,349 万'].kind, 'unverified');
});

// 2026-12-19: a day-over-day change of one province among dozens of result cells, and of two
// queries, showed "?" because derivations only looked at the first cells of one source.
test('a change between two written cells is derived however large the results are', () => {
  const day = (period, base) => receipt({ args: { cube: 'active_users' }, grounding: { table: 'active_users', period } }) + '\n'
    + JSON.stringify({ columns: ['province', 'users'], rows: Array.from({ length: 31 }, (_, i) => [`省${i}`, base + i * 1013]) });
  const sources = answerSources([{ name: 'query_cube', result: day('20261205', 400000) }, { name: 'query_cube', result: day('20261206', 500000) }]);
  const answer = '| 省份 | 12月5日 | 12月6日 | 变化 |\n|---|---|---|---|\n| 省30 | 430,390 | 530,390 | +100,000 |\n| 省3 | 403,039 | 503,039 | +100,000 |\n\n另有 +123,457。';
  const by = citeNumbers(answer, sources).filter(c => c.text.includes('100,000') || c.text.includes('123,457'));
  assert.deepEqual(by.map(c => c.kind), ['conversion', 'conversion', 'unverified']);
  assert.match(by[0].from, /530390 − 430390/);
});
