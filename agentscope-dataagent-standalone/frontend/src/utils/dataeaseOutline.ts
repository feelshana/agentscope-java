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

export type ChartIcon = 'number' | 'trend' | 'bars' | 'rank' | 'pie' | 'table' | 'dual' | 'cells' | 'area' | 'ring' | 'list';
/** Under the names they have in self-report's editor, so that both mean the same. */
export const CHART_TYPES: { type: string; label: string; icon: ChartIcon }[] = [
  { type: 'indicator', label: '指标卡', icon: 'number' },
  { type: TREND, label: '指标趋势图', icon: 'cells' },
  { type: 'line', label: '基础折线图', icon: 'trend' },
  { type: 'area', label: '面积图', icon: 'area' },
  { type: 'bar', label: '基础柱状图', icon: 'bars' },
  { type: DUAL, label: '柱线组合图', icon: 'dual' },
  { type: 'bar-horizontal', label: '基础条形图', icon: 'rank' },
  { type: 'pie-donut', label: '环形图', icon: 'ring' },
  { type: 'pie', label: '饼图', icon: 'pie' },
  { type: 'table-normal', label: '汇总表', icon: 'table' },
  { type: 'table-info', label: '明细表', icon: 'list' },
];
/** Types that show the plain one split into parts. */
const SPLIT: Record<string, string> = { 'bar-stack': 'bar', 'bar-group': 'bar', 'bar-stack-horizontal': 'bar-horizontal', 'area-stack': 'area' };
/** The type a chart looks like, split or not. */
export const plainType = (type: string) => SPLIT[type] ?? type;
const PIES = ['pie', 'pie-donut'];
const TRENDS = ['line', 'area'];
/** More slices than this cannot be told apart; same limit as the server's. */
const PIE_VALUES = 6;
/** Beyond this the exact number changes nothing. */
const MANY = 21;

export const chartIcon = (type: string): ChartIcon | null => CHART_TYPES.find(t => t.type === plainType(type))?.icon ?? null;
export const isTable = (type: string) => type === 'table-normal' || type === 'table-info';
/** How many values a field has: the least there are, as a sample never tells whether it is all. */
export const valuesText = (n: number) => (n >= MANY ? '20 个以上' : `至少 ${n} 个`);
const hasValues = (name: string, n: number) => `「${name}」${n >= MANY ? '有 ' : ''}${valuesText(n).replace('至少 ', '至少有 ')}`;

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
      if (!isDated(item, block) || item.series || item.measures.length !== 2 || item.measures.some(m => m.compare)) why = '要按日期看正好 2 个数，不拆开、不看环比';
    } else if ((TRENDS.includes(type) || type === TREND) && block.dateState === 'NO_DATE_FIELD') why = '没有日期字段，画不了趋势';
    else if (type === 'bar-horizontal' && !category && block.complete && !block.dimensions.some(d => !d.date && d.values !== null)) why = '没有适合分组的字段';
    else if (PIES.includes(type)) {
      if (category) {
        if (category.values !== null && category.values > PIE_VALUES) why = `${hasValues(category.name, category.values)}，饼图、环形图看不清`;
      } else if (block.complete && !small) why = `没有不超过 ${PIE_VALUES} 个分类的字段，画不成饼图、环形图`;
    }
    return { type, label, why };
  });
}

/** Names of a chart that is split into parts. */
const SPLIT_TYPES = [
  { type: 'bar-stack', label: '堆叠柱状图' }, { type: 'bar-group', label: '分组柱状图' }, { type: 'line', label: '基础折线图' },
  { type: 'area', label: '堆叠面积图' }, { type: 'bar-horizontal', label: '堆叠条形图' },
];
export const typeLabel = (type: string, split = false): string =>
  (split ? SPLIT_TYPES.find(t => t.type === type || t.type === plainType(type)) : undefined)?.label ?? CHART_TYPES.find(t => t.type === plainType(type))?.label ?? '图';

export interface Kinds {
  /** What goes with what the chart shows now. */
  fits: { type: string; label: string; on: boolean }[];
  /** What goes with its first number alone. */
  first: { type: string; label: string }[];
  not: { label: string; why: string }[];
}

