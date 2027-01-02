import { createContext, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties, type PointerEvent, type ReactNode } from 'react';
import { init, use } from 'echarts/core';
import { BarChart, LineChart, PieChart } from 'echarts/charts';
import { GridComponent, LegendComponent, MarkLineComponent, MarkPointComponent, TooltipComponent } from 'echarts/components';
import { LabelLayout } from 'echarts/features';
import { CanvasRenderer } from 'echarts/renderers';
import type { DeBlock, DeChartData, DeLook, DeRange, DeRender } from '../../api/dataease';
import ChartSketch from './ChartSketch';
import { chartKind, chartOption, cutOff, dayLabels, full, indicator, partColor, quickRanges, rowText, shown, sparkline, trendCell } from '../../utils/deChart';

// Only what chartOption draws with: all of ECharts is three times as much to read.
use([BarChart, LineChart, PieChart, GridComponent, LegendComponent, MarkLineComponent, MarkPointComponent, TooltipComponent, LabelLayout, CanvasRenderer]);

export interface PickedChart { viewId: string; title: string }

/** What stands on a chart besides the chart: how to change the picked one, and what each of them shows. */
export interface CanvasTools {
  /** Buttons of the picked chart. */
  buttons: (viewId: string) => ReactNode;
  /** The name of the picked chart as something to change; null leaves it as it is. */
  title: (viewId: string) => ReactNode | null;
  words: (viewId: string, picked: boolean) => ReactNode;
}

/** Colours of the page the charts stand on; nothing means the plain light ones. */
const Look = createContext<DeLook | undefined>(undefined);

function EChart({ chart }: { chart: DeChartData }) {
  const look = useContext(Look);
  const ref = useRef<HTMLDivElement | null>(null);
  const option = useMemo(() => chartOption(chart, look), [chart, look]);
  useEffect(() => {
    if (!ref.current) return;
    const instance = init(ref.current, undefined, { renderer: 'canvas' });
    const box = ref.current;
    instance.setOption(option, true);
    const observer = new ResizeObserver(() => {
      instance.resize();
      const names = rowText(option, box.clientHeight);
      if (names) instance.setOption(names);
    });
    observer.observe(box);
    return () => { observer.disconnect(); instance.dispose(); };
  }, [option]);
  return <div ref={ref} className="des-echart" />;
}

function Indicator({ chart, title }: { chart: DeChartData; title?: ReactNode }) {
  const k = indicator(chart);
  return (
    <div className="des-kpi">
      <div className="des-kpi-label" title={chart.title || k.label}>{title ?? (chart.title || k.label)}</div>
      <div className="des-kpi-value" style={{ ...wide(k.value), ...(chart.numberColor ? { color: chart.numberColor } : {}) }}>{k.value}</div>
    </div>
  );
}

/** Long numbers are written smaller, not cut. */
const wide = (text: string) => ({ '--len': Math.max(6, text.length) }) as CSSProperties;

/** Key figures with their comparisons and a small line; pointing at the line shows that day. */
function Cells({ chart }: { chart: DeChartData }) {
  const [over, setOver] = useState<{ cell: number; row: number } | null>(null);
  const count = Math.max(0, (chart.columns ?? []).length - 1);
  const across = Math.max(1, Math.min(chart.trend?.perRow ?? 4, count));
  const point = (cell: number, e: PointerEvent<HTMLDivElement>, days: number) => {
    const box = e.currentTarget.getBoundingClientRect();
    const row = Math.max(0, Math.min(days - 1, Math.round(((e.clientX - box.left) / box.width) * (days - 1))));
    if (over?.cell !== cell || over.row !== row) setOver({ cell, row });
  };
  return (
    <div className={`des-cells ${chart.trend?.stacked ? 'is-stacked' : ''}`} style={{ gridTemplateColumns: `repeat(${across}, minmax(0, 1fr))`, '--de-sep': chart.trend?.separator || 'transparent' } as CSSProperties}>
      {Array.from({ length: count }, (_, n) => {
        const at = over?.cell === n ? over.row : null;
        const c = trendCell(chart, n, at);
        const days = dayLabels(c.days) ?? c.days;
        const last = days.length - 1;
        const x = days.length < 2 ? 50 : 1.5 + (97 * (at ?? 0)) / last;
        return (
          <div key={n} className={`des-cell ${n % across ? '' : 'is-first'}`}>
            <div className="des-cell-name"><span title={c.label}>{c.label}</span>{c.note && <i role="note" tabIndex={0} title={c.note} aria-label={c.note}>?</i>}</div>
            <div className="des-cell-value" style={wide(c.value)}>{c.value}</div>
            {c.compares.length > 0 && <div className="des-cell-compares">{c.compares.map(x => <span key={x.label}>{x.label} <b>{x.text}</b></span>)}</div>}
            <div className="des-spark" onPointerMove={e => point(n, e, days.length)} onPointerLeave={() => setOver(null)}>
              <svg viewBox="0 0 200 40" preserveAspectRatio="none" role="img" aria-label={`${c.label}走势，${c.days[0]} 至 ${c.days[last]}`}>
                <path d={sparkline(c.points, 200, 40)} fill="none" stroke={partColor(chart, c.label, n)} strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" vectorEffect="non-scaling-stroke" />
              </svg>
              {at !== null && <i style={{ left: `${x}%` }} />}
            </div>
            <div className="des-cell-days"><span>{days[0]}</span>{at !== null ? <b>{days[at]}</b> : c.late ? <em title="最后一天的数比前两周最低的一天还少一半以上">{days[last]} 可能还没更新完</em> : null}{!(at === null && c.late) && <span>{days[last]}</span>}</div>
          </div>
        );
      })}
    </div>
  );
}

