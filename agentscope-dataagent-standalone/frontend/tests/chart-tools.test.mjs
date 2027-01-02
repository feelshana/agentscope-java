import test from 'node:test';
import assert from 'node:assert/strict';
import { canPeekType, ownPaint, paintColors, peeked, standIn, tried } from '../src/utils/pagePeek.ts';
import { chartWords, copyOf, measureText, moreWords, recount, sharing } from '../src/utils/chartWords.ts';
import { keepData, kindsFor, silentMeasures, triedEdit, typeLabel } from '../src/utils/dataeaseOutline.ts';
import { chartOption, partsOf } from '../src/utils/deChart.ts';
import { isLoadFailure, reloadOnce } from '../src/utils/staleVersion.ts';

const field = (name, more = {}) => ({ name, agg: 'sum', number: true, id: false, ratio: false, fixed: false, ...more });
const block = (more = {}) => ({
  id: '1', name: '预订记录', complete: true, dates: [{ field: '日期', monthly: false }], dateState: 'LINKABLE', dateField: '日期', reason: null, suggestions: [],
  measures: [field('次数'), field('取消率', { agg: 'avg', ratio: true })],
  dimensions: [{ name: '日期', date: true, values: null }, { name: '部门', date: false, values: 8 }, { name: '终端', date: false, values: 3 }], ...more,
});
const item = (more = {}) => ({ id: 'c1', dataset: '1', type: 'bar-horizontal', title: '各部门预订次数', dimensions: ['部门'], measures: [{ field: '次数', agg: 'sum' }], dateFilter: true, filter: [], ...more });
const daily = (more = {}) => item({ type: 'area', dimensions: ['日期'], granularity: 'day', ...more });
const say = (it, filterOn = true, b = block()) => chartWords(it, b, filterOn).map(g => g.map(w => w.text).join(' ')).join(' · ');

