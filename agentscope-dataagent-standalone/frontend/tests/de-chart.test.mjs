import test from 'node:test';
import assert from 'node:assert/strict';
import { chartKind, chartOption, rowText, compact, cutOff, dayLabels, drawnLines, indicator, percent, pivot, quickRanges, shown, sparkline, trendCell } from '../src/utils/deChart.ts';

const trend = {
  type: 'area', title: '每日访问',
  columns: [{ label: '操作时间', role: 'dimension' }, { label: '访问次数', role: 'measure' }, { label: '访问人数', role: 'measure' }],
  rows: [['2026-12-19', 3310, 120], ['2026-12-20', 3392, null]],
};

test('numbers read the Chinese way', () => {
  assert.equal(compact(731616), '73.16万');
  assert.equal(compact(1.2e9), '12.00亿');
  assert.equal(compact(3310), '3,310');
  assert.equal(compact(0.456), '0.46');
  assert.equal(compact(null), '-');
});

test('chart kinds follow DataEase types', () => {
  assert.equal(chartKind('indicator'), 'indicator');
  assert.equal(chartKind('table-info'), 'table');
  assert.equal(chartKind('pie-donut'), 'echarts');
  assert.equal(chartKind('bar-horizontal'), 'echarts');
  assert.equal(chartKind('map'), 'unsupported');
});

test('measures become series, a second dimension splits one measure', () => {
  const p = pivot(trend);
  assert.deepEqual(p.categories, ['2026-12-19', '2026-12-20']);
  assert.deepEqual(p.series.map(s => s.name), ['访问次数', '访问人数']);
  assert.deepEqual(p.series[1].values, [120, null]);
  const split = pivot({ type: 'bar', title: 't', columns: [{ label: '月', role: 'dimension' }, { label: '渠道', role: 'dimension' }, { label: '量', role: 'measure' }],
    rows: [['1月', 'A', 1], ['1月', 'B', 2], ['2月', 'A', 3]] });
  assert.deepEqual(split.categories, ['1月', '2月']);
  assert.deepEqual(split.series, [{ name: 'A', values: [1, 3] }, { name: 'B', values: [2, null] }]);
});

