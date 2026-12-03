import type { ReactNode } from 'react';
import type { CaliberTable } from '../../api/calibers';
import { caliberStage, stepProgress } from './caliberPresentation';
import type { CaliberStep } from './caliberPresentation';

/** spec153: the table being worked on and where it stands in draft → review → verify → publish. */
export default function CaliberStepper({ table, step, onBack, onCheck, onPublish, onStep, extraAction }: {
  table: CaliberTable; step: CaliberStep; onBack: () => void; onCheck: () => void; onPublish?: () => void;
  onStep?: (next: CaliberStep) => void;
  extraAction?: ReactNode;
}) {
  const p = stepProgress(table);
  const stage = caliberStage(table);
  const canSwitch = stage !== 'draft' && !!table.listPath && !!onStep;
  const items: { id: string; label: string; done: boolean; on: boolean; target?: CaliberStep }[] = [
    { id: 'draft', label: '起草', done: stage !== 'draft', on: false },
    { id: 'review', label: `核对 ${p.reviewed}/${p.reviewTotal}`, done: p.reviewed === p.reviewTotal && !table.conflicts.length && !p.problems, on: step === 'review', target: 'review' },
    { id: 'verify', label: `验证 ${p.passed}/${p.verifyTotal}`, done: stage === 'ready', on: step === 'verify', target: 'verify' },
    { id: 'ready', label: '发布', done: table.published === 'CURRENT' && stage === 'ready', on: false },
  ];
  return <header className="cw-stepper">
    <button type="button" className="cw-back" onClick={onBack} aria-label="返回口径概览">
      <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
        <path d="M10 3.5L5.5 8 10 12.5" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
      <span>返回口径</span>
    </button>
    <span className="cw-stepper-sep" aria-hidden="true" />
    <div className="cw-stepper-title mo-grow">
      <strong>{table.subject ?? table.model}</strong>
      <span className="da-small">{table.documents.length ? table.documents.map(d => `《${d}》`).join('、') : '无对应文档'}</span>
    </div>
    <ol className="cw-stepper-steps" aria-label="阶段">
      {items.map(i => {
        const clickable = canSwitch && i.target && !i.on;
        return <li key={i.id} className={i.on ? 'cw-ss-on' : i.done ? 'cw-ss-done' : ''} aria-current={i.on ? 'step' : undefined}>
          {clickable ? <button type="button" className="cw-ss-btn" onClick={() => onStep(i.target!)}>
            {i.done ? '✓ ' : ''}{i.label}
          </button> : <>{i.done && !i.on ? '✓ ' : ''}{i.label}</>}
        </li>;
      })}
    </ol>
    {extraAction}
    {stage === 'ready' && table.published !== 'CURRENT' && onPublish
      ? <button type="button" className="da-btn da-btn-sm da-btn-primary" onClick={onPublish}>去发布</button>
      : <button type="button" className="da-btn da-btn-sm" onClick={onCheck}>发布检查</button>}
  </header>;
}
