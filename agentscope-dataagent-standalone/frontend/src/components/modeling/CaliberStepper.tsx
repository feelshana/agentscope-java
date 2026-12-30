import type { ReactNode } from 'react';
import { useSearchParams } from 'react-router-dom';
import type { CaliberTable } from '../../api/calibers';
import { namedRows, stepProgress, tableStatus } from './caliberPresentation';
import type { CaliberStep } from './caliberPresentation';

/**
 * spec163 A4: the header of one table's pages. One row of tabs (table description, dimensions,
 * calibers, verification) replaces the old draft → review → verify → publish stepper; the page's
 * own actions sit on the right. Tabs move through the URL like the rest of the caliber page.
 */
export default function CaliberStepper({ table, step, onBack, onCheck, onPublish, onStep, extraAction, actions, hint, lockedReason }: {
  table: CaliberTable; step: CaliberStep; onBack: () => void; onCheck?: () => void; onPublish?: () => void;
  /** Called instead of the URL change for the review and verify tabs, which keep their own item. */
  onStep?: (next: CaliberStep) => void;
  /** Kept for callers of the old stepper; the tabs now open these pages. */
  onDimensions?: () => void;
  onCalibers?: () => void;
  extraAction?: ReactNode;
  /** The page's own buttons (save, new caliber). */
  actions?: ReactNode;
  /** One line under the tabs saying what this page is for. */
  hint?: string;
  /** When set, switching tabs is disabled with this reason (e.g. unsaved changes). */
  lockedReason?: string;
}) {
  const [, setParams] = useSearchParams();
  const p = stepProgress(table);
  const status = tableStatus(table);
  const configurable = table.kind !== 'DETAIL' && !!table.listPath?.startsWith('calibers/');
  const go = (next: CaliberStep) => {
    if ((next === 'review' || next === 'verify') && onStep) { onStep(next); return; }
    setParams(previous => {
      const out = new URLSearchParams(previous);
      out.set('step', next);
      out.delete('item');
      return out;
    });
  };
  const check = () => {
    if (onCheck) { onCheck(); return; }
    setParams(previous => { const out = new URLSearchParams(previous); out.set('check', '1'); return out; });
  };
  const tabs: { id: CaliberStep; label: string; count?: string; show: boolean }[] = [
    { id: 'review', label: table.kind === 'DETAIL' ? '声明' : '表说明', show: true,
      count: p.reviewTotal && p.reviewed < p.reviewTotal ? `${p.reviewed}/${p.reviewTotal}` : undefined },
    { id: 'dimensions', label: '维度', show: configurable },
    { id: 'calibers', label: '口径', show: configurable, count: namedRows(table).length ? String(namedRows(table).length) : undefined },
    { id: 'verify', label: '验证', show: !!table.listPath,
      count: p.verifyTotal ? `${p.passed}/${p.verifyTotal}` : undefined },
  ];
  return <header className="cw-tabs-head">
    <div className="cw-tabs-top">
      <button type="button" className="cw-back" onClick={onBack} aria-label="返回口径总览">
        <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
          <path d="M10 3.5L5.5 8 10 12.5" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
        <span>全部表</span>
      </button>
      <div className="cw-tabs-title mo-grow">
        <strong>{table.subject ?? table.model}</strong>
        <code className="cw-model-inline">{table.model}</code>
        <span className={`cw-status cw-status-${status.tone}`}>{status.label}</span>
      </div>
      {extraAction}
      {onPublish
        ? <button type="button" className="da-btn da-btn-sm da-btn-primary" onClick={onPublish}>去发布</button>
        : <button type="button" className="da-btn da-btn-sm" onClick={check}>发布检查</button>}
    </div>
    <div className="cw-tabs-row">
      <nav className="cw-tabs" role="tablist" aria-label="这张表">
        {tabs.filter(t => t.show).map(t => <button key={t.id} type="button" role="tab" aria-selected={t.id === step}
          className={`cw-tab${t.id === step ? ' cw-tab-on' : ''}`} disabled={!!lockedReason && t.id !== step}
          title={lockedReason && t.id !== step ? lockedReason : undefined} onClick={() => t.id !== step && go(t.id)}>
          {t.label}{t.count && <span className="cw-tab-count">{t.count}</span>}
        </button>)}
      </nav>
      {actions && <div className="cw-tabs-actions">{actions}</div>}
    </div>
    {hint && <p className="da-small cw-tabs-hint">{hint}</p>}
  </header>;
}
