/**
 * Draws DataEase chart data (columns + rows, as the platform's render endpoint returns them) the
 * way the dashboard reads in DataEase: same chart kinds, its colours when the chart has them.
 */

import type { DeLook } from '../api/dataease';

export interface ChartColumn { label: string; role: 'dimension' | 'series' | 'measure'; percent?: number }
export interface ChartInput {
  type: string; title: string; colors?: string[];
  columns?: ChartColumn[]; rows?: (string | number | null)[][]; total?: number; error?: string;
}

export const PALETTE = ['#1664FF', '#1AC6FF', '#FF8A00', '#3CC780', '#7442D4', '#FFC400', '#304D77', '#B48DEB', '#009488', '#FF7DDA'];

const AXIS = new Set(['bar', 'bar-horizontal', 'bar-stack', 'bar-stack-horizontal', 'bar-group', 'line', 'area', 'area-stack']);
const PIE = new Set(['pie', 'pie-donut', 'pie-rose', 'pie-donut-rose']);
const TABLE = new Set(['table-normal', 'table-info', 'table-pivot']);

export type ChartKind = 'indicator' | 'table' | 'echarts' | 'unsupported';

export function chartKind(type: string): ChartKind {
  if (type === 'indicator' || type === 'gauge' || type === 'liquid') return 'indicator';
  if (TABLE.has(type)) return 'table';
  if (AXIS.has(type) || PIE.has(type)) return 'echarts';
  return 'unsupported';
}

export function toNumber(v: unknown): number | null {
  if (v === null || v === undefined || v === '') return null;
  const n = typeof v === 'number' ? v : Number(v);
  return Number.isFinite(n) ? n : null;
}

