import test from 'node:test';
import assert from 'node:assert/strict';
import {
  DataEaseError, buildDataEaseDashboard, dataEaseAsks, dataEaseEditUrl, editDataEaseDashboard, editDataEaseOutline, renderDataEaseOutline, startDataEaseOutline,
  undoDataEaseOutline,
} from '../src/api/dataease.ts';
import {
  CHART_TYPES, PAGE, PERIODS, aggChoices, askKinds, averageChange, axisChange, builtItems, chartState, compareWhy, dateRow, editedResult, filterText, granularityWhy, groupChoices, keepData, limitChoices,
  measureChoices, neighbour, pageState, periodChoice, profileText, readingOf, refusals, requestScope, scopeKey, scopeOf, slotOf, splitChoices, timeChange, timeOf, trendCompares, trendValues, typeChoices, typedNumber,
} from '../src/utils/dataeaseOutline.ts';

const field = (name, more = {}) => ({ name, agg: 'sum', number: true, id: false, ratio: false, fixed: false, ...more });
const block = (more = {}) => ({
  id: '1', name: '操作日志', complete: true, rows: 100, dates: [{ field: '操作时间', earliest: '2026-01-01', latest: '2026-12-24', monthly: false }],
  dateState: 'LINKABLE', dateField: '操作时间', latest: '2026-12-24', reason: null, suggestions: [], measures: [field('记录数*', { agg: 'count' })],
  dimensions: [{ name: '操作时间', date: true, values: null }, { name: '部门', date: false, values: 21 }, { name: '终端', date: false, values: 3 }], ...more,
});
const undated = more => block({ dates: [], dateState: 'NO_DATE_FIELD', dateField: null, latest: null, reason: '没有日期字段，不能关联日期筛选', dimensions: [{ name: '部门', date: false, values: 21 }], ...more });
const item = (more = {}) => ({ id: 'c1', dataset: '1', type: 'bar', title: 't', dimensions: ['部门'], measures: [{ field: '记录数*', agg: 'count' }], dateFilter: true, ...more });
const why = (list, type) => list.find(t => t.type === type).why;

test('any field that is no date can be counted, once', () => {
  const b = block({
    measures: [field('记录数*', { agg: 'count' }), field('操作人_copy', { agg: 'count_distinct', number: false })],
    dimensions: [{ name: '操作时间', date: true, values: null }, { name: '操作人', date: false, values: 21 }, { name: '操作人ID', date: false, values: 21 }],
  });
  const { measures, counted } = measureChoices(b);
  assert.deepEqual(measures.map(m => m.name), ['记录数*', '操作人_copy']);
  assert.deepEqual(counted.map(m => [m.name, m.agg]), [['操作人ID', 'count_distinct']]);
  assert.deepEqual(aggChoices(counted[0]), ['count_distinct', 'count']);
});

test('the scope of a sentence travels as a field of the request', () => {
  assert.equal(requestScope(PAGE), undefined);
  assert.deepEqual(requestScope(scopeOf('dataset:900')), { datasetId: '900' });
  assert.deepEqual(requestScope(scopeOf('chart:c3')), { chartId: 'c3' });
  for (const key of ['', 'dataset:900', 'chart:c3']) assert.equal(scopeKey(scopeOf(key)), key);
});

test('chart types the data cannot carry are greyed out with the reason', () => {
  const many = typeChoices(item(), block());
  assert.equal(why(many, 'pie-donut'), '「部门」有 20 个以上，环形图看不清');
  assert.equal(why(many, 'line'), null);
  assert.equal(why(typeChoices(item({ dimensions: ['终端'] }), block()), 'pie-donut'), null);
  // From a trend the server picks a small category; without one there is nothing to pick.
  assert.equal(why(typeChoices(item({ type: 'line', dimensions: ['操作时间'] }), block()), 'pie'), null);
  assert.match(why(typeChoices(item({ type: 'indicator', dimensions: [] }), undated()), 'pie'), /没有不超过 6 个分类/);
  assert.equal(why(typeChoices(item({ type: 'indicator', dimensions: [] }), undated({ complete: false })), 'pie'), null);
  const none = typeChoices(item(), undated());
  assert.match(why(none, 'area'), /没有日期字段/);
  assert.equal(why(none, 'bar'), null);
  assert.equal(none.length, CHART_TYPES.length);
});

