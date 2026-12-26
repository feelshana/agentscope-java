/**
 * What the outline panel offers and says. The server decides what is possible; these helpers only
 * grey out what it would refuse anyway and put the state of a dataset or chart into words.
 */
import type {
  ChartUpdate, DashboardEdited, DataEaseAsk, DataEaseChart, DatasetProfile, DeChartData, DeRender, OutlineAxis, OutlineBlock, OutlineDimension,
  OutlineField, OutlineFilter, OutlineItem, OutlinePeriod, OutlineReading, PageLayout, PageTheme, TrendCells, TrendValue,
} from '../api/dataease';
import { DUAL, TREND, chartKind, indicator } from './deChart';

/** What the next words are about: the whole page, one dataset, or one chart. */
export type Scope = { kind: 'page' } | { kind: 'dataset'; id: string } | { kind: 'chart'; id: string };
export const PAGE: Scope = { kind: 'page' };

export const scopeKey = (s: Scope): string => (s.kind === 'page' ? '' : `${s.kind}:${s.id}`);

export function scopeOf(key: string): Scope {
  const at = key.indexOf(':');
  const kind = key.slice(0, at);
  return kind === 'dataset' || kind === 'chart' ? { kind, id: key.slice(at + 1) } : PAGE;
}

/** The scope as the chat request carries it; the server refuses changes outside of it. */
export function requestScope(s: Scope): { chartId?: string; datasetId?: string } | undefined {
  if (s.kind === 'chart') return { chartId: s.id };
  return s.kind === 'dataset' ? { datasetId: s.id } : undefined;
}

export type ChartIcon = 'number' | 'trend' | 'bars' | 'rank' | 'pie' | 'table' | 'dual' | 'cells';
export const CHART_TYPES: { type: string; label: string; icon: ChartIcon }[] = [
  { type: 'indicator', label: '指标卡', icon: 'number' },
  { type: TREND, label: '指标趋势', icon: 'cells' },
  { type: 'line', label: '折线', icon: 'trend' },
  { type: 'area', label: '面积', icon: 'trend' },
  { type: 'bar', label: '柱状', icon: 'bars' },
  { type: DUAL, label: '双轴', icon: 'dual' },
  { type: 'bar-horizontal', label: '排行', icon: 'rank' },
  { type: 'pie-donut', label: '环形', icon: 'pie' },
  { type: 'pie', label: '饼图', icon: 'pie' },
  { type: 'table-normal', label: '汇总表', icon: 'table' },
  { type: 'table-info', label: '明细表', icon: 'table' },
];
/** Types that show the plain one split into parts. */
const SPLIT: Record<string, string> = { 'bar-stack': 'bar', 'bar-group': 'bar', 'bar-stack-horizontal': 'bar-horizontal', 'area-stack': 'area' };
/** The type a chart looks like, split or not. */
export const plainType = (type: string) => SPLIT[type] ?? type;
const PIES = ['pie', 'pie-donut'];
const TRENDS = ['line', 'area'];
/** More slices than this cannot be told apart; same limit as the server's. */
const PIE_VALUES = 6;
/** The server stops counting here. */
const MANY = 21;

export const chartIcon = (type: string): ChartIcon | null => CHART_TYPES.find(t => t.type === plainType(type))?.icon ?? null;
export const isTable = (type: string) => type === 'table-normal' || type === 'table-info';
export const valuesText = (n: number) => (n >= MANY ? '20 个以上' : `${n} 个`);

export interface TypeChoice { type: string; label: string; why: string | null }

