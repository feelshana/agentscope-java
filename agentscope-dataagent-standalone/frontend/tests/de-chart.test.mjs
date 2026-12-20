import test from 'node:test';
import assert from 'node:assert/strict';
import { chartKind, chartOption, compact, indicator, pivot, quickRanges } from '../src/utils/deChart.ts';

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

test('options: area gets a gradient and legend, horizontal bars list the top first, donuts total', () => {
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
  assert.equal(donut.title.text, '4');
  assert.deepEqual(donut.series[0].data, [{ name: 'a', value: 3 }, { name: 'b', value: 1 }]);
});

test('indicator headline and quick ranges', () => {
  const k = indicator({ type: 'indicator', title: '访问', columns: [{ label: '访问次数', role: 'measure' }], rows: [[731616]] });
  assert.deepEqual(k, { label: '访问次数', value: '73.16万', raw: 731616 });
  const r = quickRanges(new Date(2026, 11, 20));
  assert.deepEqual(r[1], { label: '近 30 天', from: '2026-11-21', to: '2026-12-20' });
  assert.deepEqual(r[3], { label: '上月', from: '2026-11-01', to: '2026-11-30' });
});