test('numbers are only offered ways of counting that mean something', () => {
  assert.deepEqual(aggChoices(field('记录数*', { agg: 'count' })), ['count']);
  assert.deepEqual(aggChoices(field('用户ID', { agg: 'count_distinct', id: true })), ['count_distinct', 'count']);
  assert.ok(!aggChoices(field('转化率', { agg: 'avg', ratio: true })).includes('sum'));
  assert.deepEqual(aggChoices(field('公式', { fixed: true })), []);
  assert.deepEqual(aggChoices(undefined), []);
});

test('trends group by dates, shares by categories; top n only where there are more', () => {
  assert.deepEqual(groupChoices('line', block()).map(d => d.name), ['操作时间']);
  assert.deepEqual(groupChoices('pie', block()).map(d => d.name), ['部门', '终端']);
  assert.equal(groupChoices('indicator', block()).length, 0);
  assert.equal(limitChoices(item({ type: 'line', dimensions: ['操作时间'] }), block()), null);
  assert.deepEqual(limitChoices(item(), block()).map(l => l.why), [null, null, null]);
  assert.deepEqual(limitChoices(item({ dimensions: ['终端'] }), block()).map(l => l.why), ['「终端」只有 3 个', '「终端」只有 3 个', null]);
  assert.ok(limitChoices(item({ limit: 8 }), block()).some(l => l.limit === 8));
});

test('the date card says for each dataset how many charts follow the filter, or why none can', () => {
  assert.equal(dateRow(block(), [item(), item({ id: 'c2', dateFilter: false })]).text, '1/2 张图关联');
  assert.deepEqual(dateRow(undated(), [item()]), { mark: 'none', text: '没有日期字段，不能关联日期筛选', linked: 1, total: 1 });
  assert.equal(dateRow(block(), []).text, '还没加图');
  assert.equal(dateRow(block({ dateState: 'CREATED_ONLY', reason: '看的是累计总数；关联后变成所选时间内新增的' }), [item({ dateFilter: false })]).text, '看的是累计总数；关联后变成所选时间内新增的');
  const stale = dateRow(block({ dateState: 'STALE', reason: '数据只到 2026-10-01，关联后可能没有数据' }), [item()]);
  assert.equal(stale.mark, 'warn');
  assert.match(stale.text, /^1\/1 张图关联，但数据只到 2026-10-01/);
  assert.match(dateRow(block(), [item()], false).text, /已关闭/);
});

test('the default period shows as one of the choices, also one set in words', () => {
  const p = more => ({ enabled: true, recent: null, includeToday: null, unit: 'day', preset: null, from: null, to: null, ...more });
  assert.equal(periodChoice(p({ recent: 30 })).key, 'd30');
  assert.deepEqual(PERIODS.map(c => c.label), ['近 7 天', '近 30 天']);
  // Older pages may open with something else: it is shown, but no longer on offer.
  assert.equal(periodChoice(p({ preset: 'lastMonth' })).key, 'other');
  assert.deepEqual(periodChoice(p({ recent: 14 })), { key: 'other', label: '近 14 天' });
  assert.equal(periodChoice(p({ from: '2026-12-01', to: '2026-12-07' })).label, '2026-12-01 至 2026-12-07');
  assert.deepEqual(periodChoice(p({ recent: 12, unit: 'month' })), { key: 'other', label: '近 12 个月' });
});

test('a chart can be split by a small category, and says why not otherwise', () => {
  const b = block({ dimensions: [{ name: '操作时间', date: true, values: null }, { name: '部门', date: false, values: 12 }, { name: '终端', date: false, values: 3 }] });
  assert.deepEqual(splitChoices(item(), b).fields.map(d => d.name), ['终端']);
  assert.equal(splitChoices(item(), b).why, null);
  assert.equal(splitChoices(item({ type: 'pie' }), b), null);
  assert.match(splitChoices(item({ measures: [{ field: 'a' }, { field: 'b' }] }), b).why, /几个指标/);
  assert.match(splitChoices(item({ measures: [{ field: 'a', compare: 'mom' }] }), b).why, /环比/);
  assert.match(splitChoices(item(), block()).note, /最多的 10 个/);
  assert.equal(splitChoices(item(), block()).why, null);
  const split = item({ type: 'bar-stack', series: '终端' });
  assert.equal(limitChoices(split, b), null);
  assert.equal(typeChoices(split, b).find(t => t.type === 'bar').why, null);
  assert.deepEqual(groupChoices('area-stack', b).map(d => d.name), ['操作时间']);
});