/** Chart types for one chart; the ones its data cannot carry come with the reason. */
export function typeChoices(item: OutlineItem, block: OutlineBlock): TypeChoice[] {
  const group = block.dimensions.find(d => d.name === item.dimensions[0]);
  const category = item.type !== 'table-info' && group && !group.date ? group : null;
  const small = block.dimensions.some(d => !d.date && d.values !== null && d.values >= 2 && d.values <= PIE_VALUES);
  return CHART_TYPES.map(({ type, label }) => {
    let why: string | null = null;
    if (type === plainType(item.type)) return { type, label, why };
    if (type === DUAL) {
      if (!isDated(item, block) || item.series || item.measures.length !== 2 || item.measures.some(m => m.compare)) why = '双轴要按时间画，正好 2 个指标，不拆分、不看环比';
    } else if ((TRENDS.includes(type) || type === TREND) && block.dateState === 'NO_DATE_FIELD') why = '没有日期字段，画不了趋势';
    else if (PIES.includes(type)) {
      if (category) {
        if (category.values !== null && category.values > PIE_VALUES) why = `「${category.name}」有 ${valuesText(category.values)}，环形图看不清`;
      } else if (block.complete && !small) why = `没有不超过 ${PIE_VALUES} 个分类的字段，画不成环形图`;
    }
    return { type, label, why };
  });
}

export const AGG_LABELS: Record<string, string> = {
  sum: '求和', avg: '平均', max: '最大', min: '最小', count: '计数', count_distinct: '去重计数',
};

/** Ways to count a field that mean something; none for a field that brings its own formula. */
export function aggChoices(field: OutlineField | undefined): string[] {
  if (!field || field.fixed) return [];
  if (field.agg === 'count') return ['count'];
  if (!field.number || field.id) return ['count_distinct', 'count'];
  return field.ratio ? ['avg', 'max', 'min'] : ['sum', 'avg', 'max', 'min', 'count_distinct'];
}

/**
 * What a chart can add up or count: the measures, then the dimensions, which can only be counted.
 * A dimension with a measure of its own for that ("操作人_copy") is counted through it.
 */
export function measureChoices(block: OutlineBlock): { measures: OutlineField[]; counted: OutlineField[] } {
  const known = new Set(block.measures.map(m => m.name));
  return {
    measures: block.measures,
    counted: block.dimensions.filter(d => !d.date && !known.has(d.name) && !known.has(`${d.name}_copy`))
      .map(d => ({ name: d.name, agg: 'count_distinct', number: false, id: false, ratio: false, fixed: false })),
  };
}

/** What a chart of this type can be grouped by. */
export function groupChoices(type: string, block: OutlineBlock): OutlineDimension[] {
  if (type === 'indicator') return [];
  if (type === DUAL || type === TREND || TRENDS.includes(plainType(type))) return block.dimensions.filter(d => d.date);
  if (plainType(type) === 'bar') return block.dimensions;
  return block.dimensions.filter(d => !d.date);
}

export const isDated = (item: OutlineItem, block: OutlineBlock) =>
  item.type !== 'table-info' && !!block.dimensions.find(d => d.name === item.dimensions[0])?.date;

/** "Top n" choices for a chart by category; null when the chart has no such setting. */
export function limitChoices(item: OutlineItem, block: OutlineBlock): { limit: number; label: string; why: string | null }[] | null {
  // Of a split chart the first few are a condition on its groups, listed with the others.
  if (!item.dimensions.length || item.type === 'table-info' || item.series || isDated(item, block)) return null;
  const values = block.dimensions.find(d => d.name === item.dimensions[0])?.values ?? null;
  const few = (n: number) => (values !== null && values < MANY && values <= n ? `「${item.dimensions[0]}」只有 ${values} 个` : null);
  const out = [5, 10].map(n => ({ limit: n, label: `前 ${n}`, why: few(n) }));
  if (item.limit && item.limit !== 5 && item.limit !== 10) out.push({ limit: item.limit, label: `前 ${item.limit}`, why: null });
  return [...out, { limit: 0, label: '全部', why: null }];
}

// ---- split, comparison, conditions ----

/** More parts than this cannot be told apart; more groups than that do not fit. Same limits as the server's. */
const PARTS = 8;
const GROUPS = 30;