/** Nothing came back; once in a while that is not what the dataset has, so it can be asked again. */
const Nothing = ({ onRetry }: { onRetry?: () => void }) => (
  <div className="des-empty-chart"><span>当前时间范围内没有数据</span>
    {onRetry && <button type="button" className="des-link" onClick={e => { e.stopPropagation(); onRetry(); }} onKeyDown={e => e.stopPropagation()}>重试</button>}</div>
);

function Table({ chart }: { chart: DeChartData }) {
  const cols = chart.columns ?? [];
  const rows = chart.rows ?? [];
  // As wide as in the dashboard: with set widths a long text is cut, without them it pushes the rest aside.
  const widths = chart.widths?.length === cols.length ? chart.widths : null;
  const whole = widths ? Math.max(100, widths.reduce((sum, w) => sum + w, 0)) : 100;
  return (
    <div className="des-table-wrap">
      <table className={`des-table ${widths ? 'is-fixed' : ''}`} style={widths ? { width: `${whole}%` } : undefined}>
        {widths && <colgroup>{widths.map((w, i) => <col key={i} style={{ width: `${(w / whole) * 100}%` }} />)}</colgroup>}
        <thead><tr>{cols.map((c, i) => <th key={i} className={c.role === 'measure' ? 'num' : ''}>{c.label}</th>)}</tr></thead>
        <tbody>
          {rows.map((r, i) => (
            <tr key={i}>{r.map((v, j) => <td key={j} className={cols[j]?.role === 'measure' ? 'num' : ''} title={typeof v === 'string' && v.length > 12 ? v : undefined}>{cols[j]?.role === 'measure' ? shown(v, cols[j]) : (v === null || v === '' ? '-' : v)}</td>)}</tr>
          ))}
        </tbody>
      </table>
      {chart.cut && <div className="des-table-more">这里只显示前 {rows.length} 行，在自助报表里往下滚动可以看更多</div>}
    </div>
  );
}

/** A chart on its way; one that takes long says so, or its card looks like it has nothing to show. */
function Pending({ chart }: { chart: DeChartData }) {
  const [long, setLong] = useState(false);
  useEffect(() => {
    const t = window.setTimeout(() => setLong(true), 6000);
    return () => window.clearTimeout(t);
  }, []);
  const number = chartKind(chart.type) === 'indicator';
  return (
    <div className={`des-chart-pending ${number ? 'is-number' : ''}`} aria-busy="true">
      {number && <div className="des-kpi-label" title={chart.title}>{chart.title}</div>}
      <ChartSketch type={chart.type} cells={chart.trend?.percent.length} />
      {long && <span role="status">取数较慢，请稍候</span>}
    </div>
  );
}

function ChartBody({ chart, title, onRetry }: { chart: DeChartData; title?: ReactNode; onRetry?: (viewId: string) => void }) {
  if (chart.pending && !chart.rows) return <Pending chart={chart} />;
  if (chart.error) return <div className="des-chart-error"><b>{chart.late ? '取数超时' : '图表读取失败'}</b><span>{chart.late ? '这个数据集查询很慢，一分钟内没有返回' : chart.error}</span>
    {onRetry && <button type="button" className="des-link" onClick={e => { e.stopPropagation(); onRetry(chart.viewId); }} onKeyDown={e => e.stopPropagation()}>重试</button>}</div>;
  const kind = chartKind(chart.type);
  if (kind === 'indicator') return <Indicator chart={chart} title={title} />;
  if (kind === 'unsupported') return <div className="des-empty-chart">此类图表请在仪表盘配置中查看</div>;
  if (!chart.rows?.length) return <Nothing onRetry={onRetry && (() => onRetry(chart.viewId))} />;
  if (kind === 'table') return <Table chart={chart} />;
  if (kind === 'cells') return <Cells chart={chart} />;
  return <EChart chart={chart} />;
}