test('changes are offered for one measure over days, months or years', () => {
  const trend = item({ type: 'line', dimensions: ['操作时间'], granularity: 'month' });
  assert.equal(compareWhy(trend, block()), null);
  assert.equal(compareWhy(item(), block()), undefined);
  assert.match(compareWhy({ ...trend, granularity: 'week' }, block()), /按周/);
  assert.match(compareWhy({ ...trend, series: '终端' }, block()), /拆分/);
  const change = { ...trend, measures: [{ field: '记录数*', compare: 'mom' }] };
  assert.match(granularityWhy('quarter', change, block()), /环比/);
  assert.equal(granularityWhy('week', trend, block()), null);
  assert.match(granularityWhy('day', trend, block({ dateState: 'MONTHLY' })), /每月只有一条/);
});

test('a chart follows the page, has days of its own, or shows everything', () => {
  const other = { field: '终端', op: 'in', values: ['PC'] };
  const own = item({ dateFilter: false, filter: [other, { field: '操作时间', op: 'recent', values: ['7'] }] });
  assert.equal(timeOf(item()), 'page');
  assert.equal(timeOf(own), '7');
  assert.equal(timeOf(item({ dateFilter: false })), 'all');
  assert.deepEqual(timeChange(own, 'page', '操作时间'), { dateFilter: true });
  assert.deepEqual(timeChange(own, 'all', '操作时间'), { filter: [other], dateFilter: false });
  assert.deepEqual(timeChange(own, '30', '操作时间'), { filter: [other, { field: '操作时间', op: 'recent', values: ['30'] }] });
  assert.equal(filterText(own.filter[1]), '近 7 天');
  assert.equal(filterText(other), '终端：PC');
  assert.equal(filterText({ field: '部门', op: 'not_in', values: ['a', 'b', 'c', 'd'] }), '部门：除了 a、b、c 等 4 个');
});

test('the picker tells the three kinds of datasets apart', () => {
  assert.deepEqual(profileText(block()), { text: '100 行 · 2026-01-01 至 2026-12-24', tone: 'ok' });
  assert.deepEqual(profileText(undated()), { text: '100 行 · 没有日期字段', tone: 'plain' });
  assert.deepEqual(profileText(block({ dateState: 'STALE', latest: '2026-10-01' })), { text: '100 行 · 数据只到 2026-10-01', tone: 'warn' });
  assert.match(profileText(block({ complete: false, rows: null, dates: [{ field: '操作时间', earliest: null, latest: null }] })).text, /正在查/);
});

test('charts without data are counted as worth a look, not as fine', () => {
  const columns = [{ label: '日期', role: 'dimension' }, { label: '次数', role: 'measure' }];
  const chart = (type, rows, more = {}) => ({ viewId: 'v', type, title: 't', columns, rows, ...more });
  assert.equal(chartState(undefined), 'pending');
  assert.equal(chartState(chart('bar', [])), 'empty');
  assert.equal(chartState(chart('line', [['a', 1], ['b', 2]])), 'few');
  assert.equal(chartState(chart('bar', [['a', 1]])), 'ok');
  assert.equal(chartState({ viewId: 'v', type: 'indicator', title: 't', columns: [columns[1]], rows: [[null]] }), 'empty');
  assert.equal(chartState(chart('bar', [], { error: 'x' })), 'error');
  assert.deepEqual(pageState(['ok', 'pending']), { text: '正在取数 1/2', tone: 'plain' });
  assert.deepEqual(pageState(['ok', 'empty', 'error']), { text: '2 张图需要看一下', tone: 'warn' });
  assert.deepEqual(pageState(['ok', 'ok']), { text: '2 张图都有数据', tone: 'ok' });
});

test('the finished dashboard is listed in page order and charts move among their own kind', () => {
  const chart = (id, type, datasetId, x, y) => ({ id, type, title: id, dataset: 'd', datasetId, dimensions: [], measures: [], position: { x, y, width: 1, height: 1 } });
  const items = builtItems([chart('b', 'bar', '1', 1, 9), chart('k2', 'indicator', '2', 20, 1), chart('k1', 'indicator', '1', 1, 1), chart('a', 'line', '1', 1, 5), chart('z', 'bar', '2', 1, 20)]);
  assert.deepEqual(items.map(i => i.id), ['k1', 'k2', 'a', 'b', 'z']);
  assert.equal(items[0].dateFilter, false);
  assert.equal(neighbour(items, 'k1', 1), 'k2');
  assert.equal(neighbour(items, 'a', 1), 'b');
  assert.equal(neighbour(items, 'b', 1), null);
  assert.equal(neighbour(items, 'a', -1), null);
  assert.deepEqual(editedResult({ dashboardName: 'x', changed: ['「A」：前 5'], added: ['B'], removed: ['C'], notes: [] }).ok, ['「A」：前 5', '加了「B」', '删了「C」']);
});