const look = card => ({ page: `${card}-page`, card, header: `${card}-head`, right: `${card}-right` });
const looks = {
  themes: [{ id: 'light', label: '简洁白', dark: false, look: look('white'), colors: ['#111111', '#222222', '#333333'] }, { id: 'dark', label: '深色', dark: true, look: look('night'), colors: ['#aaaaaa', '#bbbbbb', '#cccccc'] }],
  palettes: [{ id: 'follow', label: '跟随外观', colors: { light: ['#111111', '#222222', '#333333'], dark: ['#aaaaaa', '#bbbbbb', '#cccccc'] } }, { id: 'warm', label: '暖色', colors: { light: ['#f00000', '#f10000'], dark: ['#f20000', '#f30000'] } }],
  inks: [{ label: '红色', color: '#e5484d' }],
};
const chart = (viewId, more = {}) => ({ viewId, type: 'bar-horizontal', title: viewId, colors: ['#111111'], columns: [{ label: '部门', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['甲', 3], ['乙', 2]], ...more });
const page = (...charts) => ({ name: 'p', theme: 'light', dark: false, palette: 'follow', background: 'white-page', look: look('white'), undoable: true, undoLabel: '上一步', blocks: charts.map((c, i) => ({ id: `b${i}`, kind: 'chart', x: 1, y: 1, w: 1, h: 1, background: 'white', chart: c })) });

// ---- the sentence under a chart ----

test('a chart says what it shows and how its number comes about', () => {
  assert.equal(say(item()), '看 次数（把「次数」相加） · 按 部门');
  assert.equal(say(daily({ measures: [{ field: '取消率', agg: 'avg' }] })), '看 取消率（「取消率」取平均） · 按天');
  assert.equal(say(item({ filter: [{ field: '终端', op: 'in', values: ['手机'] }], limit: 10, sort: { field: '次数', order: 'desc' } })), '看 次数（把「次数」相加） · 按 部门 · 只看 终端：手机 · 从大到小，前 10 个');
  assert.equal(say(item({ dateFilter: false })), '看 次数（把「次数」相加） · 按 部门 · 固定看全部时间');
  // Without a filter on the page every chart shows all there is: nothing to point out.
  assert.equal(say(item({ dateFilter: false }), false), '看 次数（把「次数」相加） · 按 部门');
  assert.equal(measureText({ field: '人数*', agg: 'count_distinct', label: '使用人数' }), '使用人数（数不同的「人数」）');
});

test('what a chart does not show yet is behind the plus, and nothing that it cannot show', () => {
  const keys = (it, change = null) => moreWords(it, block(), true, change).map(m => m.key);
  assert.deepEqual(keys(daily()), ['another', 'split', 'filter', 'time', 'change']);
  assert.ok(!keys(daily({ series: '终端', type: 'line' })).includes('another'));
  assert.ok(!keys(daily(), '没有更早的数据').includes('change'));
  assert.ok(!keys(item({ filter: [{ field: '终端', op: 'in', values: ['手机'] }] })).includes('filter'));
});

test('a number counted another way changes in every chart that shows it, and only there', () => {
  const a = item();
  const b = daily({ id: 'c2', measures: [{ field: '次数', agg: 'sum', label: '预订' }, { field: '取消率', agg: 'avg' }] });
  const other = item({ id: 'c3', dataset: '2' });
  const avg = item({ id: 'c4', measures: [{ field: '次数', agg: 'avg' }] });
  const all = [a, b, other, avg];
  assert.deepEqual(sharing(all, a, a.measures[0]).map(i => i.id), ['c1', 'c2']);
  assert.deepEqual(recount(all, a, a.measures[0], 'max'), { update: [
    { id: 'c1', measures: [{ field: '次数', agg: 'max' }] },
    { id: 'c2', measures: [{ field: '次数', agg: 'max', label: '预订' }, { field: '取消率', agg: 'avg' }] },
  ] });
});

test('a copy takes colours and marks along, not the place of the original', () => {
  const made = copyOf(item({ paint: { color: 'warm', parts: { 甲: '#e5484d' } }, reading: { axis: null, axisRight: null, extremes: true, average: [], targets: [] } })).add[0];
  assert.equal(made.title, '各部门预订次数（2）');
  assert.equal(made.id, undefined);
  assert.deepEqual([made.color, made.colorOf, made.extremes, made.average, made.axis], ['warm', { 甲: '#e5484d' }, true, undefined, undefined]);
});

// ---- types ----

test('the types that fit come first, the others say what is in the way', () => {
  const names = k => [k.fits.map(t => t.label), k.first.map(t => t.label)];
  const byDay = kindsFor(daily(), block());
  assert.deepEqual(byDay.fits.filter(t => t.on).map(t => t.type), ['area']);
  assert.ok(byDay.fits.some(t => t.type === 'line') && !byDay.fits.some(t => t.type === 'bar-horizontal'));
  assert.match(byDay.not.find(n => n.label === typeLabel('bar-horizontal')).why, /按天/);
  // A ring holds one number: with two the first of them is what it could show.
  const two = item({ dimensions: ['终端'], measures: [{ field: '次数', agg: 'sum' }, { field: '取消率', agg: 'avg' }] });
  assert.deepEqual(names(kindsFor(two, block()))[1].sort(), [typeLabel('pie'), typeLabel('pie-donut')].sort());
  const split = kindsFor(daily({ type: 'line', series: '终端' }), block());
  assert.deepEqual(split.fits.map(t => t.label), ['堆叠柱状图', '分组柱状图', '基础折线图', '堆叠面积图']);
  assert.equal(split.fits.find(t => t.on).type, 'line');
});

// ---- looking before choosing ----

test('another type is drawn with the numbers on screen, or not at all', () => {
  const c = chart('c1');
  assert.equal(canPeekType(c, item(), block(), 'pie-donut'), true);
  assert.equal(canPeekType(c, item(), block(), 'line'), false);
  assert.equal(canPeekType({ ...c, pending: true }, item(), block(), 'bar'), false);
  assert.equal(canPeekType(c, item({ measures: [{ field: '次数', agg: 'sum', compare: 'mom' }] }), block(), 'bar'), false);
  const p = page(c, chart('c2'));
  const shown = peeked(p, { id: 'c1', type: 'bar' }, looks);
  assert.equal(shown.blocks[0].chart.type, 'bar');
  assert.equal(shown.blocks[0].chart.rows, c.rows);
  assert.equal(shown.blocks[1], p.blocks[1], 'the other charts are the very same');
  assert.equal(peeked(p, null, looks), p, 'nothing stays when the pointer leaves');
  assert.equal(p.blocks[0].chart.type, 'bar-horizontal');
});

test('a chosen type is drawn with the numbers at hand until its own are there', () => {
  const had = page(chart('c1'), chart('c2'));
  const next = page({ viewId: 'c1', type: 'bar', title: 'c1', key: 'new', pending: true }, { viewId: 'c2', type: 'line', title: 'c2', pending: true });
  const shown = standIn(next, had, { id: 'c1', type: 'bar', held: true });
  assert.deepEqual([shown.blocks[0].chart.type, shown.blocks[0].chart.rows, shown.blocks[0].chart.pending], ['bar', [['甲', 3], ['乙', 2]], true]);
  assert.equal(shown.blocks[1].chart.rows, undefined, 'nobody looked at this one');
  assert.equal(standIn(next, had, { id: 'c1', type: 'bar' }), next, 'only looked at, not chosen');
  // Numbers that only stand in are no answer to the new question.
  assert.equal(keepData(next, shown).blocks[0].chart.pending, true);
});

test('a chart with colours of its own keeps them when the page changes', () => {
  const p = page(chart('c1'), chart('c2'));
  p.blocks[0].paint = { color: '#e5484d', parts: {} };
  const dark = peeked(p, { theme: 'dark' }, looks);
  assert.equal(dark.blocks[0].chart.colors[0], '#e5484d');
  assert.deepEqual(dark.blocks[1].chart.colors, ['#aaaaaa', '#bbbbbb', '#cccccc']);
  assert.deepEqual([dark.dark, dark.background, dark.blocks[1].background], [true, 'night-page', 'night']);
  assert.deepEqual(peeked(p, { palette: 'warm' }, looks).blocks[1].chart.colors, ['#f00000', '#f10000']);
  assert.equal(ownPaint(p), 1);
  assert.deepEqual(paintColors(looks, 'dark', 'follow', { color: 'warm', parts: {} }), ['#f20000', '#f30000']);
});

test('one part gets its colour by name, wherever it stands', () => {
  const c = chart('c1', { type: 'pie-donut', colors: ['#111111', '#222222'], partColors: { 乙: '#e5484d' } });
  assert.deepEqual(partsOf(c), ['甲', '乙']);
  const data = chartOption(c).series[0].data;
  assert.equal(data.find(d => d.name === '乙').itemStyle.color, '#e5484d');
  const turned = chartOption({ ...c, rows: [['乙', 9], ['甲', 1]] }).series[0].data;
  assert.equal(turned.find(d => d.name === '乙').itemStyle.color, '#e5484d');
});

// ---- showing a change before it is saved ----

test('charts a change leaves alone keep their numbers and are not read again', () => {
  const had = page(chart('c1'), chart('c2', { rows: [['甲', 0.123]] }));
  const next = { ...had, undoable: false, undoLabel: undefined, blocks: [
    { ...had.blocks[0], chart: { viewId: 'c1', type: 'bar', title: '换了', columns: [{ label: '部门', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['甲', 5]] } },
    { ...had.blocks[1], chart: { viewId: 'c2', type: 'bar-horizontal', title: 'c2', same: true, formats: [{ percent: 1 }] } },
  ] };
  const shown = tried(next, had);
  assert.deepEqual(shown.blocks[0].chart.rows, [['甲', 5]]);
  assert.deepEqual(shown.blocks[1].chart.rows, [['甲', 0.123]]);
  assert.equal(shown.blocks[1].chart.columns[1].percent, 1, 'written the way it will be');
  assert.equal(shown.blocks[1].chart.same, undefined);
  assert.deepEqual([shown.undoable, shown.undoLabel], [true, '上一步'], 'nothing is saved yet');
});

test('the edit the assistant asks for is read from its call, whatever way it is written', () => {
  assert.equal(triedEdit('{"edit":"{\\"remove\\":[\\"1\\"]}"}'), '{"remove":["1"]}');
  assert.equal(triedEdit('{"edit":{"remove":["1"]}}'), '{"remove":["1"]}');
  for (const broken of [undefined, '', '{"edit":', '{}', '{"edit":""}', '[]']) assert.equal(triedEdit(broken), null);
});

test('numbers nobody fills in are named, those on their way are not', () => {
  const columns = [{ label: '日期', role: 'dimension' }, { label: '次数', role: 'measure' }, { label: '人数', role: 'measure' }];
  const c = { viewId: 'v', type: 'table-normal', title: 't', columns, rows: [['01-01', 3, 0], ['01-02', 4, 0]] };
  assert.deepEqual(silentMeasures(c), ['人数']);
  // One flat line among others is seen for what it is.
  assert.deepEqual(silentMeasures({ ...c, type: 'line', rows: [['01-01', 3, 0], ['01-02', 4, 0], ['01-03', 4, 0]] }), []);
  assert.deepEqual(silentMeasures({ ...c, pending: true }), []);
  assert.deepEqual(silentMeasures(undefined), []);
});

// ---- pages that are read on demand ----

test('a tab from before an update loads itself anew once, not for ever', () => {
  const kept = new Map();
  const store = { getItem: k => kept.get(k) ?? null, setItem: (k, v) => kept.set(k, v) };
  assert.equal(reloadOnce(1_000_000, store), true);
  assert.equal(reloadOnce(1_005_000, store), false);
  assert.equal(reloadOnce(1_060_000, store), true);
  assert.ok(isLoadFailure(new TypeError('Failed to fetch dynamically imported module: https://x/assets/a.js')));
  assert.ok(!isLoadFailure(new TypeError("Cannot read properties of undefined (reading 'x')")));
});