/** Compact Chinese number: 731616 → 73.16万, 1.2e9 → 12.00亿; small values keep two decimals at most. */
export function compact(v: unknown): string {
  const n = toNumber(v);
  if (n === null) return v === null || v === undefined ? '-' : String(v);
  const abs = Math.abs(n);
  if (abs >= 1e8) return `${(n / 1e8).toFixed(2)}亿`;
  if (abs >= 1e4) return `${(n / 1e4).toFixed(2)}万`;
  return Number.isInteger(n) ? n.toLocaleString('zh-CN') : n.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

/** Days of one year without the year, so that more of them fit under a chart; null for anything else. */
export function dayLabels(categories: string[]): string[] | null {
  const day = /^(\d{4})-(\d{2}-\d{2})$/;
  const parts = categories.map(c => day.exec(c));
  if (parts.length < 2 || parts.some(p => !p || p[1] !== parts[0]![1])) return null;
  return parts.map(p => p![2]);
}

/** Full number with thousands separators, for tables and tooltips. */
export function full(v: unknown): string {
  const n = toNumber(v);
  if (n === null) return v === null || v === undefined || v === '' ? '-' : String(v);
  return n.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

/** A share as people read it: 0.066 → 6.6%. */
export function percent(v: unknown, digits = 1): string {
  const n = toNumber(v);
  return n === null ? '-' : `${(n * 100).toLocaleString('zh-CN', { minimumFractionDigits: 0, maximumFractionDigits: digits })}%`;
}

/** A number the way its column asks for. */
export const shown = (v: unknown, col?: ChartColumn): string => (col?.percent === undefined ? full(v) : percent(v, col.percent));

/** Headline of an indicator: its first measure in the first row. */
export function indicator(chart: ChartInput): { label: string; value: string; raw: number | null } {
  const cols = chart.columns ?? [];
  const at = Math.max(0, cols.findIndex(c => c.role === 'measure'));
  const raw = toNumber(chart.rows?.[0]?.[at]);
  return { label: cols[at]?.label ?? chart.title, value: raw === null ? '-' : compact(raw), raw };
}

interface Pivot { categories: string[]; series: { name: string; values: (number | null)[] }[] }

/** First dimension on the axis; a second dimension or several measures become series. */
export function pivot(chart: ChartInput): Pivot {
  const cols = chart.columns ?? [];
  const rows = chart.rows ?? [];
  const dims = cols.map((c, i) => (c.role !== 'measure' ? i : -1)).filter(i => i >= 0);
  const measures = cols.map((c, i) => (c.role === 'measure' ? i : -1)).filter(i => i >= 0);
  // Two kinds of "no value", two bars, as on the dashboard itself.
  const label = (v: unknown) => (v === null || v === undefined ? '(空)' : v === '' ? '(空白)' : String(v));
  const categories: string[] = [];
  const seen = new Map<string, number>();
  for (const r of rows) {
    const k = dims.length ? label(r[dims[0]]) : chart.title;
    if (!seen.has(k)) { seen.set(k, categories.length); categories.push(k); }
  }
  if (dims.length >= 2 && measures.length === 1) {
    const by = new Map<string, (number | null)[]>();
    for (const r of rows) {
      const s = label(r[dims[1]]);
      if (!by.has(s)) by.set(s, Array(categories.length).fill(null));
      by.get(s)![seen.get(label(r[dims[0]]))!] = toNumber(r[measures[0]]);
    }
    return { categories, series: [...by].map(([name, values]) => ({ name, values })) };
  }
  return {
    categories,
    series: measures.map(m => {
      const values: (number | null)[] = Array(categories.length).fill(null);
      for (const r of rows) values[seen.get(dims.length ? label(r[dims[0]]) : chart.title)!] = toNumber(r[m]);
      return { name: cols[m].label, values };
    }),
  };
}

/** Colours a chart takes from the page it stands on. */
export type ChartLook = Pick<DeLook, 'card' | 'text' | 'label' | 'muted' | 'line' | 'tooltip'>;
const PLAIN: ChartLook = { card: '#fff', text: '#1D2129', label: '#4E5969', muted: '#86909C', line: '#E5E6EB', tooltip: '#fff' };

/** ECharts option for axis and pie charts. */
export function chartOption(chart: ChartInput, look: ChartLook = PLAIN): Record<string, unknown> {
  const { card: CARD, label: LABEL, muted: MUTED, line: LINE } = look;
  const colors = chart.colors?.length ? chart.colors : PALETTE;
  const { categories, series } = pivot(chart);
  const measures = (chart.columns ?? []).filter(c => c.role === 'measure');
  const share = measures.length > 0 && measures.every(c => c.percent !== undefined);
  const digits = measures[0]?.percent ?? 1;
  const short = (v: unknown) => (share ? percent(v, digits) : compact(v));
  const split = (chart.columns ?? []).some(c => c.role === 'series');
  const legend = split || series.length > 1;
  const base = {
    color: colors,
    animationDuration: 500,
    textStyle: { fontFamily: 'inherit' },
    tooltip: {
      trigger: PIE.has(chart.type) ? 'item' : 'axis',
      confine: true,
      backgroundColor: look.tooltip, borderColor: LINE, textStyle: { color: look.text },
      valueFormatter: (v: unknown) => (share ? percent(v, digits) : full(v)),
      axisPointer: { type: chart.type.startsWith('bar') ? 'shadow' : 'line', lineStyle: { color: MUTED }, shadowStyle: { color: 'rgba(76,141,246,0.1)' } },
    },
  };
  if (PIE.has(chart.type)) {
    const donut = chart.type.includes('donut');
    const data = categories.map((name, i) => ({ name, value: series[0]?.values[i] ?? 0 }));
    const total = data.reduce((s, d) => s + (d.value ?? 0), 0);
    return {
      ...base,
      tooltip: { ...base.tooltip, formatter: (p: { name: string; value: number; percent: number }) => `${p.name}<br/><b>${full(p.value)}</b>（${p.percent}%）` },
      legend: { type: 'scroll', orient: 'vertical', left: '62%', right: 8, top: 'middle', icon: 'circle', itemWidth: 8, itemHeight: 8, itemGap: 10, textStyle: { color: LABEL, fontSize: 12 },
        formatter: (name: string) => { const d = data.find(x => x.name === name); return `${name.length > 10 ? `${name.slice(0, 10)}…` : name}  ${total ? ((100 * (d?.value ?? 0)) / total).toFixed(1) : 0}%`; } },
      series: [{
        type: 'pie', radius: donut ? ['50%', '74%'] : ['0%', '72%'], center: ['35%', '52%'], data,
        avoidLabelOverlap: true, label: { show: false }, labelLine: { show: false },
        itemStyle: { borderColor: CARD, borderWidth: 2, borderRadius: donut ? 4 : 0 },
        emphasis: { scale: true, scaleSize: 4 },
      }],
    };
  }
  const horizontal = chart.type.endsWith('-horizontal');
  const area = chart.type.startsWith('area');
  const line = chart.type === 'line' || area;
  const stack = chart.type.includes('stack');
  // Many bars on a low card: every bar carries its number, so the scale below makes room for names.
  const dense = horizontal && categories.length > 8;
  const small = dense ? 11 : 12;
  const days = line ? dayLabels(categories) : null;
  const categoryAxis = {
    type: 'category', data: categories, inverse: horizontal,
    axisLine: { show: !horizontal, lineStyle: { color: LINE } }, axisTick: { show: false },
    axisLabel: { color: MUTED, fontSize: small, ...(horizontal ? { width: 96, overflow: 'truncate', interval: 0 } : { hideOverlap: true, ...(line ? { alignMinLabel: 'left', alignMaxLabel: 'right', showMinLabel: true, showMaxLabel: true } : {}), ...(days ? { formatter: (_: string, i: number) => days[i] ?? '' } : {}) }) },
    boundaryGap: !line,
  };
  const valueAxis = {
    type: 'value', axisLabel: { show: !(dense && series.length === 1), hideOverlap: true, color: MUTED, fontSize: 12, formatter: (v: number) => (share ? percent(v, 0) : compact(v).replace(/\.?0+(?=[万亿]$)/, '')) },
    splitLine: { lineStyle: { color: LINE, type: 'dashed' } },
  };
  return {
    ...base,
    legend: legend ? { type: 'scroll', top: 0, left: 'auto', right: 0, icon: 'roundRect', itemWidth: 10, itemHeight: 4, textStyle: { color: LABEL, fontSize: 12 } } : undefined,
    grid: { left: 4, right: horizontal ? 48 : 20, top: legend ? 30 : 14, bottom: 4, containLabel: true },
    xAxis: horizontal ? valueAxis : categoryAxis,
    yAxis: horizontal ? categoryAxis : valueAxis,
    series: series.map((s, i) => ({
      name: s.name, type: line ? 'line' : 'bar', data: s.values, stack: stack ? 'all' : undefined,
      smooth: line ? 0.35 : undefined,
      showSymbol: line ? categories.length <= 12 : undefined, symbolSize: 6,
      lineStyle: line ? { width: 2.5 } : undefined,
      areaStyle: area ? { opacity: 1, color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [
        { offset: 0, color: hexAlpha(colors[i % colors.length], 0.28) }, { offset: 1, color: hexAlpha(colors[i % colors.length], 0.02) }] } } : undefined,
      barMaxWidth: horizontal ? 18 : 28,
      itemStyle: line ? undefined : stack ? { borderColor: CARD, borderWidth: 1 } : { borderRadius: horizontal ? [0, 4, 4, 0] : [4, 4, 0, 0] },
      label: horizontal && !legend ? { show: true, position: 'right', color: LABEL, fontSize: small, formatter: (p: { value: number }) => short(p.value) } : undefined,
      emphasis: { focus: 'series' },
    })),
  };
}

function hexAlpha(color: string, alpha: number): string {
  const m = /^#([0-9a-f]{6})$/i.exec(color.trim());
  if (!m) return color;
  const n = parseInt(m[1], 16);
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`;
}

/** The ranges on offer for the page, both up to yesterday like the default the platform saves. */
export function quickRanges(today: Date): { label: string; from: string; to: string }[] {
  const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  const back = (n: number) => { const d = new Date(today); d.setDate(d.getDate() - n); return iso(d); };
  return [7, 30].map(n => ({ label: `近 ${n} 天`, from: back(n), to: back(1) }));
}