export const THEMES: { id: PageTheme; label: string }[] = [
  { id: 'light', label: '简洁白' }, { id: 'blue', label: '商务蓝' }, { id: 'dark', label: '深色' },
];
export const LAYOUTS: { id: PageLayout; label: string; hint: string }[] = [
  { id: 'overview', label: '总览', hint: '两张图一排' },
  { id: 'trend', label: '趋势', hint: '每个区块的第一张趋势图占整行' },
  { id: 'ranking', label: '排名', hint: '每个区块的第一张排行图占左半边' },
];

/** A new layout of the page with the data already on screen, for charts that would show the same. */
export function keepData(next: DeRender, shown: DeRender | null): DeRender {
  const had = new Map((shown?.blocks ?? []).flatMap(b => (b.chart?.key && b.chart.rows && !b.chart.error ? [[b.chart.key, b.chart] as const] : [])));
  return {
    ...next,
    blocks: next.blocks.map(b => {
      const same = b.chart?.pending && b.chart.key ? had.get(b.chart.key) : undefined;
      if (!same) return b;
      return { ...b, chart: { ...b.chart!, pending: false, columns: same.columns, rows: same.rows, total: same.total, ...(same.cells ? { cells: same.cells } : {}), ...(same.lineValues ? { lineValues: same.lineValues } : {}) } };
    }),
  };
}

/** Fields a chart can be split by, why it cannot be, and what to expect; null when this type cannot be split at all. */
export function splitChoices(item: OutlineItem, block: OutlineBlock): { fields: OutlineDimension[]; why: string | null; note: string | null } | null {
  if (!['bar', 'bar-horizontal', 'line', 'area'].includes(plainType(item.type))) return null;
  const fields = block.dimensions.filter(d => !d.date && !item.dimensions.includes(d.name) && d.values !== null && d.values >= 2 && d.values <= PARTS);
  if (item.series) return { fields, why: null, note: null };
  const why = item.measures.length > 1 ? '有几个指标时不能再拆分'
    : item.measures.some(m => m.compare) ? '看环比、同比时不能再拆分'
      : !fields.length ? `没有不超过 ${PARTS} 个分类的其他字段` : null;
  const group = isDated(item, block) ? null : block.dimensions.find(d => d.name === item.dimensions[0]);
  return { fields, why, note: group?.values && group.values >= MANY ? `「${group.name}」有 ${valuesText(group.values)}，拆分后超过 ${GROUPS} 个时，只看现在最多的 10 个` : null };
}

export const COMPARES = [['', '原值'], ['mom', '环比'], ['yoy', '同比']] as const;

/** Whether a chart can show a change, or why not; null when it is no chart over time. */
export function compareWhy(item: OutlineItem, block: OutlineBlock): string | null | undefined {
  if (!isDated(item, block) || !['line', 'area', 'bar', 'table-normal'].includes(plainType(item.type))) return undefined;
  if (item.series) return '拆分后不能看环比、同比';
  if (item.measures.length > 1 && item.type !== 'table-normal') return '只有 1 个指标时才能看环比、同比';
  return item.granularity === 'week' || item.granularity === 'quarter' ? '按周、按季不能看环比、同比' : null;
}

export const GRANULARITY = [['day', '按天'], ['week', '按周'], ['month', '按月'], ['quarter', '按季'], ['year', '按年']] as const;

export function granularityWhy(value: string, item: OutlineItem, block: OutlineBlock): string | null {
  if (item.type === TREND && (value === 'week' || value === 'quarter')) return '指标趋势图没有按周、按季的对比，请用折线图看';
  if (block.dateState === 'MONTHLY' && (value === 'day' || value === 'week')) return '每月只有一条数据';
  return (value === 'week' || value === 'quarter') && item.measures.some(m => m.compare) ? '按周、按季不能看环比、同比' : null;
}

const opOf = (f: OutlineFilter) => f.op || 'in';
export const isDays = (f: OutlineFilter) => opOf(f) === 'recent';
/** The days a chart is fixed to, whatever the page shows; null when it is not. */
export const ownDays = (item: OutlineItem): string | null => item.filter?.find(isDays)?.values[0] ?? null;

