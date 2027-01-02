import type { OutlineBlock } from '../../api/dataease';
import { TREND } from '../../utils/deChart';
import { typeLabel } from '../../utils/dataeaseOutline';
import ChartSketch from './ChartSketch';
import Icon from './DesIcon';

export type Drafted = { type: string; title: string; dataset: string };

/** The outline while it is being written: which step it is at, and every chart as soon as it is thought of. */
export default function DraftWait({ steps, at, doing, elapsed, drafted, blocks, onStop, onSkip }: {
  steps: readonly { key: string; label: string; detail: string }[]; at: number; doing: string | null; elapsed: number; drafted: Drafted[]; blocks: OutlineBlock[];
  onStop: () => void;
  /** Goes on without the assistant; not offered any more once its outline is there. */
  onSkip?: () => void;
}) {
  const places = Math.max(0, 5 - drafted.length);
  const name = (id: string) => (blocks.length > 1 ? blocks.find(b => b.id === id)?.name ?? '' : '');
  return (
    <div className="des-wait">
      <div className="des-wait-head" role="status">
        <ol>{steps.map((s, i) => <li key={s.key} className={i < at ? 'is-done' : i === at ? 'is-active' : ''} aria-current={i === at ? 'step' : undefined}><i>{i < at ? <Icon name="check" size={12} /> : i === at ? <span className="des-mini-spin" /> : i + 1}</i>{s.label}</li>)}</ol>
        <span>{doing ?? steps[at]?.detail}，已用 {elapsed} 秒</span>
        {onSkip && <button type="button" className="des-btn des-btn-ghost des-btn-sm" title="不等 AI，按字段类型直接配图" onClick={onSkip}>按字段类型生成</button>}
        <button type="button" className="des-btn des-btn-sm" onClick={onStop}>停止</button>
      </div>
      <div className="des-wait-grid">
        {drafted.map((c, i) => (
          <article key={i} className={`is-known ${c.type === TREND ? 'is-wide' : ''}`}>
            <header><b title={c.title}>{c.title}</b><small>{[typeLabel(c.type), name(c.dataset)].filter(Boolean).join(' · ')}</small></header>
            <ChartSketch type={c.type} />
          </article>
        ))}
        {Array.from({ length: places }, (_, i) => <article key={`p${i}`} className={!drafted.length && !i ? 'is-wide' : ''} aria-hidden="true"><ChartSketch type={!drafted.length && !i ? TREND : ['area', 'bar-horizontal', 'line', 'bar', 'pie-donut'][(drafted.length + i) % 5]} /></article>)}
      </div>
    </div>
  );
}