test('outline requests carry the version on screen, and a conflict can be told from other refusals', async t => {
  const storage = { getItem: () => null, setItem() {}, removeItem() {} };
  for (const [name, value] of [['fetch', undefined], ['localStorage', storage], ['sessionStorage', storage], ['window', { location: new URL('http://localhost/dataease-studio') }]]) {
    const previous = Object.getOwnPropertyDescriptor(globalThis, name);
    t.after(() => { if (previous) Object.defineProperty(globalThis, name, previous); else delete globalThis[name]; });
    Object.defineProperty(globalThis, name, { configurable: true, writable: true, value });
  }
  const calls = [];
  globalThis.fetch = async (url, init) => { calls.push([init?.method ?? 'GET', String(url).replace(/^.*\/api\/dataease\/sessions/, ''), init?.body ? JSON.parse(init.body) : null]); return new Response('{}', { status: 200 }); };
  await startDataEaseOutline('a/b', 'rules', '900');
  await editDataEaseOutline('c1', 7, { remove: ['c3'] });
  await undoDataEaseOutline('c1', 8);
  await buildDataEaseDashboard('c1', 9);
  await editDataEaseDashboard('c1', { remove: ['1'] });
  await renderDataEaseOutline('c1', { from: '2026-12-01', to: '2026-12-07' });
  await dataEaseAsks('c1', requestScope(PAGE));
  await dataEaseAsks('c1', requestScope(scopeOf('chart:c3')));
  assert.deepEqual(calls, [
    ['POST', '/a%2Fb/outline', { mode: 'rules', datasetId: '900' }],
    ['PATCH', '/c1/outline', { version: 7, edit: { remove: ['c3'] } }],
    ['PATCH', '/c1/outline', { version: 8, undo: true }],
    ['POST', '/c1/build', { version: 9 }],
    ['POST', '/c1/edits', { remove: ['1'] }],
    ['GET', '/c1/outline/render?from=2026-12-01&to=2026-12-07', null],
    ['GET', '/c1/asks', null],
    ['GET', '/c1/asks?chartId=c3', null],
  ]);
  globalThis.fetch = async () => new Response(JSON.stringify({ message: '大纲刚刚在别处改过' }), { status: 409 });
  await assert.rejects(editDataEaseOutline('c1', 7, {}), e => e instanceof DataEaseError && e.status === 409 && /别处改过/.test(e.message));
  assert.equal(dataEaseEditUrl('https://x/dataease', '12'), 'https://x/dataease/#/dashboard?resourceId=12');
});

test('a new layout keeps the data of charts that would show the same', () => {
  const chart = (viewId, more) => ({ id: viewId, kind: 'chart', x: 1, y: 1, w: 36, h: 12, chart: { viewId, type: 'bar', title: viewId, ...more } });
  const shown = { blocks: [
    chart('a', { key: 'k1', rows: [['x', 1]], columns: [{ label: 'x', role: 'dimension' }], total: 1 }),
    chart('b', { key: 'k2', rows: [['y', 2]], lineValues: { '7|avg': 2 } }),
    chart('c', { key: 'k3', error: '读取失败', rows: [] }),
  ] };
  const next = { theme: 'dark', blocks: [
    chart('a', { key: 'k1', pending: true, colors: ['#fff'] }), chart('b', { key: 'other', pending: true }), chart('c', { key: 'k3', pending: true }),
    { id: 't', kind: 'text', x: 1, y: 1, w: 72, h: 2, text: '标题' },
  ] };
  const got = keepData(next, shown);
  assert.equal(got.theme, 'dark');
  assert.deepEqual(got.blocks[0].chart, { viewId: 'a', type: 'bar', title: 'a', key: 'k1', pending: false, colors: ['#fff'], columns: [{ label: 'x', role: 'dimension' }], rows: [['x', 1]], total: 1 });
  assert.equal(got.blocks[1].chart.pending, true, 'another question is asked again');
  assert.equal(got.blocks[2].chart.pending, true, 'a failed read is tried again');
  assert.equal(got.blocks[3], next.blocks[3]);
  assert.deepEqual(keepData(next, null).blocks, next.blocks);
  const lined = keepData({ blocks: [chart('b', { key: 'k2', pending: true, lines: [{ name: '平均', key: '7|avg' }] })] }, shown).blocks[0].chart;
  assert.deepEqual([lined.lineValues, lined.lines.length, lined.pending], [{ '7|avg': 2 }, 1, false]);
});

