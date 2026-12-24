import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import * as echarts from 'echarts';
import type { DeBlock, DeChartData, DeRange, DeRender } from '../../api/dataease';
import { chartKind, chartOption, full, indicator, quickRanges } from '../../utils/deChart';

export interface PickedChart { viewId: string; title: string }

function EChart({ chart }: { chart: DeChartData }) {
  const ref = useRef<HTMLDivElement | null>(null);
  const option = useMemo(() => chartOption(chart), [chart]);
  useEffect(() => {
    if (!ref.current) return;
    const instance = echarts.init(ref.current, undefined, { renderer: 'canvas' });
    instance.setOption(option, true);
    const observer = new ResizeObserver(() => instance.resize());
    observer.observe(ref.current);
    return () => { observer.disconnect(); instance.dispose(); };
  }, [option]);
  return <div ref={ref} className="des-echart" />;
}

function Indicator({ chart }: { chart: DeChartData }) {
  const k = indicator(chart);
  return (
    <div className="des-kpi">
      <div className="des-kpi-label">{chart.title || k.label}</div>
      <div className="des-kpi-value" title={k.raw === null ? '' : full(k.raw)}>{k.value}</div>
      {chart.title && k.label !== chart.title && <div className="des-kpi-sub">{k.label}</div>}
    </div>
  );
}

function Table({ chart }: { chart: DeChartData }) {
  const cols = chart.columns ?? [];
  const rows = chart.rows ?? [];
  if (!rows.length) return <div className="des-empty-chart">当前时间范围内没有数据</div>;
  return (
    <div className="des-table-wrap">
      <table className="des-table">
        <thead><tr>{cols.map((c, i) => <th key={i} className={c.role === 'measure' ? 'num' : ''}>{c.label}</th>)}</tr></thead>
        <tbody>
          {rows.map((r, i) => (
            <tr key={i}>{r.map((v, j) => <td key={j} className={cols[j]?.role === 'measure' ? 'num' : ''}>{cols[j]?.role === 'measure' ? full(v) : (v === null || v === '' ? '-' : v)}</td>)}</tr>
          ))}
        </tbody>
      </table>
      {chart.total !== undefined && chart.total > rows.length && <div className="des-table-more">共 {chart.total} 行，这里显示前 {rows.length} 行</div>}
    </div>
  );
}

function ChartBody({ chart }: { chart: DeChartData }) {
  if (chart.pending) return <div className="des-chart-pending"><i /><i /><i /></div>;
  if (chart.error) return <div className="des-chart-error"><b>图表读取失败</b><span>{chart.error}</span></div>;
  const kind = chartKind(chart.type);
  if (kind === 'indicator') return <Indicator chart={chart} />;
  if (kind === 'table') return <Table chart={chart} />;
  if (kind === 'unsupported') return <div className="des-empty-chart">此类图表请在仪表盘配置中查看</div>;
  if (!chart.rows?.length) return <div className="des-empty-chart">当前时间范围内没有数据</div>;
  return <EChart chart={chart} />;
}

function RangeControl({ range, onChange, disabled }: { range: DeRange; onChange?: (r: { from: string; to: string }) => void; disabled?: boolean }) {
  const [open, setOpen] = useState(false);
  const [from, setFrom] = useState(range.from);
  const [to, setTo] = useState(range.to);
  const box = useRef<HTMLDivElement | null>(null);
  useEffect(() => { setFrom(range.from); setTo(range.to); }, [range.from, range.to]);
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
        {range.from} <span className="des-muted">至</span> {range.to}
      </button>
      {open && (
        <div className="des-range-pop" role="dialog" aria-label="选择时间范围">
          <div className="des-range-quick">
            {quickRanges(new Date()).map(q => <button key={q.label} type="button" onClick={() => pick(q)}>{q.label}</button>)}
          </div>
          <div className="des-range-custom">
            <input type="date" value={from} max={to} onChange={e => setFrom(e.target.value)} aria-label="开始日期" />
            <span className="des-muted">至</span>
            <input type="date" value={to} min={from} onChange={e => setTo(e.target.value)} aria-label="结束日期" />
            <button type="button" className="des-btn des-btn-primary des-btn-sm" disabled={!from || !to || from > to} onClick={() => pick({ from, to })}>确定</button>
          </div>
          <div className="des-range-note">只改变这里的查看范围；仪表盘保存的默认范围不变。</div>
        </div>
      )}
    </div>
  );
}

const QUICK = ['换成折线图', '换成柱状图', '只看前 5', '删除这个图'];