/** The year is the first thing to go where there is no room for both dates. */
const Day = ({ value }: { value: string }) => <span title={value}><span className="des-year">{value.slice(0, 5)}</span>{value.slice(5)}</span>;

function RangeControl({ range, onChange, disabled, note = '只改变这里的查看范围；仪表盘保存的默认范围不变。' }: { range: DeRange; onChange?: (r: { from: string; to: string }) => void; disabled?: boolean; note?: string }) {
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement | null>(null);
  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) setOpen(false); };
    window.addEventListener('mousedown', close);
    return () => window.removeEventListener('mousedown', close);
  }, [open]);
  const pick = (r: { from: string; to: string }) => { setOpen(false); onChange?.(r); };
  return (
    <div className="des-range" ref={box}>
      <span className="des-range-label">{range.label}</span>
      <button type="button" className="des-range-btn" disabled={disabled || !onChange} onClick={() => setOpen(v => !v)} aria-expanded={open}>
        <svg width="14" height="14" viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M7 2v2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2h-2V2h-2v2H9V2H7Zm12 8H5v10h14V10Z" /></svg>
        <Day value={range.from} /><span className="des-muted">至</span><Day value={range.to} />
      </button>
      {open && (
        <div className="des-range-pop" role="dialog" aria-label="选择时间范围">
          <div className="des-range-quick">
            {quickRanges(new Date()).map(q => {
              const on = q.from === range.from && q.to === range.to;
              return <button key={q.label} type="button" className={on ? 'is-on' : ''} aria-pressed={on} onClick={() => pick(q)}>{q.label}</button>;
            })}
          </div>
          <div className="des-range-note">{note}</div>
        </div>
      )}
    </div>
  );
}

function Block({ block, range, selected, spot, tools, onSelect, onRange, onUnbound, onRetry, note, loading }: {
  block: DeBlock; tools?: CanvasTools; range: DeRange | null; selected: boolean; spot: { id: string } | null; loading: boolean; onRetry?: (viewId: string) => void;
  onSelect?: (c: PickedChart | null) => void; onRange?: (r: { from: string; to: string }) => void; onUnbound?: (viewId: string, right: boolean) => void; note?: string;
}) {
  const card = useRef<HTMLDivElement | null>(null);
  // Picked in the list: bring it into view.
  useEffect(() => { if (selected) card.current?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); }, [selected]);
  // Just changed: go where it is now, and point it out for a moment.
  const here = spot !== null && spot.id === block.chart?.viewId;
  const [flash, setFlash] = useState(false);
  useEffect(() => {
    if (!here) return;
    card.current?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    setFlash(true);
    const t = window.setTimeout(() => setFlash(false), 2400);
    return () => { window.clearTimeout(t); setFlash(false); };
  }, [here, spot]);
  if (block.kind === 'text') {
    const size = block.fontSize ?? 14;
    const title = size >= 20;
    // A section heading carries its own mark in DataEase; here the bar beside it is drawn.
    const [head, ...rest] = (block.text ?? '').replace(/^\s*▍\s*/, '').split('\n').map(t => t.trim()).filter(Boolean);
    return (
      <div className={`des-text ${title ? 'is-title' : 'is-section'} ${block.background ? 'is-boxed' : ''}`} style={{ background: block.background, alignItems: block.align === 'center' ? 'center' : 'flex-start', textAlign: block.align }}>
        <div className="des-text-head">
          {!title && <i className="des-section-bar" />}
          <span style={{ fontSize: title ? Math.min(size, 26) : Math.max(15, Math.min(size, 18)) }}>{head}</span>
        </div>
        {rest.length > 0 && <div className="des-text-sub" title={rest.join(' · ')}>{rest.join(' · ')}</div>}
      </div>
    );
  }
  if (block.kind === 'query') {
    return <div className="des-card des-query" style={block.background ? { background: block.background } : undefined}>{range ? <RangeControl range={range} onChange={onRange} disabled={loading} note={note} /> : <span className="des-muted">查询组件</span>}</div>;
  }
  if (block.kind === 'chart' && block.chart) {
    const chart = block.chart;
    const picked = { viewId: chart.viewId, title: chart.title };
    const kpi = chartKind(chart.type) === 'indicator';
    const title = selected ? tools?.title(chart.viewId) : null;
    const words = tools?.words(chart.viewId, selected);
    return (
      <div ref={card} className={`des-card des-chart ${selected ? 'is-selected' : ''} ${flash ? 'is-changed' : ''} ${onSelect ? 'is-selectable' : ''}`}
        // Picked, it holds buttons of its own.
        role={onSelect ? selected ? 'group' : 'button' : undefined} tabIndex={onSelect ? 0 : undefined}
        aria-label={onSelect ? `${selected ? '已选中' : '选中图表'}：${chart.title}` : undefined}
        onClick={() => { if (!selected) onSelect?.(picked); }}
        onKeyDown={e => { if (onSelect && !selected && e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); onSelect(picked); } }}>
        {(!kpi || selected) && <div className={`des-chart-head ${kpi ? 'is-over' : ''}`}>{!kpi && (title ?? <span className="des-chart-title" title={chart.title}>{chart.title}</span>)}{selected && tools?.buttons(chart.viewId)}</div>}
        {!kpi && !chart.pending && !chart.error && cutOff(chart).map(c => (
          <div key={String(c.right)} className="des-cut" role="note">{c.text}
            {onUnbound && <button type="button" className="des-link" onClick={e => { e.stopPropagation(); onUnbound(chart.viewId, c.right); }} onKeyDown={e => e.stopPropagation()}>恢复自动</button>}
          </div>
        ))}
        <div className="des-chart-body"><ChartBody chart={chart} title={title ?? undefined} onRetry={onRetry} /></div>
        {words}
      </div>
    );
  }
  return <div className="des-card des-other"><span className="des-muted">{block.title || '组件'}：请在仪表盘配置中查看</span></div>;
}

