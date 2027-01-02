/**
 * Draws DataEase chart data (columns + rows, as the platform's render endpoint returns them) the
 * way the dashboard reads in DataEase: same chart kinds, its colours when the chart has them.
 */

import type { DeChartData, DeLook } from '../api/dataease';

export interface ChartColumn { label: string; role: 'dimension' | 'series' | 'measure'; percent?: number; places?: number }
/** Where a value axis starts and ends; a missing end finds its own place. */
export interface ChartAxis { min?: number | null; max?: number | null }
/** A line across the chart: at a number of its own, or at one read together with the data. */
export interface ChartLine { name: string; value?: number; key?: string; right?: boolean; color?: string; type?: string }
export interface ChartInput {
  type: string; title: string; colors?: string[];
  columns?: ChartColumn[]; rows?: (string | number | null)[][]; cut?: boolean; error?: string;
  /** Colours of single parts, by their names, and of a big number. */
  partColors?: Record<string, string>; numberColor?: string;
  /** Every bar or point carries its number. */
  labels?: boolean;
  barWidth?: number; ring?: number[];
  /** Whether bars lying down have numbers along their axis. */
  scale?: boolean;
  /** Colour of the line on the right axis. */
  rightColor?: string;
  axis?: ChartAxis; axisRight?: ChartAxis; extremes?: boolean; lines?: ChartLine[];
  lineValues?: Record<string, number | null>;
  /** Decimals the axes, and with them the lines, are written with. */
  decimals?: number; decimalsRight?: number;
  trend?: DeChartData['trend']; cells?: DeChartData['cells'];
}

export const PALETTE = ['#3D7BF7', '#17B3A6', '#F2A03D', '#8064E8', '#E8697D', '#4FA8E0', '#7FAE3F', '#76839B', '#C07A3A'];

/** Bars on the left axis and a line on the right one. */
export const DUAL = 'chart-mix';
/** Key figures side by side, each with its comparisons and a small line. */
export const TREND = 'indicator-trend';
const AXIS = new Set(['bar', 'bar-horizontal', 'bar-stack', 'bar-stack-horizontal', 'bar-group', 'line', 'area', 'area-stack', DUAL]);
const PIE = new Set(['pie', 'pie-donut', 'pie-rose', 'pie-donut-rose']);
const TABLE = new Set(['table-normal', 'table-info', 'table-pivot']);

export type ChartKind = 'indicator' | 'cells' | 'table' | 'echarts' | 'unsupported';

export function chartKind(type: string): ChartKind {
  if (type === 'indicator' || type === 'gauge' || type === 'liquid') return 'indicator';
  if (type === TREND) return 'cells';
  if (TABLE.has(type)) return 'table';
  if (AXIS.has(type) || PIE.has(type)) return 'echarts';
  return 'unsupported';
}

export function toNumber(v: unknown): number | null {
  if (v === null || v === undefined || v === '') return null;
  const n = typeof v === 'number' ? v : Number(v);
  return Number.isFinite(n) ? n : null;
}

/** As many decimals as somebody asked for, two at most when nobody did. */
const decimals = (places?: number) => (places === undefined ? { maximumFractionDigits: 2 } : { minimumFractionDigits: places, maximumFractionDigits: places });

/** Compact Chinese number: 731616 → 73.16万, 1.2e9 → 12.00亿; small values keep two decimals at most. */
export function compact(v: unknown, places?: number): string {
  const n = toNumber(v);
  if (n === null) return v === null || v === undefined ? '-' : String(v);
  const abs = Math.abs(n);
  if (abs >= 1e8) return `${(n / 1e8).toFixed(2)}亿`;
  if (abs >= 1e4) return `${(n / 1e4).toFixed(2)}万`;
  return Number.isInteger(n) && !places ? n.toLocaleString('zh-CN') : n.toLocaleString('zh-CN', decimals(places));
}

/** Days of one year without the year, so that more of them fit under a chart; null for anything else. */
export function dayLabels(categories: string[]): string[] | null {
  const day = /^(\d{4})-(\d{2}-\d{2})$/;
  const parts = categories.map(c => day.exec(c));
  if (parts.length < 2 || parts.some(p => !p || p[1] !== parts[0]![1])) return null;
  return parts.map(p => p![2]);
}

