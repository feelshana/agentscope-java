/** What a chart shows, in one sentence whose words can be changed. */
import type { OutlineBlock, OutlineEdit, OutlineItem, OutlineMeasure } from '../api/dataease';
import { TREND } from './deChart';
import { COMPARES, GRANULARITY, filterText, isDated, isDays, isTable, limitChoices, measureChoices, measureKey, sortSetting, splitChoices, timeOf, trendValues } from './dataeaseOutline';

export type WordKey = 'measure' | 'measures' | 'value' | 'compares' | 'change' | 'group' | 'columns' | 'split' | 'filter' | 'order' | 'time' | 'another' | 'plus';
/** key: what a click opens; at: which of the measures; quiet: only said while the chart is picked. */
export interface Word { text: string; key?: WordKey; at?: number; quiet?: boolean }

const bare = (name: string) => name.replace(/\*$/, '');
const COUNTED: Record<string, (field: string) => string> = {
  sum: f => `把「${f}」相加`, avg: f => `「${f}」取平均`, max: f => `「${f}」取最大`, min: f => `「${f}」取最小`, count: () => '数有多少条', count_distinct: f => `数不同的「${f}」`,
};
/** How a number comes about; empty for one that brings its own formula. */
export const counted = (field: string, agg: string | null | undefined): string => (agg ? COUNTED[agg]?.(bare(field)) ?? '' : '');

/** A measure with the way it is counted, as it stands in the sentence. */
export function measureText(m: OutlineMeasure): string {
  const how = counted(m.field, m.agg);
  return bare(measureKey(m)) + (how ? `（${how}）` : '');
}

const list = (names: string[]) => (names.length > 4 ? `${names.slice(0, 4).join('、')} 等 ${names.length} 列` : names.join('、'));

/** The sentence in groups; words of a group belong together. */
export function chartWords(item: OutlineItem, block: OutlineBlock, filterOn: boolean, compares: { kind: string; label: string }[] = []): Word[][] {
  const out: Word[][] = [];
  const filters = (item.filter ?? []).filter(f => !isDays(f));
  const time = timeOf(item);
  const trend = item.type === TREND;
  const by = isDated(item, block) ? GRANULARITY.find(([v]) => v === item.granularity)?.[1] : undefined;
  if (trend) {
    const value = item.trend?.value ?? 'latest';
    out.push([{ text: '看' }, { key: 'measures', text: item.measures.map(m => bare(measureKey(m))).join('、') }]);
    out.push([{ text: '大数是' }, { key: 'value', text: trendValues(item, filterOn).find(v => v.value === value)?.label ?? '最新一天' }]);
    if (value !== 'total') {
      const names = (item.trend?.compares ?? []).map(k => compares.find(c => c.kind === k)?.label ?? COMPARE_NAMES[k] ?? k);
      out.push([{ text: '对比' }, { key: 'compares', text: names.join('、') || '不对比' }]);
    }
    if (by) out.push([{ text: '走势', quiet: item.granularity === 'day' }, { key: 'group', text: by, quiet: item.granularity === 'day' }]);
  } else {
    if (item.measures.length) out.push([{ text: '看' }, ...item.measures.map((m, at): Word => ({ key: 'measure', at, text: measureText(m) }))]);
    const change = item.measures.find(m => m.compare)?.compare;
    if (change) out.push([{ key: 'change', text: `只看${COMPARES.find(([v]) => v === change)![1]}` }]);
    if (isTable(item.type)) {
      out.push([{ text: item.type === 'table-info' ? '列出' : '按' }, { key: 'columns', text: list(item.dimensions) || '选择字段' }]);
      if (by && item.type !== 'table-info') out.push([{ key: 'group', text: by }]);
    } else if (by) out.push([{ key: 'group', text: by }]);
    else if (item.type !== 'indicator') out.push([{ text: '按' }, { key: 'group', text: item.dimensions[0] ?? '选择字段' }]);
  }
  if (item.series) out.push([{ key: 'split', text: `再按${item.series}拆开` }]);
  if (filters.length) out.push([{ key: 'filter', text: `只看 ${filters.map(filterText).join('，')}` }]);
  const order = orderText(item, block);
  if (order) out.push([{ key: 'order', text: order }]);
  if (time === '7' || time === '30') out.push([{ key: 'time', text: `固定近 ${time} 天` }]);
  else if (time === 'all' && filterOn && block.dateState !== 'NO_DATE_FIELD') out.push([{ key: 'time', text: '固定看全部时间' }]);
  return out;
}