function Block({ block, range, selected, onSelect, onRange, onQuick, loading }: {
  block: DeBlock; range: DeRange | null; selected: boolean; loading: boolean;
  onSelect?: (c: PickedChart | null) => void; onRange?: (r: { from: string; to: string }) => void; onQuick?: (c: PickedChart, action: string) => void;
}) {
  if (block.kind === 'text') {
    const size = block.fontSize ?? 14;
    const title = size >= 20;
    const [head, ...rest] = (block.text ?? '').split('\n').map(t => t.trim()).filter(Boolean);
    return (
      <div className={`des-text ${title ? 'is-title' : 'is-section'}`} style={{ alignItems: block.align === 'center' ? 'center' : 'flex-start', textAlign: block.align }}>
        <div className="des-text-head">
          {!title && <i className="des-section-bar" />}
          <span style={{ fontSize: title ? Math.min(size, 26) : Math.max(15, Math.min(size, 18)) }}>{head}</span>
        </div>
        {rest.length > 0 && <div className="des-text-sub" title={rest.join(' · ')}>{rest.join(' · ')}</div>}
      </div>
    );
  }
  if (block.kind === 'query') {
    return <div className="des-card des-query">{range ? <RangeControl range={range} onChange={onRange} disabled={loading} /> : <span className="des-muted">查询组件</span>}</div>;
  }
  if (block.kind === 'chart' && block.chart) {
    const chart = block.chart;
    const picked = { viewId: chart.viewId, title: chart.title };
    const kpi = chartKind(chart.type) === 'indicator';
    return (
      <div className={`des-card des-chart ${selected ? 'is-selected' : ''} ${onSelect ? 'is-selectable' : ''}`}
        role={onSelect ? 'button' : undefined} tabIndex={onSelect ? 0 : undefined} aria-pressed={onSelect ? selected : undefined}
        aria-label={onSelect ? `选中图表：${chart.title}` : undefined}
        onClick={() => onSelect?.(selected ? null : picked)}
        onKeyDown={e => { if (onSelect && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); onSelect(selected ? null : picked); } }}>
        {!kpi && <div className="des-chart-head"><span className="des-chart-title" title={chart.title}>{chart.title}</span></div>}
        <div className="des-chart-body"><ChartBody chart={chart} /></div>
        {selected && onQuick && (
          <div className="des-quick" onClick={e => e.stopPropagation()}>
            <span className="des-quick-tag">AI 修改</span>
            {QUICK.filter(q => !(kpi && q !== '删除这个图')).map(q => <button key={q} type="button" onClick={() => onQuick(picked, q)}>{q}</button>)}
          </div>
        )}
      </div>
    );
  }
  return <div className="des-card des-other"><span className="des-muted">{block.title || '组件'}：请在仪表盘配置中查看</span></div>;
}

/** The dashboard as DataEase lays it out: a 72-column grid, rows about 1.5 columns tall. */
export default function DeCanvas({ page, loading = false, selected, onSelect, onRange, onQuick }: {
  page: DeRender; loading?: boolean; selected?: string | null;
  onSelect?: (c: PickedChart | null) => void; onRange?: (r: { from: string; to: string }) => void; onQuick?: (c: PickedChart, action: string) => void;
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
    <div className={`des-canvas ${loading ? 'is-loading' : ''}`} style={{ background: page.background }}>
      <div ref={ref} className="des-grid" style={{ height }}>
        {page.blocks.map(b => (
          <div key={b.id} className="des-slot" style={{ left: (b.x - 1) * cell, top: (b.y - 1) * row, width: b.w * cell, height: b.h * row }}>
            <Block block={b} range={page.range} loading={loading} selected={!!selected && b.chart?.viewId === selected}
              onSelect={onSelect} onRange={onRange} onQuick={onQuick} />
          </div>
        ))}
      </div>
    </div>
  );
}

/** Placeholder shown while the first version is being generated. */
export function DeCanvasSkeleton() {
  const slots = [[1, 1, 48, 3], [49, 1, 24, 3], [1, 5, 18, 6], [19, 5, 18, 6], [37, 5, 18, 6], [55, 5, 18, 6], [1, 12, 36, 12], [37, 12, 36, 12], [1, 25, 72, 10]];
  return (
    <div className="des-skeleton" aria-hidden="true">
      {slots.map(([x, y, w, h], i) => (
        <div key={i} className="des-skel" style={{ left: `${((x - 1) / 72) * 100}%`, top: (y - 1) * 20, width: `${(w / 72) * 100}%`, height: h * 20 }}><i /></div>
      ))}
    </div>
  );
}