/** The page's own colours, under the names the styles of this canvas use. */
function colours(look?: DeLook): CSSProperties {
  if (!look) return {};
  return {
    '--de-card': look.card, '--de-title': look.title, '--de-subtitle': look.subtitle, '--de-text': look.text, '--de-label': look.label, '--de-muted': look.muted,
    '--de-accent': look.accent, '--de-edge': look.edge, '--de-head': look.head, '--de-stripe': look.stripe,
    '--de-input': look.input, '--de-input-text': look.inputText, '--de-input-border': look.inputBorder,
  } as CSSProperties;
}

/** The dashboard as DataEase lays it out: a 72-column grid, rows about 1.5 columns tall. */
export default function DeCanvas({ page, loading = false, selected, spot = null, tools, onSelect, onRange, onUnbound, onRetry, note }: {
  page: DeRender; loading?: boolean; selected?: string | null; tools?: CanvasTools;
  /** A chart that was just changed; a new object each time, to go there once more. */
  spot?: { id: string } | null;
  /** Asks again for the data of a chart that did not get any. */
  onRetry?: (viewId: string) => void;
  onSelect?: (c: PickedChart | null) => void; onRange?: (r: { from: string; to: string }) => void;
  /** Gives an axis its own scale back, where the data has outgrown the fixed one. */
  onUnbound?: (viewId: string, right: boolean) => void;
  /** Said under the date choices: what picking one does and does not change. */
  note?: string;
}) {
  const ref = useRef<HTMLDivElement | null>(null);
  const [width, setWidth] = useState(1000);
  useLayoutEffect(() => {
    if (!ref.current) return;
    const observer = new ResizeObserver(entries => setWidth(Math.max(320, entries[0].contentRect.width)));
    observer.observe(ref.current);
    return () => observer.disconnect();
  }, []);
  const columns = page.columns || 72;
  const cell = width / columns;
  const row = Math.max(16, Math.min(26, cell * 1.5));
  const height = page.blocks.reduce((m, b) => Math.max(m, (b.y - 1 + b.h) * row), 0);
  return (
    <Look.Provider value={page.look}>
    <div className={`des-canvas ${loading ? 'is-loading' : ''} ${page.dark ? 'is-dark' : ''}`} style={{ background: page.background, ...colours(page.look) }}
      // A click beside the charts is about none of them.
      onClick={e => { if (selected && !(e.target as Element).closest('.des-chart, .des-query')) onSelect?.(null); }}>
      <div ref={ref} className="des-grid" style={{ height }}>
        {page.blocks.map(b => (
          <div key={b.id} className="des-slot" style={{ left: (b.x - 1) * cell, top: (b.y - 1) * row, width: b.w * cell, height: b.h * row }}>
            <Block block={b} range={page.range} loading={loading} selected={!!selected && b.chart?.viewId === selected}
              spot={spot} tools={tools} onSelect={onSelect} onRange={onRange} onUnbound={onUnbound} onRetry={onRetry} note={note} />
          </div>
        ))}
      </div>
    </div>
    </Look.Provider>
  );
}