const COMPARE_NAMES: Record<string, string> = { day_mom: '日环比', month_mom: '月环比', year_mom: '年环比', month_yoy: '月同比', year_yoy: '年同比' };

/** Order and number of groups where they are not what people expect anyway. */
function orderText(item: OutlineItem, block: OutlineBlock): string {
  const sort = sortSetting(item, block);
  const on = sort?.ways.find(w => w.on);
  const field = sort?.fields.find(f => f.field === sort.field);
  const limits = limitChoices(item, block);
  const top = limits && item.limit ? `前 ${item.limit} ${item.type === 'table-info' ? '条' : '个'}` : '';
  const usual = on?.order === 'desc' && !isTable(item.type) && !top;
  const way = !on || usual ? '' : isTable(item.type) && field && on.field === field.field && on.order !== 'sequence' ? `按${field.label}${on.label}` : on.label;
  return [way, top].filter(Boolean).join('，');
}

/** Everything a chart could show besides what it shows already. */
export function moreWords(item: OutlineItem, block: OutlineBlock, filterOn: boolean, change: string | null | undefined): { key: WordKey; label: string }[] {
  const used = new Set(chartWords(item, block, filterOn).flat().map(w => w.key));
  const split = splitChoices(item, block);
  const out: { key: WordKey; label: string }[] = [];
  if (canAddMeasure(item, block)) out.push({ key: 'another', label: '再看一个数' });
  if (split && !split.why && split.fields.length && !used.has('split')) out.push({ key: 'split', label: '再拆开看' });
  if (!item.note && !used.has('filter')) out.push({ key: 'filter', label: '只看一部分' });
  if (!used.has('order') && (sortSetting(item, block) || limitChoices(item, block))) out.push({ key: 'order', label: limitChoices(item, block) ? '排序、只显示前几个' : '排序' });
  if (!used.has('time') && block.dateState !== 'NO_DATE_FIELD') out.push({ key: 'time', label: '这张图单独设时间' });
  if (change === null && !used.has('change')) out.push({ key: 'change', label: '只看环比、同比' });
  return out;
}

const SEVERAL = ['line', 'area', 'bar', 'bar-horizontal', 'table-normal', TREND];
/** The most numbers one chart can hold, the same as the server's. */
export const mostMeasures = (item: OutlineItem) => (item.type === TREND ? 6 : 5);

export function canAddMeasure(item: OutlineItem, block: OutlineBlock): boolean {
  const { measures, counted: dims } = measureChoices(block);
  return item.type !== TREND && SEVERAL.includes(item.type) && !item.series && (item.type === 'table-normal' || !item.measures.some(m => m.compare))
    && item.measures.length < mostMeasures(item) && [...measures, ...dims].some(f => !item.measures.some(m => m.field === f.name));
}

/** Charts of the same dataset that count a field the same way; a change to that is a change to all of them. */
export const sharing = (items: OutlineItem[], item: OutlineItem, m: OutlineMeasure): OutlineItem[] =>
  items.filter(i => i.dataset === item.dataset && (i.id === item.id || i.measures.some(x => x.field === m.field && x.agg === m.agg)));

/** Counts a number another way, everywhere it is shown: the same name has to mean the same. */
export function recount(items: OutlineItem[], item: OutlineItem, m: OutlineMeasure, agg: string): OutlineEdit {
  const label = (x: OutlineMeasure) => (x.label && x.label !== x.field ? { label: x.label } : {});
  return {
    update: sharing(items, item, m).map(i => ({
      id: i.id,
      measures: i.measures.map(x => ({ field: x.field, agg: x.field === m.field && x.agg === m.agg ? agg : x.agg, ...label(x), ...(x.compare ? { compare: x.compare } : {}) })),
    })),
  };
}

/** The chart once more, for the same dataset; the server finds a place for it. */
export function copyOf(item: OutlineItem): OutlineEdit {
  const { id: _id, note: _note, reading, trend: _trend, paint, question, ...rest } = item;
  return {
    add: [{
      ...rest, title: `${item.title}（2）`, ...(question ? { question } : {}),
      ...(reading ? Object.fromEntries(Object.entries(reading).filter(([, v]) => v !== null && v !== undefined && v !== false && !(Array.isArray(v) && !v.length))) : {}),
      ...(paint?.color ? { color: paint.color } : {}), ...(paint && Object.keys(paint.parts).length ? { colorOf: paint.parts } : {}),
    }],
  };
}