test('numbers are read the way people type them', () => {
  for (const [text, value] of [['2000', 2000], ['2,000', 2000], ['2，000', 2000], ['50万', 500000], ['1.1万', 11000], ['1.5 亿', 150000000], ['60%', 0.6], ['-3.5', -3.5], ['', null], [' ', null]])
    assert.equal(typedNumber(text), value, text);
  for (const text of ['很多', '12a', '1.2.3', '万']) assert.equal(typedNumber(text), undefined, text);
});

test('an axis is set end by end and goes back to its own scale when both are gone', () => {
  assert.deepEqual(axisChange(null, 'max', 2000), { max: 2000 });
  assert.deepEqual(axisChange({ min: 0, max: 2000 }, 'max', 3000), { min: 0, max: 3000 });
  assert.deepEqual(axisChange({ min: null, max: 2000 }, 'max', null), {});
});

test('one average per axis', () => {
  const measures = [{ field: '访问编号', agg: 'count', label: '访问次数' }, { field: '用户编号', agg: 'count_distinct' }];
  const reading = average => ({ axis: null, axisRight: null, extremes: false, average, targets: [] });
  assert.deepEqual(averageChange(item({ measures }), '用户编号'), ['用户编号']);
  assert.deepEqual(averageChange(item({ measures, reading: reading(['访问次数']) }), '用户编号'), ['用户编号']);
  assert.deepEqual(averageChange(item({ measures, type: 'chart-mix', reading: reading(['访问次数']) }), '用户编号'), ['访问次数', '用户编号']);
  assert.deepEqual(averageChange(item({ measures, reading: reading(['访问次数']) }), '访问次数'), []);
  // Outlines from before there were reading aids have none.
  assert.deepEqual(readingOf(item()).targets, []);
});

test('a second axis needs a trend of exactly two numbers', () => {
  const two = [{ field: '记录数*', agg: 'count' }, { field: '操作人', agg: 'count_distinct' }];
  const trend = more => item({ dimensions: ['操作时间'], measures: two, ...more });
  assert.equal(why(typeChoices(trend(), block()), 'chart-mix'), null);
  for (const more of [{ dimensions: ['部门'] }, { measures: two.slice(0, 1) }, { series: '终端' }]) assert.match(why(typeChoices(trend(more), block()), 'chart-mix'), /正好 2 个指标/);
  assert.deepEqual(groupChoices('chart-mix', block()).map(d => d.name), ['操作时间']);
  assert.equal(compareWhy(trend({ type: 'chart-mix' }), block()), undefined);
});

const trend = (more = {}) => item({ type: 'indicator-trend', dimensions: ['操作时间'], granularity: 'day', trend: { value: 'latest', compares: ['day_mom', 'month_yoy'] }, ...more });

test('key figures with their trend go by dates and offer what they can be compared with', () => {
  assert.match(why(typeChoices(item(), undated()), 'indicator-trend'), /没有日期字段/);
  assert.equal(why(typeChoices(item(), block()), 'indicator-trend'), null);
  assert.deepEqual(groupChoices('indicator-trend', block()).map(d => d.name), ['操作时间']);
  assert.match(granularityWhy('week', trend(), block()), /没有按周、按季的对比/);
  assert.equal(granularityWhy('month', trend(), block()), null);
  assert.equal(splitChoices(trend(), block()), null);
  assert.equal(compareWhy(trend(), block()), undefined);
  assert.equal(limitChoices(trend(), block()), null);

  const label = (i, on = true) => trendValues(i, on).map(v => v.label);
  assert.deepEqual(label(trend()), ['最新一天', '所选时间合计']);
  assert.deepEqual(label(trend(), false), ['最新一天', '全部时间合计']);
  assert.deepEqual(label(trend({ granularity: 'month', dateFilter: false })), ['最新一个月', '全部时间合计']);
  assert.deepEqual(label(trend({ dateFilter: false, filter: [{ field: '操作时间', op: 'recent', values: ['7'] }] })), ['最新一天', '近 7 天合计']);

  const cells = { compares: [{ kind: 'day_mom', label: '日环比' }, { kind: 'month_yoy', label: '月同比' }, { kind: 'year_yoy', label: '年同比' }], most: 2 };
  assert.deepEqual(trendCompares(trend(), 'day_mom', cells), ['month_yoy']);
  // No room for a third: it takes the place of the last one.
  assert.deepEqual(trendCompares(trend(), 'year_yoy', cells), ['day_mom', 'year_yoy']);
  assert.deepEqual(trendCompares(trend({ trend: { value: 'latest', compares: ['month_yoy'] } }), 'day_mom', cells), ['day_mom', 'month_yoy']);
  assert.deepEqual(trendCompares(trend({ trend: { value: 'latest', compares: [] } }), 'day_mom', cells), ['day_mom']);
});