/** Types for the button on a chart: those that fit what it shows come first, the others say what is in the way. */
export function kindsFor(item: OutlineItem, block: OutlineBlock): Kinds {
  const now = plainType(item.type);
  if (item.series) {
    const fits = SPLIT_TYPES.filter(t => !(isDated(item, block) ? ['bar-horizontal'] : TRENDS).includes(t.type));
    const not = CHART_TYPES.filter(t => !['line', 'area', 'bar', 'bar-horizontal', TREND, 'indicator'].includes(t.type)).map(t => ({ label: t.label, why: '拆开看的图画不成，先改成不拆开' }));
    return { fits: fits.map(t => ({ ...t, on: t.type === item.type || t.type === now && now !== 'bar' })), first: [], not };
  }
  const dated = isDated(item, block);
  const table = isTable(item.type);
  const several = item.measures.length > 1;
  const fits: Kinds['fits'] = [];
  const first: Kinds['first'] = [];
  const not: Kinds['not'] = [];
  for (const { type, label, why } of typeChoices(item, block)) {
    const on = type === now;
    let no = why;
    if (!on && !no) {
      if (item.type === 'indicator') no = type === TREND ? null : '现在只看一个数，先点“＋”选按什么看';
      else if (type === TREND) no = '汇总几个数的最新情况用，可以在左下角说“加一张指标趋势图”';
      else if (type === 'indicator') no = '只写一个数，会丢掉现在的分组';
      else if (type === 'table-info') no = item.type === 'table-normal' ? null : '逐条列出记录，不做汇总';
      else if (!dated && TRENDS.includes(type)) no = table && item.dimensions.length > 1 ? '要按日期看，先只留日期一列' : '要按日期看，先把下面的“按”改成按天';
      else if (dated && ['bar-horizontal', ...PIES].includes(type)) no = '现在按日期看，先把下面的“按天”改成一个类别';
      else if (table && item.dimensions.length > 1 && type !== 'table-normal') no = '现在按几列分组，先只留一列';
    }
    if (no) not.push({ label, why: no });
    else if (!on && several && (PIES.includes(type))) first.push({ type, label });
    else fits.push({ type, label, on });
  }
  return { fits, first, not };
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

/** "Top n" choices for a chart by category and the rows of a detail table; null when the chart has no such setting. */
export function limitChoices(item: OutlineItem, block: OutlineBlock): { limit: number; label: string }[] | null {
  // Of a split chart the first few are a condition on its groups, listed with the others.
  if (!item.dimensions.length || item.series || isDated(item, block)) return null;
  const rows = item.type === 'table-info';
  const usual = rows ? [20, 100] : [5, 10];
  // The self-report itself stops at 1000 rows.
  return [...[...new Set([...usual, ...(item.limit ? [item.limit] : [])])].map(n => ({ limit: n, label: `前 ${n}${rows ? ' 条' : ''}` })), { limit: 0, label: rows ? '最多 1000 条' : '全部' }];
}

export interface SortWay { order: string; label: string }
export interface SortField { field: string; label: string; ways: SortWay[] }
export interface SortSetting {
  /** What can be sorted by; more than one needs a choice. */
  fields: SortField[];
  /** The field the ways belong to; '' while a table has no order. */
  field: string;
  ways: (SortWay & { field: string; on: boolean })[];
}

const SEQUENCE = 'sequence';
const BY_SIZE: SortWay[] = [{ order: 'desc', label: '从大到小' }, { order: 'asc', label: '从小到大' }];
const BY_DATE: SortWay[] = [{ order: 'desc', label: '最新在前' }, { order: 'asc', label: '最早在前' }];
const BY_TEXT: SortWay[] = [{ order: 'asc', label: '正序' }, { order: 'desc', label: '倒序' }];
const IN_ORDER: SortWay = { order: SEQUENCE, label: '按先后' };

/** How the groups of a chart or the rows of a table can be put in order; null when time does that. */
export function sortSetting(item: OutlineItem, block: OutlineBlock): SortSetting | null {
  const group = block.dimensions.find(d => d.name === item.dimensions[0]);
  const table = isTable(item.type);
  if (!group || item.type === DUAL || item.type === TREND || group.date && !table) return null;
  const rows = item.type === 'table-info';
  const fields: SortField[] = item.measures.map(m => ({ field: m.field, label: measureKey(m).replace(/\*$/, ''), ways: BY_SIZE }));
  if (table) for (const name of item.dimensions) {
    const d = block.dimensions.find(x => x.name === name);
    fields.push({ field: name, label: name, ways: d?.date ? BY_DATE : d?.steps && !rows && d === group ? [IN_ORDER] : BY_TEXT });
  }
  if (!fields.length) return null;
  const now = item.sort;
  const chosen = fields.find(f => f.field === now?.field) ?? (table && !now ? null : fields[0]);
  // A date kept as text is in order as it is written; the groups can also be in an order somebody wrote.
  const known = group.steps ?? [];
  const wrote = now?.values?.filter(v => known.includes(v)) ?? [];
  const own = now?.order === SEQUENCE && !!now.values?.length && (!group.steps || wrote.join('\n') !== known.filter(v => wrote.includes(v)).join('\n'));
  const same = (field: string, order: string) => now?.field === field && (order === SEQUENCE ? !own && (now.order === SEQUENCE || !known.length && now.order === 'asc') : now.order === order);
  const ways = (chosen?.ways ?? []).map(w => ({ ...w, field: chosen!.field, on: same(chosen!.field, w.order) }));
  if (!table && group.steps) ways.push({ ...IN_ORDER, field: group.name, on: same(group.name, SEQUENCE) });
  if (own) ways.push({ order: SEQUENCE, label: '自定义顺序', field: now.field, on: true });
  return { fields, field: chosen?.field ?? '', ways };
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
  { id: 'trend', label: '趋势', hint: '每个区块的第一张走势图占整行' },
  { id: 'ranking', label: '排名', hint: '每个区块的第一张条形图占左半边' },
];

/** A new layout of the page with the data already on screen, for charts that would show the same. */
export function keepData(next: DeRender, shown: DeRender | null): DeRender {
  const had = new Map((shown?.blocks ?? []).flatMap(b => (b.chart?.key && (b.chart.rows && !b.chart.pending && !b.chart.error || b.chart.late) ? [[b.chart.key, b.chart] as const] : [])));
  return {
    ...next,
    blocks: next.blocks.map(b => {
      const same = b.chart?.pending && b.chart.key ? had.get(b.chart.key) : undefined;
      if (!same) return b;
      // Asking a slow dataset again with every change elsewhere helps nobody: the chart has its own button for that.
      return { ...b, chart: answered(b.chart!, same) };
    }),
  };
}

/** A chart as it is drawn now with the numbers that were read for its question, maybe under other looks. */
export function answered(chart: DeChartData, read: DeChartData): DeChartData {
  if (read.error) return { ...chart, pending: false, error: read.error, ...(read.late ? { late: true } : {}) };
  return { ...chart, pending: false, columns: read.columns, rows: read.rows, ...(read.cut ? { cut: true } : {}), ...(read.cells ? { cells: read.cells } : {}), ...(read.lineValues ? { lineValues: read.lineValues } : {}) };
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
  return { fields, why, note: group?.values && group.values >= MANY ? `${hasValues(group.name, group.values)}，拆分后超过 ${GROUPS} 个时，只看现在最多的 10 个` : null };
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

const PLAIN: OutlineReading = { axis: null, axisRight: null, extremes: false, average: [], targets: [], numbers: null, places: null };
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

/** What a chart consists of, in short. */
export function dataText(item: OutlineItem): string {
  const parts = [
    item.dimensions.length ? (item.type === 'table-info' ? `${item.dimensions.length} 列` : `按${[...item.dimensions, ...(item.series ? [item.series] : [])].join('、')}`) : '',
    item.measures.map(m => m.label || m.field.replace(/\*$/, '')).join('、'), item.limit ? `前 ${item.limit}${item.type === 'table-info' ? ' 条' : ''}` : '',
    item.sort?.order === SEQUENCE ? '按先后' : '',
    (item.filter ?? []).filter(f => !isDays(f)).map(filterText).join('、'),
  ];
  return parts.filter(Boolean).join(' · ');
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

/** Whether an answer of the change tools changed anything; one that only says no did not. */
export function didChange(result: string): boolean {
  if (!refusals(result).length) return true;
  const r = JSON.parse(result) as Record<string, unknown>;
  return ['changed', 'added', 'removed'].some(k => Array.isArray(r[k]) && (r[k] as unknown[]).length > 0);
}

/** The change the assistant is about to make to the finished dashboard; null when the call cannot be read. */
export function triedEdit(toolInput: string | undefined): string | null {
  try {
    const edit = (JSON.parse(toolInput ?? '') as { edit?: unknown }).edit;
    return typeof edit === 'string' && edit.trim() ? edit : edit && typeof edit === 'object' ? JSON.stringify(edit) : null;
  } catch {
    return null;
  }
}

/** Where the gap of a sentence is, to be typed over; null when there is none. */
export function slotOf(say: string): [number, number] | null {
  const at = say.indexOf(SLOT);
  return at < 0 ? null : [at, at + SLOT.length];
}

// ---- date filter ----

export type DateMark = 'on' | 'off' | 'none';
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
  return row('on', `${linked}/${mine.length} 张图关联`);
}

/**
 * The charts of a dataset that follow the page's dates, when all of them turned out empty: it has
 * nothing in that time, which only the charts themselves can tell. Null when there is no such case.
 */
export function withoutRecent(block: OutlineBlock, items: OutlineItem[], states: Record<string, ChartState>, enabled = true): OutlineItem[] | null {
  const linked = enabled ? items.filter(i => i.dataset === block.id && i.dateFilter) : [];
  const nothing = linked.every(i => states[i.id] === 'empty' || states[i.id] === 'zero');
  return nothing && linked.some(i => states[i.id] === 'empty' && (isDated(i, block) || i.type === TREND)) ? linked : null;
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

/** The period a finished page opens with, in words when it is one of the choices. */
export function rangeText(range: { from: string; to: string }, today = new Date()): string {
  const day = (text: string) => Date.parse(`${text}T00:00:00Z`);
  const now = Date.UTC(today.getFullYear(), today.getMonth(), today.getDate());
  const n = Math.round((day(range.to) - day(range.from)) / 864e5) + 1;
  return now - day(range.to) === 864e5 && PERIODS.some(p => p.period.recent === n) ? `近 ${n} 天` : `${range.from} 至 ${range.to}`;
}

/** What to say about the dates of a dataset before it is chosen. */
export function datesText(p: DatasetProfile): string {
  if (!p.dates.length) return '没有，图不能随日期变化';
  const field = p.dateField ?? p.dates[0].field;
  return p.dates.length > 1 ? `${field}（共 ${p.dates.length} 个，大纲里可以换）` : field;
}

// ---- charts of the page ----

export type ChartState = 'pending' | 'ok' | 'empty' | 'zero' | 'few' | 'error';

/** Names of the numbers in a chart that are zero all the way, when it shows others as well or nothing else. */
export function silentMeasures(chart: DeChartData | undefined): string[] {
  if (!chart || chartState(chart) !== 'zero') return [];
  const names = (chart.columns ?? []).filter(c => c.role === 'measure').map(c => c.label);
  const flat = zeros(chart);
  return names.filter((_, i) => flat[i]);
}

/** Measures that show nothing but zero. */
function zeros(chart: DeChartData): boolean[] {
  return (chart.columns ?? []).flatMap((c, at) => {
    if (c.role !== 'measure') return [];
    const seen = (chart.rows ?? []).map(r => r[at]).filter(v => v !== null && v !== undefined);
    return [seen.length > 0 && seen.every(v => Number(v) === 0)];
  });
}

/** Whether a chart, once read, shows something worth looking at. */
export function chartState(chart: DeChartData | undefined): ChartState {
  if (!chart || chart.pending) return 'pending';
  if (chart.error) return 'error';
  const rows = chart.rows ?? [];
  if (chartKind(chart.type) === 'indicator') return indicator(chart).raw === null ? 'empty' : Number(indicator(chart).raw) === 0 ? 'zero' : 'ok';
  if (!rows.length) return 'empty';
  const at = (chart.columns ?? []).findIndex(c => c.role === 'dimension');
  const points = new Set(rows.map(r => r[Math.max(0, at)])).size;
  if (chart.type === TREND && rows[rows.length - 1].slice(1).every(v => v === null)) return 'empty';
  // One figure of a trend chart or one column of a table reads as bad news; a line among others is seen for what it is.
  const flat = zeros(chart);
  if (flat.length && (chart.type === TREND || chartKind(chart.type) === 'table' ? flat.some(Boolean) : flat.every(Boolean))) return 'zero';
  return (chart.type === DUAL || chart.type === TREND || TRENDS.includes(plainType(chart.type))) && points < 3 ? 'few' : 'ok';
}

export const STATE_TEXT: Record<ChartState, string> = {
  pending: '正在取数', ok: '有数据', empty: '当前时间范围内没有数据', zero: '有指标全是 0，可能是字段没有填', few: '只有一两个点，看不出趋势', error: '取数失败',
};

/** The same in a word, for a list; nothing to say about a chart that is fine. */
export const STATE_TAG: Partial<Record<ChartState, string>> = { error: '没取到数', empty: '没有数据', zero: '有全是 0 的', few: '点太少' };

export function pageState(states: ChartState[]): { text: string; tone: 'ok' | 'warn' | 'plain' } {
  const left = states.filter(s => s === 'pending').length;
  if (!states.length) return { text: '还没有图', tone: 'plain' };
  if (left) return { text: `正在取数 ${states.length - left}/${states.length}`, tone: 'plain' };
  const look = states.filter(s => s !== 'ok').length;
  return look ? { text: `${look} 张图需要看一下`, tone: 'warn' } : { text: `${states.length} 张图都有数据`, tone: 'ok' };
}

const TROUBLE: ChartState[] = ['error', 'empty', 'zero', 'few'];
/** Charts worth a look, the worst first; the one after the picked one comes next. */
export function troubled(items: OutlineItem[], states: Record<string, ChartState>): OutlineItem[] {
  return TROUBLE.flatMap(s => items.filter(i => states[i.id] === s));
}
export function nextTrouble(list: OutlineItem[], picked: string | null): string | null {
  return list.length ? list[(list.findIndex(i => i.id === picked) + 1) % list.length].id : null;
}

/** Charts that may be empty once the dashboard is made, each with what is wrong with it now. */
export function maybeEmpty(items: OutlineItem[], states: Record<string, ChartState>): { item: OutlineItem; why: string }[] {
  const WHY: Partial<Record<ChartState, string>> = { error: '没取到数', empty: '没有数据' };
  return troubled(items, states).flatMap(item => { const why = WHY[states[item.id]]; return why ? [{ item, why }] : []; });
}

/** Ids of the charts that are new or show something else than before. */
export function changedCharts(before: OutlineItem[], after: OutlineItem[]): string[] {
  const text = ({ note: _note, question: _question, ...shown }: OutlineItem) => JSON.stringify(shown);
  const had = new Map(before.map(i => [i.id, text(i)]));
  return after.filter(i => had.get(i.id) !== text(i)).map(i => i.id);
}

/** The finished dashboard's charts in the outline's words, in the order they stand on the page. */
export function builtItems(charts: DataEaseChart[]): OutlineItem[] {
  return [...charts]
    .sort((a, b) => a.position.y - b.position.y || a.position.x - b.position.x)
    .map(c => ({
      id: c.id, dataset: c.datasetId, type: c.type, title: c.title, dimensions: c.dimensions, measures: c.measures,
      sort: c.sorted ?? c.sort, limit: c.limit, granularity: c.granularity, dateFilter: c.dateFilter === true,
      series: c.series, filter: c.filter ?? [], reading: c.reading, trend: c.trend, paint: c.paint, note: c.note,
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
