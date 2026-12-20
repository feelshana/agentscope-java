/**
 * Draws DataEase chart data (columns + rows, as the platform's render endpoint returns them) the
 * way the dashboard reads in DataEase: same chart kinds, its colours when the chart has them.
 */

export interface ChartColumn { label: string; role: 'dimension' | 'measure' }
export interface ChartInput {
  type: string; title: string; colors?: string[];
  columns?: ChartColumn[]; rows?: (string | number | null)[][]; total?: number; error?: string;
}

export const PALETTE = ['#1664FF', '#1AC6FF', '#FF8A00', '#3CC780', '#7442D4', '#FFC400', '#304D77', '#B48DEB', '#009488', '#FF7DDA'];

const AXIS = new Set(['bar', 'bar-horizontal', 'bar-stack', 'bar-group', 'line', 'area', 'area-stack']);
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

/** Full number with thousands separators, for tables and tooltips. */
export function full(v: unknown): string {
  const n = toNumber(v);
  if (n === null) return v === null || v === undefined || v === '' ? '-' : String(v);
  return n.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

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
  const dims = cols.map((c, i) => (c.role === 'dimension' ? i : -1)).filter(i => i >= 0);
  const measures = cols.map((c, i) => (c.role === 'measure' ? i : -1)).filter(i => i >= 0);
  const label = (v: unknown) => (v === null || v === undefined || v === '' ? '(空)' : String(v));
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

const MUTED = '#86909C';
const LINE = '#E5E6EB';

/** ECharts option for axis and pie charts. */
export function chartOption(chart: ChartInput): Record<string, unknown> {
  const colors = chart.colors?.length ? chart.colors : PALETTE;
  const { categories, series } = pivot(chart);
  const legend = series.length > 1;
  const base = {
    color: colors,
    animationDuration: 500,
    textStyle: { fontFamily: 'inherit' },
    tooltip: {
      trigger: PIE.has(chart.type) ? 'item' : 'axis',
      confine: true,
      valueFormatter: (v: unknown) => full(v),
      axisPointer: { type: chart.type.startsWith('bar') ? 'shadow' : 'line', lineStyle: { color: '#C9CDD4' }, shadowStyle: { color: 'rgba(22,100,255,0.06)' } },
    },
  };
  if (PIE.has(chart.type)) {
    const donut = chart.type.includes('donut');
    const data = categories.map((name, i) => ({ name, value: series[0]?.values[i] ?? 0 }));
    const total = data.reduce((s, d) => s + (d.value ?? 0), 0);
    return {
      ...base,
      tooltip: { ...base.tooltip, formatter: (p: { name: string; value: number; percent: number }) => `${p.name}<br/><b>${full(p.value)}</b>（${p.percent}%）` },
      legend: { type: 'scroll', orient: 'vertical', left: '62%', right: 8, top: 'middle', icon: 'circle', itemWidth: 8, itemHeight: 8, itemGap: 10, textStyle: { color: '#4E5969', fontSize: 12 },
        formatter: (name: string) => { const d = data.find(x => x.name === name); return `${name.length > 10 ? `${name.slice(0, 10)}…` : name}  ${total ? ((100 * (d?.value ?? 0)) / total).toFixed(1) : 0}%`; } },
      title: donut ? { text: compact(total), subtext: '合计', left: '34%', top: '42%', textAlign: 'center', textStyle: { fontSize: 18, fontWeight: 600, color: '#1D2129' }, subtextStyle: { color: MUTED, fontSize: 12 }, itemGap: 2 } : undefined,
      series: [{
        type: 'pie', radius: donut ? ['50%', '74%'] : ['0%', '72%'], center: ['35%', '52%'], data,
        avoidLabelOverlap: true, label: { show: false }, labelLine: { show: false },
        itemStyle: { borderColor: '#fff', borderWidth: 2, borderRadius: donut ? 4 : 0 },
        emphasis: { scale: true, scaleSize: 4 },
      }],
    };
  }
  const horizontal = chart.type === 'bar-horizontal';
  const area = chart.type.startsWith('area');
  const line = chart.type === 'line' || area;
  const stack = chart.type.includes('stack');
  const categoryAxis = {
    type: 'category', data: categories, inverse: horizontal,
    axisLine: { show: !horizontal, lineStyle: { color: LINE } }, axisTick: { show: false },
    axisLabel: { color: MUTED, fontSize: 12, ...(horizontal ? { width: 96, overflow: 'truncate', interval: 0 } : { hideOverlap: true }) },
    boundaryGap: !line,
  };
  const valueAxis = {
    type: 'value', axisLabel: { color: MUTED, fontSize: 12, formatter: (v: number) => compact(v) },
    splitLine: { lineStyle: { color: LINE, type: 'dashed' } },
  };
  return {
    ...base,
    legend: legend ? { top: 0, right: 0, icon: 'roundRect', itemWidth: 10, itemHeight: 4, textStyle: { color: '#4E5969', fontSize: 12 } } : undefined,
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
      itemStyle: line ? undefined : { borderRadius: horizontal ? [0, 4, 4, 0] : [4, 4, 0, 0] },
      label: horizontal && series.length === 1 ? { show: true, position: 'right', color: '#4E5969', fontSize: 12, formatter: (p: { value: number }) => compact(p.value) } : undefined,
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

/** Quick ranges for the date component. */
export function quickRanges(today: Date): { label: string; from: string; to: string }[] {
  const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  const days = (n: number) => { const d = new Date(today); d.setDate(d.getDate() - n); return d; };
  const monthStart = new Date(today.getFullYear(), today.getMonth(), 1);
  const lastStart = new Date(today.getFullYear(), today.getMonth() - 1, 1);
  const lastEnd = new Date(today.getFullYear(), today.getMonth(), 0);
  return [
    { label: '近 7 天', from: iso(days(6)), to: iso(today) },
    { label: '近 30 天', from: iso(days(29)), to: iso(today) },
    { label: '本月', from: iso(monthStart), to: iso(today) },
    { label: '上月', from: iso(lastStart), to: iso(lastEnd) },
    { label: '近 90 天', from: iso(days(89)), to: iso(today) },
  ];
}
