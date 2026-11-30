import { useEffect, useId, useState } from 'react';
import type { Confirmation, ConfirmationAnswer } from '../../api/draftReview';

type Choice = number | 'none' | 'own';

const JOIN_TYPE_MAP: Record<string, { label: string; ratio: string }> = {
  MANY_TO_ONE: { label: '多对一', ratio: 'N : 1' },
  ONE_TO_MANY: { label: '一对多', ratio: '1 : N' },
  MANY_TO_MANY: { label: '多对多', ratio: 'N : N' },
  ONE_TO_ONE: { label: '一对一', ratio: '1 : 1' },
};

export interface RelationPreview {
  leftTable: string;
  leftCol: string;
  rightTable: string;
  rightCol: string;
  ratio: string;
}

/**
 * Turns internal schema enums (e.g. `join_type 为 MANY_TO_ONE`) into business-readable text and a
 * visual cardinality badge, without changing the raw rule submitted back to the agent.
 */
export function humanizeOptionRule(rule: string, label: string): { detail: string; ratio?: string } {
  let ratio: string | undefined;
  let cleaned = rule;
  for (const [token, info] of Object.entries(JOIN_TYPE_MAP)) {
    const withPrefix = new RegExp(`[，,]?\\s*join_type\\s*[为=:]\\s*${token}`, 'gi');
    if (withPrefix.test(cleaned)) {
      ratio = info.ratio;
      cleaned = cleaned.replace(withPrefix, label.includes(info.label) ? '' : `，关系基数：${info.label}`);
      continue;
    }
    const bare = new RegExp(`\\b${token}\\b`, 'g');
    if (bare.test(cleaned)) {
      ratio = info.ratio;
      cleaned = cleaned.replace(bare, info.label);
    }
  }
  if (!ratio) {
    if (/多对一/.test(label + rule)) ratio = 'N : 1';
    else if (/一对多/.test(label + rule)) ratio = '1 : N';
    else if (/多对多/.test(label + rule)) ratio = 'N : N';
    else if (/一对一/.test(label + rule)) ratio = '1 : 1';
  }
  const trimmed = cleaned.trim().replace(/[，,]+$/, '');
  return { detail: trimmed === label.trim() ? '' : trimmed, ratio };
}