test('options: area gets a gradient and legend, horizontal bars list the top first, donuts show shares only', () => {
  const area = chartOption(trend);
  assert.equal(area.series[0].type, 'line');
  assert.ok(area.series[0].areaStyle);
  assert.ok(area.legend);
  const bar = chartOption({ type: 'bar-horizontal', title: 'Top', columns: [{ label: '模块', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['首页', 9], ['报表', 5]] });
  assert.equal(bar.yAxis.type, 'category');
  assert.equal(bar.yAxis.inverse, true);
  assert.equal(bar.legend, undefined);
  const donut = chartOption({ type: 'pie-donut', title: '占比', colors: ['#111111'], columns: [{ label: '应用', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['a', 3], ['b', 1]] });
  assert.deepEqual(donut.color, ['#111111']);
  // The dashboard leaves the middle empty, and distinct counts of overlapping groups do not add up.
  assert.equal(donut.title, undefined);
  assert.deepEqual(donut.series[0].data.map(d => [d.name, d.value]), [['a', 3], ['b', 1]]);
});

test('a ring and bars are drawn in the sizes the dashboard has', () => {
  const columns = [{ label: '应用', role: 'dimension' }, { label: '次数', role: 'measure' }];
  const rows = [['一个名字特别长的应用系统', 3], ['b', 1]];
  const ring = chartOption({ type: 'pie-donut', title: '占比', ring: [74, 62], columns, rows });
  assert.deepEqual(ring.series[0].radius, ['45.88%', '74%']);
  // Every part is named beside it, as on the dashboard; a legend would say it twice.
  assert.equal(ring.legend, undefined);
  assert.equal(ring.series[0].label.formatter({ name: 'b', percent: 25 }), 'b 25.0%');
  assert.equal(ring.series[0].label.formatter({ name: rows[0][0], percent: 75 }), '一个名字特别长的应用… 75.0%');
  assert.equal(chartOption({ type: 'pie', title: '占比', ring: [74, 0], columns, rows }).series[0].radius[0], '0%');
  const bars = chartOption({ type: 'bar', title: '次数', barWidth: 28, columns, rows }).series[0];
  assert.equal(bars.barCategoryGap, '72%');
  assert.equal(bars.barMaxWidth, undefined);
  assert.equal(chartOption({ type: 'bar', title: '次数', columns, rows }).series[0].barMaxWidth, 28);
});

test('indicator headline and quick ranges', () => {
  const k = indicator({ type: 'indicator', title: '访问', columns: [{ label: '访问次数', role: 'measure' }], rows: [[731616]] });
  assert.deepEqual(k, { label: '访问次数', value: '731,616', raw: 731616 });
  assert.equal(indicator({ type: 'indicator', title: '成功率', columns: [{ label: '成功率', role: 'measure', percent: 1 }], rows: [[0.9853]] }).value, '98.5%');
  const r = quickRanges(new Date(2026, 11, 20));
  assert.deepEqual(r[1], { label: '近 30 天', from: '2026-11-20', to: '2026-12-19' });
  assert.deepEqual(r.map(x => x.label), ['近 7 天', '近 30 天']);
});

test('a cell shows the last day, the day pointed at, or the total', () => {
  const chart = {
    type: 'indicator-trend', title: '核心指标（最新一天）',
    columns: [{ label: '日期', role: 'dimension' }, { label: '访问次数', role: 'measure' }, { label: '成功率', role: 'measure' }],
    rows: [['2026-12-22', 1200, 0.9], ['2026-12-23', 1500, null], ['2026-12-24', 300, 0.985]],
    trend: { value: 'latest', perRow: 4, stacked: false, separator: '#dee0e3', notes: ['周末少', ''], percent: [null, 2] },
    cells: [{ compares: [{ kind: 'day_mom', label: '日环比', points: [null, 0.25, -0.8] }], late: true }, { compares: [] }],
  };
  assert.equal(chartKind(chart.type), 'cells');
  const last = trendCell(chart, 0);
  assert.deepEqual([last.value, last.day, last.compares, last.note, last.late], ['300', '2026-12-24', [{ label: '日环比', text: '-80.00%' }], '周末少', true]);
  const pointed = trendCell(chart, 0, 1);
  assert.deepEqual([pointed.value, pointed.day, pointed.compares[0].text, pointed.late], ['1,500', '2026-12-23', '25.00%', false]);
  assert.equal(trendCell(chart, 0, 0).compares[0].text, '-');
  const young = { ...chart, cells: [{ compares: [{ kind: 'year_yoy', label: '年同比', points: [null, null, null] }] }, { compares: [] }] };
  assert.equal(trendCell(young, 0).compares[0].text, '没有更早的数据');
  assert.equal(trendCell(chart, 1).value, '98.5%');
  assert.equal(trendCell(chart, 1, 1).value, '-');

  const total = { ...chart, trend: { ...chart.trend, value: 'total' }, cells: [{ compares: [], total: 3000 }, { compares: [], total: 0.95 }] };
  assert.deepEqual([trendCell(total, 0).value, trendCell(total, 0).day, trendCell(total, 1).value], ['3,000', '', '95%']);
  assert.equal(trendCell(total, 0, 2).value, '300');
});

test('the small line leaves a gap where a day has no number', () => {
  assert.equal(sparkline([1, 2, 3], 100, 20, 0), 'M0.0 20.0L50.0 10.0L100.0 0.0');
  assert.equal(sparkline([1, null, 3], 100, 20, 0), 'M0.0 20.0L0.0 20.0M100.0 0.0L100.0 0.0');
  assert.equal(sparkline([5, 5], 100, 20, 0), 'M0.0 10.0L100.0 10.0');
  assert.equal(sparkline([], 100, 20), '');
});

test('empty text and no value stay two bars, as on the dashboard', () => {
  const chart = { viewId: 'v', type: 'bar-horizontal', title: 't', columns: [{ label: '职务', role: 'dimension' }, { label: '人数', role: 'measure' }], rows: [['', 1004], [null, 637], ['总监', 19]] };
  const { categories, series } = pivot(chart);
  assert.deepEqual(categories, ['(空白)', '(空)', '总监']);
  assert.deepEqual(series[0].values, [1004, 637, 19]);
});

test('a ranking of many bars leaves the room of its scale to the names', () => {
  const ranking = n => chartOption({ viewId: 'v', type: 'bar-horizontal', title: 't', labels: true, columns: [{ label: '机构', role: 'dimension' }, { label: '人数', role: 'measure' }], rows: Array.from({ length: n }, (_, i) => [`机构${i}`, n - i]) });
  assert.equal(ranking(5).xAxis.axisLabel.show, true, 'a dashboard made before keeps its scale');
  const bare = chartOption({ type: 'bar-horizontal', title: 't', labels: true, scale: false, columns: [{ label: '机构', role: 'dimension' }, { label: '人数', role: 'measure' }], rows: [['一个名字特别特别长的机构', 1]] });
  assert.equal(bare.xAxis.axisLabel.show, false);
  assert.equal(bare.xAxis.splitLine.show, false);
  assert.equal(bare.series[0].label.show, true);
  assert.equal(bare.yAxis.axisLabel.formatter('一个名字特别特别长的机构'), '一个名字特别特别长的…');
  assert.equal(ranking(10).series[0].label.show, true);
});

test('同一年的日期省去年份，跨年或不是日期时保持原样', () => {
  assert.deepEqual(dayLabels(['2026-12-01', '2026-12-02']), ['12-01', '12-02']);
  assert.equal(dayLabels(['2025-12-31', '2026-01-01']), null);
  assert.equal(dayLabels(['2026-11', '2026-12']), null);
  assert.equal(dayLabels(['2026-12-01']), null);
  assert.equal(dayLabels([]), null);
});

test('split charts name their parts, whichever kind they are', () => {
  const columns = [{ label: '部门', role: 'dimension' }, { label: '类型', role: 'series' }, { label: '人数', role: 'measure' }];
  const rows = [['A', '自有', 3], ['A', '外协', 1], ['B', '自有', 2]];
  const stack = chartOption({ type: 'bar-stack', title: 't', columns, rows });
  // Drawn from the bottom up, so that the first name is on top as on the dashboard; names and colours keep their order.
  assert.deepEqual(stack.series.map(s => [s.name, s.stack, s.data]), [['外协', 'all', [1, null]], ['自有', 'all', [3, 2]]]);
  assert.deepEqual(stack.legend.data, ['自有', '外协']);
  assert.deepEqual(stack.series.map(s => s.color), [stack.color[1], stack.color[0]]);
  const group = chartOption({ type: 'bar-group', title: 't', columns, rows });
  assert.equal(group.series[0].stack, undefined);
  const flat = chartOption({ type: 'bar-stack-horizontal', title: 't', columns, rows });
  assert.equal(flat.yAxis.type, 'category');
  assert.equal(flat.series[0].label, undefined);
  // One part left is still named: the bars show that part, not everything.
  assert.ok(chartOption({ type: 'line', title: 't', columns, rows: [['A', '自有', 3]] }).legend);
});

test('upright bars carry their number when the dashboard shows it', () => {
  const chart = { viewId: 'v', type: 'bar', title: 't', columns: [{ label: '耗时区间', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['0-1s', 9], ['>5s', 3]] };
  assert.equal(chartOption(chart).series[0].label, undefined);
  assert.equal(chartOption({ ...chart, labels: true }).series[0].label.position, 'top');
  assert.equal(chartOption({ ...chart, labels: true, extremes: true }).series[0].label.position, 'top', 'the dashboard says when every bar has its number');
  assert.deepEqual(chartOption({ ...chart, labels: true }).xAxis.data, ['0-1s', '>5s'], 'the order the dashboard has');
});

test('a change is a percentage on the axis, in the tooltip and in tables', () => {
  assert.equal(percent(0.066), '6.6%');
  assert.equal(percent(-0.5, 0), '-50%');
  assert.equal(percent(null), '-');
  assert.equal(shown(0.1234, { label: 'x', role: 'measure', percent: 1 }), '12.3%');
  assert.equal(shown(1234, { label: 'x', role: 'measure' }), '1,234');
  const o = chartOption({ type: 'bar', title: 't', columns: [{ label: '月', role: 'dimension' }, { label: '环比', role: 'measure', percent: 1 }], rows: [['2026-10', 0.066], ['2026-11', -0.02]] });
  assert.equal(o.yAxis.axisLabel.formatter(0.5), '50%');
  assert.equal(o.tooltip.valueFormatter(0.066), '6.6%');
});

test('a chart takes its text, lines and gaps from the page it stands on', () => {
  const look = { card: '#1B2436', text: '#E6EBF5', label: '#A9B4C8', muted: '#8592A8', line: '#2C384F', tooltip: '#2A364D' };
  const bar = chartOption({ type: 'bar', title: 't', columns: [{ label: 'a', role: 'dimension' }, { label: 'n', role: 'measure' }], rows: [['x', 1], ['y', 2]] }, look);
  assert.equal(bar.tooltip.backgroundColor, look.tooltip);
  assert.equal(bar.xAxis.axisLabel.color, look.muted);
  assert.equal(bar.yAxis.splitLine.lineStyle.color, look.line);
  const pie = chartOption({ type: 'pie-donut', title: 't', columns: [{ label: 'a', role: 'dimension' }, { label: 'n', role: 'measure' }], rows: [['x', 1], ['y', 2]] }, look);
  assert.equal(pie.series[0].itemStyle.borderColor, look.card);
  assert.equal(pie.series[0].label.color, look.label);
});

test('round numbers on an axis have no empty decimals', () => {
  const option = chartOption({ type: 'bar', title: 't', columns: [{ label: 'a', role: 'dimension' }, { label: 'n', role: 'measure' }], rows: [['x', 9000], ['y', 12000]] });
  const label = option.yAxis.axisLabel.formatter;
  assert.deepEqual([8000, 10000, 12500, 100000, 3e8].map(label), ['8,000', '1万', '1.25万', '10万', '3亿']);
});

const visits = (more = {}) => ({
  type: 'bar', title: '每日访问', columns: [{ label: '访问时间', role: 'dimension' }, { label: '访问次数', role: 'measure' }],
  rows: [['2026-12-19', 600], ['2026-12-20', 1857], ['2026-12-21', 80]], ...more,
});
const both = (more = {}) => visits({
  type: 'chart-mix', rightColor: '#D9780F', columns: [{ label: '访问时间', role: 'dimension' }, { label: '访问次数', role: 'measure' }, { label: '使用人数（右轴）', role: 'measure' }],
  rows: [['2026-12-19', 600, 120], ['2026-12-20', 1857, 340], ['2026-12-21', 80, null]], ...more,
});

test('lines stand where the data puts them, and only when it does', () => {
  const lines = [{ name: '日均', key: '15|avg', right: false, color: '#63686C', type: 'dashed' }, { name: '目标', value: 1500, right: false, color: '#C2255C', type: 'solid' }];
  assert.deepEqual(drawnLines(visits({ lines })).map(l => l.name), ['目标']);
  const o = chartOption(visits({ lines, lineValues: { '15|avg': 845.6666 }, decimals: 0 }));
  const [average, target] = o.series[0].markLine.data;
  assert.equal(average.yAxis, 845.6666);
  assert.equal(average.label.formatter, '日均 846');
  assert.equal(average.lineStyle.type, 'dashed');
  assert.equal(target.label.formatter, '目标 1,500');
  assert.deepEqual([target.lineStyle.type, target.lineStyle.color], ['solid', '#C2255C']);
  assert.equal(chartOption(visits()).series[0].markLine, undefined);
});

test('fixed bounds and marked points reach the axis they belong to', () => {
  const o = chartOption(visits({ axis: { min: 0, max: 2000 }, extremes: true }));
  assert.deepEqual([o.yAxis.min, o.yAxis.max], [0, 2000]);
  assert.deepEqual(o.series[0].markPoint.data.map(d => d.type), ['max', 'min']);
  const across = chartOption(visits({ type: 'bar-horizontal', axis: { min: 0, max: 2000 } }));
  assert.equal(across.xAxis.max, 2000);
  assert.ok(!('min' in chartOption(visits()).yAxis));
});

test('two axes: bars on the left, a line on the right, each with its own lines', () => {
  assert.equal(chartKind('chart-mix'), 'echarts');
  const o = chartOption(both({ axisRight: { min: 0, max: 400 }, lines: [{ name: '目标', value: 300, right: true, color: '#C2255C', type: 'solid' }] }));
  assert.deepEqual(o.series.map(s => [s.type, s.yAxisIndex]), [['bar', undefined], ['line', 1]]);
  assert.equal(o.series[1].lineStyle.color, '#D9780F');
  assert.equal(o.series[0].markLine, undefined);
  assert.equal(o.series[1].markLine.data[0].yAxis, 300);
  assert.equal(o.yAxis[0].max, undefined);
  assert.equal(o.yAxis[1].max, 400);
  assert.ok(o.legend);
});

test('data that has outgrown fixed bounds is told, each axis by its own numbers', () => {
  assert.deepEqual(cutOff(visits({ axis: { min: 0, max: 2000 } })), []);
  assert.match(cutOff(visits({ axis: { min: 0, max: 1500 } }))[0].text, /超过轴的最大值 1,500/);
  assert.match(cutOff(visits({ type: 'line', axis: { min: 100, max: 2000 } }))[0].text, /低于轴的最小值 100/);
  assert.deepEqual(cutOff(both({ axis: { min: 0, max: 2000 }, axisRight: { min: 0, max: 300 } })).map(c => c.right), [true]);
  // A stacked bar is as high as its parts together.
  const stacked = { type: 'bar-stack', title: 't', axis: { min: 0, max: 100 }, columns: [{ label: '日', role: 'dimension' }, { label: '类型', role: 'series' }, { label: '量', role: 'measure' }], rows: [['1', 'A', 60], ['1', 'B', 60]] };
  assert.equal(cutOff(stacked).length, 1);
  assert.deepEqual(cutOff(visits({ axis: { min: 0, max: 5 }, rows: [] })), []);
});

test('names beside lying bars shrink with the room and grow back', () => {
  const many = { viewId: 'r', type: 'bar-horizontal', title: '', columns: [{ label: '部门', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: Array.from({ length: 10 }, (_, i) => [`部门${i}`, i]) };
  const o = chartOption(many);
  assert.equal(rowText(o, 400).yAxis.axisLabel.fontSize, o.yAxis.axisLabel.fontSize);
  assert.equal(rowText(o, 118).yAxis.axisLabel.fontSize, 10);
  assert.equal(rowText(o, 60).yAxis.axisLabel.fontSize, 9);
  assert.equal(rowText(chartOption({ ...many, type: 'bar' }), 60), null, 'standing bars have their names below');
});

test('the highest point has room for its number', () => {
  const days = { viewId: 'd', type: 'line', title: '', columns: [{ label: '日期', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['2026-12-01', 1], ['2026-12-02', 12]] };
  assert.ok(chartOption({ ...days, extremes: true }).grid.top > chartOption(days).grid.top);
});