/** A condition in words. */
export function filterText(f: OutlineFilter): string {
  const values = f.values.length > 3 ? `${f.values.slice(0, 3).join('、')} 等 ${f.values.length} 个` : f.values.join('、');
  switch (opOf(f)) {
    case 'recent': return `近 ${values} 天`;
    case 'not_in': return `${f.field}：除了 ${values}`;
    case 'contains': return `${f.field}：包含“${values}”`;
    case 'not_contains': return `${f.field}：不含“${values}”`;
    case 'not_empty': return `${f.field}：不为空`;
    case 'gt': return `${f.field} 大于 ${values}`;
    case 'ge': return `${f.field} 不小于 ${values}`;
    case 'lt': return `${f.field} 小于 ${values}`;
    case 'le': return `${f.field} 不大于 ${values}`;
    default: return `${f.field}：${values}`;
  }
}

/** Fields whose values can be picked for a condition. */
export const filterFields = (block: OutlineBlock) => block.dimensions.filter(d => !d.date);

export type TimeKey = 'page' | '7' | '30' | 'all';
/** What time a chart covers: the page's, its own last days, or everything. */
export const timeOf = (item: OutlineItem): TimeKey => (item.dateFilter ? 'page' : ((ownDays(item) as TimeKey | null) ?? 'all'));

export function timeChange(item: OutlineItem, key: TimeKey, dateField: string): Omit<ChartUpdate, 'id'> {
  const rest = (item.filter ?? []).filter(f => !isDays(f));
  if (key === 'page') return { dateFilter: true };
  if (key === 'all') return ownDays(item) ? { filter: rest, dateFilter: false } : { dateFilter: false };
  return { filter: [...rest, { field: dateField, op: 'recent', values: [key] }] };
}

// ---- key figures with their trend ----

const LAST: Record<string, string> = { day: '最新一天', month: '最新一个月', year: '最新一年' };
/** What the big numbers can be; the total is that of the days the chart shows. */
export function trendValues(item: OutlineItem, filterOn: boolean): { value: TrendValue; label: string }[] {
  const time = timeOf(item);
  return [
    { value: 'latest', label: LAST[item.granularity ?? 'day'] ?? '最新' },
    { value: 'total', label: time === 'all' || (time === 'page' && !filterOn) ? '全部时间合计' : time === 'page' ? '所选时间合计' : `近 ${time} 天合计` },
  ];
}

/** Comparisons after a click on one; when there is no room for another it takes the last one's place. */
export function trendCompares(item: OutlineItem, kind: string, cells: TrendCells): string[] {
  const had = item.trend?.compares ?? [];
  const next = had.includes(kind) ? had.filter(k => k !== kind) : [...had.slice(0, cells.most - 1), kind];
  return cells.compares.map(c => c.kind).filter(k => next.includes(k));
}

// ---- reading aids ----

const PLAIN: OutlineReading = { axis: null, axisRight: null, extremes: false, average: [], targets: [] };
export const readingOf = (item: OutlineItem): OutlineReading => item.reading ?? PLAIN;
/** What the lines and axes call a measure, the same way the server does. */
export const measureKey = (m: OutlineItem['measures'][number]) => (m.label || m.field).trim();

/** A number as people type it: 2,000、50万、1.5亿、60%; null for nothing, undefined for no number. */
export function typedNumber(text: string): number | null | undefined {
  const t = text.replace(/[,，\s]/g, '');
  if (!t) return null;
  const m = /^([+-]?\d+(?:\.\d+)?|[+-]?\.\d+)(万|亿|%|％)?$/.exec(t);
  if (!m) return undefined;
  const n = Number(m[1]);
  const v = m[2] === '万' ? n * 1e4 : m[2] === '亿' ? n * 1e8 : m[2] ? n / 100 : n;
  // 1.1万 is 11000, not 11000.000000000002.
  return Number(v.toPrecision(12));
}
export const numberText = (v: number | null | undefined): string => (v === null || v === undefined ? '' : v.toLocaleString('zh-CN', { maximumFractionDigits: 6 }));