/** Extracts a structured `leftTable.leftCol = rightTable.rightCol` relation preview if present. */
export function extractRelationPreview(options: { label: string; rule: string }[]): RelationPreview | null {
  for (const option of options) {
    const combined = `${option.rule} ${option.label}`;
    const match = combined.match(/([^\s,，。：:()（）="']+)\.([A-Za-z0-9_]+)\s*(?:=|关联)\s*([^\s,，。：:()（）="']+)\.([A-Za-z0-9_]+)/);
    if (!match) continue;
    const { ratio } = humanizeOptionRule(option.rule, option.label);
    return {
      leftTable: match[1],
      leftCol: match[2],
      rightTable: match[3],
      rightCol: match[4],
      ratio: ratio ?? 'N : 1',
    };
  }
  return null;
}

/**
 * spec092 §7: "需要你确定的部分" as one card inside the conversation, one question at a time like
 * a coding agent asking. The first option is recommended; answers are handed to the assistant
 * together once the last question is answered or left for later.
 */
export default function ConfirmationCards({ questions, onSubmit }: {
  questions: Confirmation[];
  onSubmit: (answers: ConfirmationAnswer[]) => void;
}) {
  const [index, setIndex] = useState(0);
  const [choice, setChoice] = useState<Choice>(0);
  const [own, setOwn] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [answers, setAnswers] = useState<ConfirmationAnswer[]>([]);
  const optionGroup = useId();
  const current = questions[index];

  const next = (answer: ConfirmationAnswer | null) => {
    const collected = answer ? [...answers, answer] : answers;
    if (index + 1 >= questions.length) { setAnswers([]); setIndex(0); onSubmit(collected); return; }
    setAnswers(collected); setIndex(index + 1); setChoice(0); setOwn(''); setError(null);
  };
  const confirm = () => {
    if (!current) return;
    if (choice === 'own' && !own.trim()) { setError('写下你的口径，或选择其他选项'); return; }
    next({
      id: current.id,
      answer: choice === 'none' ? null : choice === 'own' ? own.trim() : current.options[choice].rule,
      dismissed: choice === 'none',
    });
  };

  useEffect(() => {
    if (!current) return;
    const onKeyDown = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement | null;
      if (target && (target.tagName === 'TEXTAREA' || target.tagName === 'INPUT' && (target as HTMLInputElement).type !== 'radio' || target.isContentEditable)) return;
      if (event.metaKey || event.ctrlKey || event.altKey) return;
      const num = Number(event.key);
      if (num >= 1 && num <= current.options.length) {
        event.preventDefault();
        setChoice(num - 1);
        setError(null);
      } else if (event.key === 'Enter' && choice !== 'own') {
        event.preventDefault();
        confirm();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  });

  if (!current) return null;
  const relationPreview = extractRelationPreview(current.options);
  const hasMore = index + 1 < questions.length;
  const option = (key: Choice, title: string, detail?: string, recommended = false, ratio?: string, quiet = false) => {
    const active = choice === key;
    return <label key={String(key)}
      className="mc-opt" data-on={active}
      style={{
        display: 'flex', gap: 10, alignItems: 'flex-start',
        padding: quiet ? '7px 10px' : '9px 12px', borderRadius: 9, cursor: 'pointer', marginTop: 6,
        border: active ? '1.5px solid var(--da-primary)' : '1px solid var(--da-border)',
        background: active ? 'var(--da-primary-subtle)' : quiet ? 'transparent' : 'var(--da-surface)',
        transition: 'border-color .14s ease, background-color .14s ease',
      }}>
      <input type="radio" name={optionGroup} checked={active} onChange={() => { setChoice(key); setError(null); }} style={{ marginTop: 3, accentColor: 'var(--da-primary)', flex: 'none' }} />
      <span style={{ flex: 1, minWidth: 0, fontSize: quiet ? 12.5 : 13 }}>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
          <span style={{ fontWeight: active ? 620 : quiet ? 450 : 550, color: active ? 'var(--da-primary)' : quiet ? 'var(--da-text-2)' : 'var(--da-text)' }}>{title}</span>
          {ratio && <span style={{ padding: '0 6px', borderRadius: 5, fontSize: 11, fontWeight: 650, fontFamily: 'var(--da-mono, ui-monospace, monospace)', background: active ? '#fff' : 'var(--da-surface-sunken)', color: active ? 'var(--da-primary)' : 'var(--da-text-2)', border: '1px solid var(--da-border)' }}>{ratio}</span>}
          {recommended && <span className="da-badge">推荐</span>}
        </span>
        {detail && <span style={{ display: 'block', marginTop: 2, fontSize: 12, color: 'var(--da-text-muted)' }}>{detail}</span>}
      </span>
    </label>;
  };

  return <section aria-label="需要你确定的部分" style={{
    border: '1px solid color-mix(in srgb, var(--da-primary) 22%, var(--da-border))',
    borderLeft: '3.5px solid var(--da-primary)',
    borderRadius: 12, overflow: 'hidden',
    background: 'var(--da-surface)',
    boxShadow: '0 2px 10px rgba(15, 23, 42, .05)',
    fontSize: 13,
  }}>
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '10px 14px', background: 'var(--da-surface-sunken)', borderBottom: '1px solid var(--da-border)' }}>
      <span style={{ padding: '2px 8px', borderRadius: 6, background: 'var(--da-primary-subtle)', color: 'var(--da-primary)', fontSize: 11.5, fontWeight: 650, fontVariantNumeric: 'tabular-nums' }}>
        需要你决定 · {index + 1} / {questions.length}
      </span>
      <strong style={{ fontSize: 13.5, fontWeight: 650, flex: 1, minWidth: 0 }}>{current.question}</strong>
      {current.source === 'caliber'
        ? <span style={{ padding: '2px 8px', borderRadius: 6, background: '#efeafd', color: '#5b45b8', fontSize: 11, fontWeight: 600, flex: 'none' }}>口径清单 · 答复写回清单</span>
        : <span style={{ fontSize: 11.5, color: '#b45309', flex: 'none' }}>会影响统计结果</span>}
    </div>
    <div style={{ padding: '12px 14px 13px' }}>
      {relationPreview && <div style={{
        display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: 8,
        padding: '9px 12px', marginBottom: 10, borderRadius: 9,
        background: 'var(--da-surface-sunken)', border: '1px solid var(--da-border)', fontSize: 12.5,
      }}>
        <span style={{ padding: '2px 8px', borderRadius: 6, background: 'var(--da-primary-subtle)', color: 'var(--da-primary)', fontWeight: 650 }}>{relationPreview.leftTable}</span>
        <code style={{ color: 'var(--da-primary)', fontWeight: 680, fontSize: 12 }}>
          {relationPreview.leftCol} ── {relationPreview.ratio} ── {relationPreview.rightCol}
        </code>
        <span style={{ padding: '2px 8px', borderRadius: 6, background: '#fff', border: '1px solid var(--da-border)', color: 'var(--da-text)', fontWeight: 600 }}>{relationPreview.rightTable}</span>
      </div>}
      {current.basis && <div style={{ fontSize: 12, color: 'var(--da-text-muted)', marginBottom: 6, lineHeight: 1.55 }}>依据：{current.basis}</div>}
      {current.options.map((o, i) => {
        const { detail, ratio } = humanizeOptionRule(o.rule, o.label);
        return option(i, o.label, detail || undefined, i === 0, ratio);
      })}
      <div style={{ marginTop: 8, paddingTop: 6, borderTop: '1px dashed var(--da-border)' }}>
        {option('own', '自己写', undefined, false, undefined, true)}
        {choice === 'own' && <textarea className="da-input" rows={2} maxLength={500} value={own} autoFocus
          onChange={e => { setOwn(e.target.value); setError(null); }} placeholder="写下你要的口径"
          style={{ width: '100%', boxSizing: 'border-box', marginTop: 6 }} />}
        {option('none', '不采用', '不设这条口径，删除这个问题', false, undefined, true)}
      </div>
      {error && <div role="alert" style={{ fontSize: 12, color: 'var(--da-danger)', marginTop: 6 }}>{error}</div>}
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center', marginTop: 12 }}>
        <span style={{ fontSize: 11.5, color: 'var(--da-text-muted)' }}>
          {answers.length > 0 ? `已确定 ${answers.length} 题，最后一题后一起交给助手`
            : current.options.length > 1 ? `快捷键：1–${current.options.length} 选择 · Enter 确认` : '快捷键：Enter 确认'}
        </span>
        <div style={{ display: 'flex', flexShrink: 0, gap: 8, marginInlineStart: 'auto' }}>
          <button type="button" className="da-btn da-btn-sm" onClick={() => next(null)}>稍后</button>
          <button type="button" className="da-btn da-btn-primary da-btn-sm" onClick={confirm}>
            {hasMore ? `确认并看第 ${index + 2} 项 →` : '确定'}
          </button>
        </div>
      </div>
    </div>
  </section>;
}
