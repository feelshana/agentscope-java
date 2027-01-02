import type { ReactNode } from 'react';
import { TREND, chartKind } from '../../utils/deChart';

const LINE = 'M2 44 C14 40 18 24 30 27 S48 44 60 31 S82 10 98 15';
const stroke = (d: string) => <path d={d} fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" vectorEffect="non-scaling-stroke" />;

/** Bars as high as the list says, in percent, over the whole width. */
function columns(heights: number[]): ReactNode {
  const step = 100 / heights.length;
  return heights.map((h, i) => <rect key={i} x={i * step + step * 0.24} y={56 - h * 0.5} width={step * 0.52} height={h * 0.5} rx="1.2" />);
}

function shape(type: string): ReactNode {
  if (type.startsWith('pie')) {
    const width = type.includes('donut') ? 9 : 22;
    return <circle cx="50" cy="30" r={type.includes('donut') ? 19 : 11} fill="none" stroke="currentColor" strokeWidth={width} strokeDasharray={type.includes('donut') ? '68 3 30 3 12 3.4' : '38 1.5 18 1.5 8 2'} />;
  }
  if (type.startsWith('area')) return <><path d={`${LINE} L98 58 L2 58 Z`} opacity=".35" />{stroke(LINE)}</>;
  if (type === 'line') return stroke(LINE);
  if (type === 'chart-mix') return <><g opacity=".55">{columns([46, 62, 40, 74, 58, 82])}</g>{stroke('M8 30 C24 14 34 26 50 20 S78 6 92 12')}</>;
  if (type.endsWith('horizontal')) return [92, 70, 54, 38, 24].map((w, i) => <rect key={i} x="2" y={4 + i * 11} width={w} height="6" rx="1.2" />);
  if (type.includes('stack')) return <>{columns([40, 58, 34, 70, 52, 80])}<g opacity=".4">{[40, 58, 34, 70, 52, 80].map((h, i) => <rect key={i} x={i * 16.67 + 4} y={56 - h * 0.5 - 11} width="8.67" height="10" />)}</g></>;
  return columns([44, 66, 38, 80, 56, 92, 62]);
}

/**
 * What kind of chart comes here, drawn in one quiet colour: while its data is read, and in small pictures of a page.
 * cells: how many figures an indicator trend holds.
 */
export default function ChartSketch({ type, cells = 3 }: { type: string; cells?: number }) {
  const kind = chartKind(type);
  if (type === TREND || kind === 'cells') return <div className="des-sketch is-cells">{Array.from({ length: Math.min(Math.max(cells, 1), 4) }, (_, i) => <span key={i}><b /><i /><svg viewBox="0 0 100 60" preserveAspectRatio="none">{stroke(LINE)}</svg></span>)}</div>;
  if (kind === 'indicator') return <div className="des-sketch is-number"><b /><i /></div>;
  if (kind === 'table') return <div className="des-sketch is-table">{[0, 1, 2, 3, 4].map(i => <span key={i}><i /><i /><i /></span>)}</div>;
  return <svg className="des-sketch" viewBox="0 0 100 60" preserveAspectRatio={type.startsWith('pie') ? 'xMidYMid meet' : 'none'} fill="currentColor" aria-hidden="true">{shape(type)}</svg>;
}

const FIGURES = ['indicator', TREND];
const USUAL = ['indicator', 'indicator', 'indicator', 'line', 'bar'];

/** A dashboard as a small picture: its key figures on top, its first charts below, in its own look. */
export function PageSketch({ types, theme }: { types?: string[] | null; theme?: string | null }) {
  const known = !!types?.length;
  const all = known ? types! : USUAL;
  const trend = all.includes(TREND);
  const figures = trend ? [TREND] : all.filter(t => FIGURES.includes(t)).slice(0, 4);
  const charts = all.filter(t => !FIGURES.includes(t)).slice(0, figures.length ? 2 : 4);
  return (
    <div className={`des-page-sketch is-${known ? theme || 'light' : 'unknown'}`} aria-hidden="true">
      <header><i /><i /></header>
      {figures.length > 0 && <div className={`is-figures ${charts.length ? '' : 'is-all'}`}>{figures.map((t, i) => <div key={i}><ChartSketch type={t} /></div>)}</div>}
      {charts.length > 0 && <div className="is-charts">{charts.map((t, i) => <div key={i}><ChartSketch type={t} /></div>)}</div>}
    </div>
  );
}