/** One end of an axis set or taken away; the server finds the other end, and an empty axis its own scale. */
export function axisChange(axis: OutlineAxis | null | undefined, end: 'min' | 'max', value: number | null): OutlineAxis {
  const next = { ...(axis ?? {}), [end]: value };
  return Object.fromEntries(Object.entries(next).filter(([, v]) => v !== null && v !== undefined));
}

/** Averages after a click on one measure: a chart has one, a chart with two axes one for each. */
export function averageChange(item: OutlineItem, name: string): string[] {
  const had = readingOf(item).average;
  if (had.includes(name)) return had.filter(x => x !== name);
  return item.type === DUAL ? [...had, name] : [name];
}

// ---- what people can say ----

export const SLOT = '___';
/** Kinds in the order the server lists them. */
export function askKinds(all: DataEaseAsk[], query: string): { kind: string; asks: DataEaseAsk[] }[] {
  const q = query.trim().toLowerCase();
  const out: { kind: string; asks: DataEaseAsk[] }[] = [];
  for (const a of all) {
    if (q && !`${a.say} ${a.kind}`.toLowerCase().includes(q)) continue;
    const group = out.find(g => g.kind === a.kind);
    if (group) group.asks.push(a);
    else out.push({ kind: a.kind, asks: [a] });
  }
  return out;
}

/** What a tool of the assistant says it did not do. */
export function refusals(result: string): string[] {
  try {
    const no = (JSON.parse(result) as { refused?: unknown }).refused;
    return Array.isArray(no) ? no.map(String) : [];
  } catch {
    return [];
  }
}

/** Where the gap of a sentence is, to be typed over; null when there is none. */
export function slotOf(say: string): [number, number] | null {
  const at = say.indexOf(SLOT);
  return at < 0 ? null : [at, at + SLOT.length];
}

// ---- date filter ----

export type DateMark = 'on' | 'off' | 'none' | 'warn';
export interface DateRow { mark: DateMark; text: string; linked: number; total: number }

/** How a dataset stands to the page's date filter. */
export function dateRow(block: DatasetProfile, items: OutlineItem[], enabled = true): DateRow {
  const mine = items.filter(i => i.dataset === block.id);
  const linked = mine.filter(i => i.dateFilter).length;
  const row = (mark: DateMark, text: string): DateRow => ({ mark, text, linked, total: mine.length });
  if (block.dateState === 'NO_DATE_FIELD') return row('none', block.reason ?? '没有日期字段，不能关联日期筛选');
  if (!mine.length) return row('off', '还没加图');
  if (!enabled) return row('off', '日期筛选已关闭，显示全部数据');
  if (!linked) return row('off', block.reason ?? '没有图关联');
  const count = `${linked}/${mine.length} 张图关联`;
  return block.dateState === 'STALE' ? row('warn', `${count}，但${block.reason ?? '数据已停更'}`) : row('on', count);
}

export interface PeriodChoice { key: string; label: string; period: { recent: number } }
/** The periods a page can open with, both up to yesterday. */
export const PERIODS: PeriodChoice[] = [
  { key: 'd7', label: '近 7 天', period: { recent: 7 } },
  { key: 'd30', label: '近 30 天', period: { recent: 30 } },
];

/** The outline's default period as one of the choices, or in words when an older one has another. */
export function periodChoice(p: OutlinePeriod): { key: string; label: string } {
  const monthly = p.unit === 'month';
  const known = monthly || p.preset || p.from || p.includeToday ? undefined : PERIODS.find(c => c.period.recent === p.recent);
  if (known) return known;
  if (p.recent) return { key: 'other', label: `近 ${p.recent} ${monthly ? '个月' : '天'}` };
  if (p.from && p.to) return { key: 'other', label: `${p.from} 至 ${p.to}` };
  return { key: 'other', label: '原来设置的时间' };
}