/** Full number with thousands separators, for tables and tooltips. */
export function full(v: unknown, places?: number): string {
  const n = toNumber(v);
  if (n === null) return v === null || v === undefined || v === '' ? '-' : String(v);
  return n.toLocaleString('zh-CN', decimals(places));
}

/** A share as people read it: 0.066 → 6.6%. */
export function percent(v: unknown, digits = 1): string {
  const n = toNumber(v);
  return n === null ? '-' : `${(n * 100).toLocaleString('zh-CN', { minimumFractionDigits: 0, maximumFractionDigits: digits })}%`;
}

/** A number the way its column asks for. */
export const shown = (v: unknown, col?: ChartColumn): string => (col?.percent === undefined ? full(v, col?.places) : percent(v, col.percent));

/** Headline of an indicator: its first measure in the first row, written as the dashboard writes it. */
export function indicator(chart: ChartInput): { label: string; value: string; raw: number | null } {
  const cols = chart.columns ?? [];
  const at = Math.max(0, cols.findIndex(c => c.role === 'measure'));
  const raw = toNumber(chart.rows?.[0]?.[at]);
  return { label: cols[at]?.label ?? chart.title, value: raw === null ? '-' : shown(raw, cols[at]), raw };
}

/** One cell of an indicator trend, on one of its days. */
export interface TrendCell {
  label: string; value: string; compares: { label: string; text: string }[]; note: string;
  /** The day it shows; empty when the number is a total. */
  day: string;
  /** The last day has so little that it is probably still being loaded. */
  late: boolean;
  days: string[]; points: (number | null)[];
}

/** What cell n says; at is the day pointed at, nothing for what the dashboard shows by itself. */
export function trendCell(chart: ChartInput, n: number, at: number | null = null): TrendCell {
  const rows = chart.rows ?? [];
  const cell = chart.cells?.[n];
  const digits = chart.trend?.percent[n] ?? undefined;
  const places = chart.trend?.places?.[n] ?? undefined;
  const column: ChartColumn = { label: chart.columns?.[n + 1]?.label ?? '', role: 'measure', ...(digits === undefined ? {} : { percent: digits }), ...(places === undefined ? {} : { places }) };
  const total = chart.trend?.value === 'total' && at === null;
  const row = at ?? rows.length - 1;
  const points = rows.map(r => toNumber(r[n + 1]));
  return {
    label: column.label,
    value: shown(total ? cell?.total : points[row], column),
    // A change as the dashboard writes it, always with two decimals.
    compares: (cell?.compares ?? []).map(c => {
      const v = toNumber(c.points[row]);
      const never = v === null && c.points.every(p => toNumber(p) === null);
      return { label: c.label, text: v !== null ? `${(v * 100).toFixed(2)}%` : never ? '没有更早的数据' : '-' };
    }),
    note: chart.trend?.notes[n] ?? '',
    day: total ? '' : String(rows[row]?.[0] ?? ''),
    late: !!cell?.late && !total && row === rows.length - 1,
    days: rows.map(r => String(r[0] ?? '')),
    points,
  };
}