test('key figures keep their data in a new layout, move among each other, and are empty without a last day', () => {
  const chart = { viewId: 'c1', type: 'indicator-trend', title: 't', key: 'k', columns: [{ label: '操作时间', role: 'dimension' }, { label: '次数', role: 'measure' }], rows: [['2026-12-22', 1], ['2026-12-23', 2], ['2026-12-24', 3]], cells: [{ compares: [], late: true }] };
  const page = c => ({ id: 'd', name: 'n', columns: 72, background: '', range: null, blocks: [{ id: 'c1', kind: 'chart', x: 1, y: 1, w: 72, h: 10, chart: c }] });
  const kept = keepData(page({ viewId: 'c1', type: 'indicator-trend', title: 'new', key: 'k', pending: true }), page(chart)).blocks[0].chart;
  assert.deepEqual([kept.title, kept.pending, kept.cells, kept.rows], ['new', false, chart.cells, chart.rows]);
  assert.equal(chartState(chart), 'ok');
  assert.equal(chartState({ ...chart, rows: [['2026-12-24', 3]] }), 'few');
  assert.equal(chartState({ ...chart, rows: [['2026-12-22', 1], ['2026-12-23', 2], ['2026-12-24', null]] }), 'empty');
  const list = [trend({ id: 'a' }), item({ id: 'b', dataset: '2', type: 'indicator', dimensions: [] }), item({ id: 'c' })];
  assert.equal(neighbour(list, 'a', 1), 'b');
  assert.equal(neighbour(list, 'c', -1), null);
  assert.deepEqual(builtItems([{ id: 'v', type: 'indicator-trend', title: 't', dataset: 'x', datasetId: '1', dimensions: [], measures: [], trend: { value: 'total', compares: [] }, position: { x: 1, y: 1, width: 1, height: 1 } }])[0].trend, { value: 'total', compares: [] });
});

test('sentences are listed by kind, searched, and their gap found', () => {
  const all = [{ ability: 'type', kind: '图和数据', say: '换成折线图', edit: {} }, { ability: 'average', kind: '读数', say: '加平均线', why: '没有坐标轴' }, { ability: 'target', kind: '读数', say: '加一条目标线，数值是 ___' }];
  assert.deepEqual(askKinds(all, '').map(k => [k.kind, k.asks.length]), [['图和数据', 1], ['读数', 2]]);
  assert.deepEqual(askKinds(all, ' 目标 ').flatMap(k => k.asks.map(a => a.ability)), ['target']);
  assert.deepEqual(askKinds(all, '没有这种'), []);
  assert.deepEqual(slotOf(all[2].say), [11, 14]);
  assert.equal(all[2].say.slice(...slotOf(all[2].say)), '___');
  assert.equal(slotOf('加平均线'), null);
});

test('what was left out is kept apart from what was done', () => {
  const r = editedResult({ dashboardName: 'd', changed: ['「a」：标出最高和最低'], added: [], removed: [], notes: ['纵轴放宽'], refused: ['加不了平均线'] });
  assert.deepEqual(r, { ok: ['「a」：标出最高和最低', '纵轴放宽'], no: ['加不了平均线'] });
  assert.deepEqual(refusals('{"changed":[],"refused":["a","b"]}'), ['a', 'b']);
  for (const text of ['{"changed":[]}', 'error: 失败', '']) assert.deepEqual(refusals(text), []);
});