/** One line about a dataset on the picker. */
export function profileText(p: DatasetProfile): { text: string; tone: 'ok' | 'warn' | 'plain' } {
  const rows = p.rows === null ? '' : `${p.rows.toLocaleString('zh-CN')} 行 · `;
  if (p.dateState === 'NO_DATE_FIELD') return { text: `${rows}没有日期字段`, tone: 'plain' };
  const date = p.dates.find(d => d.field === p.dateField);
  if (p.dateState === 'STALE') return { text: `${rows}数据只到 ${p.latest ?? '较早以前'}`, tone: 'warn' };
  if (date?.earliest && date.latest) return { text: `${rows}${date.earliest} 至 ${date.latest}`, tone: 'ok' };
  return { text: p.complete ? `${rows}有日期字段` : `${rows}正在查日期范围`, tone: p.complete ? 'ok' : 'plain' };
}

// ---- charts of the page ----

export type ChartState = 'pending' | 'ok' | 'empty' | 'few' | 'error';

/** Whether a chart, once read, shows something worth looking at. */
export function chartState(chart: DeChartData | undefined): ChartState {
  if (!chart || chart.pending) return 'pending';
  if (chart.error) return 'error';
  const rows = chart.rows ?? [];
  if (chartKind(chart.type) === 'indicator') return indicator(chart).raw === null ? 'empty' : 'ok';
  if (!rows.length) return 'empty';
  const at = (chart.columns ?? []).findIndex(c => c.role === 'dimension');
  const points = new Set(rows.map(r => r[Math.max(0, at)])).size;
  if (chart.type === TREND && rows[rows.length - 1].slice(1).every(v => v === null)) return 'empty';
  return (chart.type === DUAL || chart.type === TREND || TRENDS.includes(plainType(chart.type))) && points < 3 ? 'few' : 'ok';
}

export const STATE_TEXT: Record<ChartState, string> = {
  pending: '正在取数', ok: '有数据', empty: '当前时间范围内没有数据', few: '只有一两个点，看不出趋势', error: '取数失败',
};

export function pageState(states: ChartState[]): { text: string; tone: 'ok' | 'warn' | 'plain' } {
  const left = states.filter(s => s === 'pending').length;
  if (!states.length) return { text: '还没有图', tone: 'plain' };
  if (left) return { text: `正在取数 ${states.length - left}/${states.length}`, tone: 'plain' };
  const look = states.filter(s => s !== 'ok').length;
  return look ? { text: `${look} 张图需要看一下`, tone: 'warn' } : { text: `${states.length} 张图都有数据`, tone: 'ok' };
}

/** The finished dashboard's charts in the outline's words, in the order they stand on the page. */
export function builtItems(charts: DataEaseChart[]): OutlineItem[] {
  return [...charts]
    .sort((a, b) => a.position.y - b.position.y || a.position.x - b.position.x)
    .map(c => ({
      id: c.id, dataset: c.datasetId, type: c.type, title: c.title, dimensions: c.dimensions, measures: c.measures,
      sort: c.sort, limit: c.limit, granularity: c.granularity, dateFilter: c.dateFilter === true,
      series: c.series, filter: c.filter ?? [], reading: c.reading, trend: c.trend, note: c.note,
    }));
}

const isKey = (item: OutlineItem) => item.type === 'indicator' || item.type === TREND;
/** The chart this one would trade places with: key figures among themselves, others in their block. */
export function neighbour(items: OutlineItem[], id: string, step: -1 | 1): string | null {
  const item = items.find(i => i.id === id);
  if (!item) return null;
  const key = isKey(item);
  const peers = items.filter(i => isKey(i) === key && (key || i.dataset === item.dataset));
  return peers[peers.indexOf(item) + step]?.id ?? null;
}

// ---- what a change did ----

export interface Result { ok: string[]; no: string[] }

export function editedResult(e: DashboardEdited): Result {
  return {
    ok: [...(e.changed ?? []), ...(e.added ?? []).map(t => `加了「${t}」`), ...(e.removed ?? []).map(t => `删了「${t}」`), ...(e.notes ?? [])],
    no: e.refused ?? [],
  };
}