/** The small line in a box of w by h; a day without a number leaves a gap. */
export function sparkline(points: (number | null)[], w: number, h: number, pad = 3): string {
  const known = points.filter((v): v is number => v !== null);
  const low = Math.min(...known);
  const high = Math.max(...known);
  const x = (i: number) => (points.length < 2 ? w / 2 : pad + ((w - 2 * pad) * i) / (points.length - 1));
  const y = (v: number) => (high === low ? h / 2 : h - pad - ((h - 2 * pad) * (v - low)) / (high - low));
  return points.map((v, i) => {
    if (v === null) return '';
    const start = i === 0 || points[i - 1] === null;
    const to = `${x(i).toFixed(1)} ${y(v).toFixed(1)}`;
    // Alone between two gaps it is a dot.
    return start ? `M${to}${points[i + 1] === null || i === points.length - 1 ? `L${to}` : ''}` : `L${to}`;
  }).join('');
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

/** What a chart has a colour each for: its parts, its slices, or its numbers when there are several. */
export function partsOf(chart: ChartInput): string[] {
  const kind = chartKind(chart.type);
  if (kind === 'table' || chart.type === 'indicator' || !chart.rows?.length) return [];
  if (PIE.has(chart.type)) return pivot(chart).categories;
  const columns = chart.columns ?? [];
  if (columns.some(c => c.role === 'series')) return pivot(chart).series.map(s => s.name);
  const measures = columns.filter(c => c.role === 'measure').map(c => c.label);
  return kind === 'echarts' && measures.length > 1 ? measures : [];
}

/** The colour a part is drawn in, by its name or else by its place. */
export function partColor(chart: ChartInput, name: string, at: number): string {
  const own = chart.partColors?.[name];
  if (own) return own;
  if (chart.type === DUAL && at === 1 && chart.rightColor) return chart.rightColor;
  const colors = chart.colors?.length ? chart.colors : PALETTE;
  return colors[at % colors.length];
}

/** A line of the chart with the number it stands at; those without one are not drawn. */
export function drawnLines(chart: ChartInput): (ChartLine & { at: number })[] {
  return (chart.lines ?? []).flatMap(l => {
    const at = toNumber(l.value ?? (l.key ? chart.lineValues?.[l.key] : null));
    return at === null ? [] : [{ ...l, at }];
  });
}

/** The lowest and highest number one value axis has to show; a stacked bar counts as a whole. */
function reach(chart: ChartInput, right: boolean): [number, number] | null {
  const { categories, series } = pivot(chart);
  const mine = chart.type === DUAL ? series.slice(right ? 1 : 0, right ? 2 : 1) : series;
  const stacked = chart.type.includes('stack');
  const all = stacked
    ? categories.flatMap((_, i) => [1, -1].map(sign => mine.reduce((s, x) => s + (Math.sign(x.values[i] ?? 0) === sign ? x.values[i]! : 0), 0)))
    : mine.flatMap(s => s.values.filter((v): v is number => v !== null));
  return all.length ? [Math.min(...all), Math.max(...all)] : null;
}

/** What the fixed axes cut off now, in words; DataEase itself does not say. */
export function cutOff(chart: ChartInput): { right: boolean; text: string }[] {
  return [false, true].flatMap(right => {
    const axis = right ? chart.axisRight : chart.axis;
    if (!axis || (right && chart.type !== DUAL)) return [];
    const range = reach(chart, right);
    const min = toNumber(axis.min);
    const max = toNumber(axis.max);
    const name = chart.type === DUAL ? (right ? '右轴' : '左轴') : '轴';
    if (!range) return [];
    if (max !== null && range[1] > max) return [{ right, text: `有数据超过${name}的最大值 ${full(max)}，自助报表里会被截掉` }];
    if (min !== null && range[0] < min) return [{ right, text: `有数据低于${name}的最小值 ${full(min)}，自助报表里看不到` }];
    return [];
  });
}

/** Colours a chart takes from the page it stands on. */
export type ChartLook = Pick<DeLook, 'card' | 'text' | 'label' | 'muted' | 'line' | 'tooltip'>;
const PLAIN: ChartLook = { card: '#fff', text: '#1D2129', label: '#4E5969', muted: '#86909C', line: '#E5E6EB', tooltip: '#fff' };

/** Names beside lying bars get smaller instead of running into each other, and grow back with the room. */
export function rowText(option: Record<string, unknown>, height: number): Record<string, unknown> | null {
  const names = option.yAxis as { type?: string; data?: unknown[]; axisLabel?: { fontSize?: number } } | undefined;
  if (names?.type !== 'category' || !names.data?.length) return null;
  const fontSize = Math.max(9, Math.min(names.axisLabel?.fontSize ?? 12, Math.floor((height - 18) / names.data.length)));
  return { yAxis: { axisLabel: { fontSize } } };
}

/** ECharts option for axis and pie charts. */
export function chartOption(chart: ChartInput, look: ChartLook = PLAIN): Record<string, unknown> {
  const { card: CARD, label: LABEL, muted: MUTED, line: LINE } = look;
  const colors = chart.colors?.length ? chart.colors : PALETTE;
  const { categories, series } = pivot(chart);
  const measures = (chart.columns ?? []).filter(c => c.role === 'measure');
  const share = measures.length > 0 && measures.every(c => c.percent !== undefined);
  const digits = measures[0]?.percent ?? 1;
  const places = measures[0]?.places;
  const short = (v: unknown) => (share ? percent(v, digits) : compact(v, places));
  const ink = (name: string, i: number) => partColor(chart, name, i);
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
      valueFormatter: (v: unknown) => (share ? percent(v, digits) : full(v, places)),
      axisPointer: { type: chart.type.startsWith('bar') || chart.type === DUAL ? 'shadow' : 'line', lineStyle: { color: MUTED }, shadowStyle: { color: 'rgba(76,141,246,0.1)' } },
    },
  };
  if (PIE.has(chart.type)) {
    // As the dashboard draws it: in the middle, every part named beside it, so no legend.
    const [outer, hole] = chart.ring ?? [74, chart.type.includes('donut') ? 62 : 0];
    const data = categories.map((name, i) => ({ name, value: series[0]?.values[i] ?? 0, itemStyle: { color: ink(name, i) } }));
    return {
      ...base,
      tooltip: { ...base.tooltip, formatter: (p: { name: string; value: number; percent: number }) => `${p.name}<br/><b>${full(p.value)}</b>（${p.percent}%）` },
      series: [{
        type: 'pie', radius: [`${Math.round(outer * hole) / 100}%`, `${outer}%`], center: ['50%', '50%'], data,
        avoidLabelOverlap: true, percentPrecision: 1,
        label: { show: true, color: LABEL, fontSize: 12, overflow: 'none', formatter: (p: { name: string; percent: number }) => `${p.name.length > 10 ? `${p.name.slice(0, 10)}…` : p.name} ${p.percent.toFixed(1)}%` },
        labelLine: { show: true, length: 10, length2: 8, lineStyle: { color: LINE } },
        itemStyle: { borderColor: CARD, borderWidth: 2 },
        emphasis: { scale: true, scaleSize: 4 },
      }],
    };
  }
  const dual = chart.type === DUAL;
  const horizontal = chart.type.endsWith('-horizontal');
  const area = chart.type.startsWith('area');
  const line = chart.type === 'line' || area;
  const stack = chart.type.includes('stack');
  // Bars that all carry their number may go without a scale, as on the dashboard.
  const scaled = !horizontal || chart.scale !== false;
  const dense = horizontal && categories.length > 8;
  const small = dense ? 11 : 12;
  const days = line ? dayLabels(categories) : null;
  const categoryAxis = {
    type: 'category', data: categories, inverse: horizontal,
    axisLine: { show: !horizontal, lineStyle: { color: LINE } }, axisTick: { show: false },
    axisLabel: { color: MUTED, fontSize: small, ...(horizontal ? { interval: 0, formatter: (name: string) => (name.length > 10 ? `${name.slice(0, 10)}…` : name) } : { hideOverlap: true, ...(line ? { alignMinLabel: 'left', alignMaxLabel: 'right', showMinLabel: true, showMaxLabel: true } : {}), ...(days ? { formatter: (_: string, i: number) => days[i] ?? '' } : {}) }) },
    boundaryGap: !line,
  };
  const scale = (bounds?: ChartAxis) => ({ ...(toNumber(bounds?.min) !== null ? { min: toNumber(bounds!.min) } : {}), ...(toNumber(bounds?.max) !== null ? { max: toNumber(bounds!.max) } : {}) });
  const valueAxis = {
    type: 'value', ...scale(chart.axis), axisLabel: { show: scaled, hideOverlap: true, color: MUTED, fontSize: 12, formatter: (v: number) => (share || (dual && measures[0]?.percent !== undefined) ? percent(v, 0) : compact(v).replace(/\.?0+(?=[万亿]$)/, '')) },
    splitLine: { show: scaled, lineStyle: { color: LINE } },
  };
  const rightAxis = {
    ...valueAxis, min: undefined, max: undefined, ...scale(chart.axisRight), splitLine: { show: false },
    axisLabel: { ...valueAxis.axisLabel, formatter: (v: number) => (measures[1]?.percent !== undefined ? percent(v, 0) : compact(v).replace(/\.?0+(?=[万亿]$)/, '')) },
  };
  const dots = { showSymbol: categories.length <= 60, symbol: 'circle', symbolSize: 5, itemStyle: { borderColor: CARD, borderWidth: 1 } };
  const lines = drawnLines(chart);
  /** A number as the axis it belongs to writes it. */
  const onAxis = (v: number, right: boolean) => {
    const as = measures[right ? 1 : 0];
    return as?.percent !== undefined ? percent(v, as.percent) : v.toLocaleString('zh-CN', { maximumFractionDigits: as?.places ?? (right ? chart.decimalsRight : chart.decimals) ?? 2 });
  };
  const marked = !!chart.extremes && !dual && !horizontal && !stack;
  /** What stands on top of a series: its two ends, and the lines of its axis. */
  const reading = (i: number) => {
    const right = dual && i === 1;
    const mine = i === 0 || right ? lines.filter(l => !!l.right === right) : [];
    return {
      ...(marked ? { markPoint: {
        symbol: 'circle', symbolSize: 7, itemStyle: { color: CARD, borderColor: ink(series[i].name, i), borderWidth: 2 },
        label: { show: true, position: 'top', distance: 6, color: look.text, fontSize: 12, fontWeight: 600, formatter: (p: { value: number }) => onAxis(p.value, false) },
        data: [{ type: 'max', name: '最高' }, { type: 'min', name: '最低' }],
      } } : {}),
      ...(mine.length ? { markLine: {
        symbol: 'none', silent: true, animation: false,
        data: mine.map(l => ({
          name: l.name, yAxis: l.at, lineStyle: { color: l.color || LABEL, type: l.type === 'solid' ? 'solid' : 'dashed', width: 1.5 },
          label: { show: true, position: right ? 'insideEndTop' : 'insideStartTop', color: l.color || LABEL, fontSize: 12, formatter: `${l.name} ${onAxis(l.at, right)}`, textBorderColor: CARD, textBorderWidth: 3 },
        })),
      } } : {}),
    };
  };
  const drawn = series.map((s, i) => (dual && i === 1 ? {
      name: s.name, type: 'line', yAxisIndex: 1, data: s.values, z: 3,
      ...dots, smooth: 0.35,
      lineStyle: { width: 2, color: ink(s.name, i) }, itemStyle: { ...dots.itemStyle, color: ink(s.name, i) },
      tooltip: { valueFormatter: (v: unknown) => shown(v, measures[1]) },
      emphasis: { focus: 'series' }, ...reading(i),
    } : {
      ...(dual ? { tooltip: { valueFormatter: (v: unknown) => shown(v, measures[0]) } } : {}),
      name: s.name, type: line ? 'line' : 'bar', data: s.values, stack: stack ? 'all' : undefined,
      color: ink(s.name, i),
      ...(line ? { ...dots, smooth: 0.35, lineStyle: { width: 2 } } : {}),
      areaStyle: area ? { opacity: 1, color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [
        { offset: 0, color: hexAlpha(ink(s.name, i), 0.28) }, { offset: 1, color: hexAlpha(ink(s.name, i), 0.02) }] } } : undefined,
      ...(line ? {} : chart.barWidth ? { barCategoryGap: `${100 - chart.barWidth}%`, barGap: '10%' } : { barMaxWidth: horizontal ? 18 : 28 }),
      ...(line || stack ? {} : { itemStyle: { borderRadius: horizontal ? [0, 4, 4, 0] : [4, 4, 0, 0] } }),
      // Where they would run into each other some are left out, as on the dashboard.
      ...(!legend && chart.labels && !stack ? { label: { show: true, position: horizontal ? 'right' : 'top', color: LABEL, fontSize: small, formatter: (p: { value: number }) => short(p.value) }, labelLayout: { hideOverlap: true } } : {}),
      emphasis: { focus: 'series' }, ...reading(i),
    }));
  // DataEase piles upright stacks from the top down: the first name is the topmost part.
  const down = stack && !horizontal;
  return {
    ...base,
    ...(down ? { tooltip: { ...base.tooltip, order: 'seriesDesc' } } : {}),
    legend: legend ? { data: series.map(s => s.name),  type: 'scroll', top: 0, left: 'auto', right: 0, icon: 'circle', itemWidth: 8, itemHeight: 8, itemGap: 14, textStyle: { color: LABEL, fontSize: 12 } } : undefined,
    grid: { left: 4, right: horizontal ? 48 : 20, top: (legend ? 30 : 14) + (marked ? 12 : 0), bottom: 4, containLabel: true },
    xAxis: horizontal ? valueAxis : categoryAxis,
    yAxis: horizontal ? categoryAxis : dual ? [valueAxis, rightAxis] : valueAxis,
    series: down ? drawn.reverse() : drawn,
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
