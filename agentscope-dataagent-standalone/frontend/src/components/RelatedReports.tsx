import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { reportHref } from '../utils/reportLink';
import { groupReports, type SourceTable } from '../utils/answerSources';
import { copyText } from '../utils/clipboard';
import Icon from './Icon';

export function ReportLink({ name, id, prefix }: { name: string; id?: string; prefix: string }) {
  const href = reportHref(prefix, id);
  return href
    ? <a href={href} target="_blank" rel="noopener noreferrer" title="在新标签页打开报表">{name} ↗</a>
    : <span>{name}</span>;
}

/** The report of one source table, on its own line so it is seen and clicked easily. */
export function ReportLine({ table, prefix }: { table: SourceTable; prefix: string }) {
  if (!table.reportName) return null;
  return <div className="da-report-line">相关报表：<ReportLink name={table.reportName} id={table.reportId} prefix={prefix} /></div>;
}

/** spec172: map reports to their tables without expanding the answer. */
export default function RelatedReports({ tables, offline, prefix }: {
  tables: SourceTable[]; offline: number; prefix: string;
}) {
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLDivElement>(null);
  const list = useRef<HTMLDivElement>(null);
  const id = useId();
  const groups = groupReports(tables);
  function dismiss() {
    setOpen(false);
    trigger.current?.focus({ preventScroll: true });
  }
  useLayoutEffect(() => {
    const button = trigger.current, popup = panel.current;
    if (!open || !button || !popup) return;
    const thread = button.closest('.da-chat-scroll');
    function place() {
      if (!button || !popup) return;
      const rect = button.getBoundingClientRect();
      const bounds = thread?.getBoundingClientRect();
      if (bounds && (rect.bottom < bounds.top || rect.top > bounds.bottom)) {
        setOpen(false);
        return;
      }
      const above = rect.top - 18, below = (bounds?.bottom ?? window.innerHeight) - rect.bottom - 18;
      const scroll = list.current;
      const height = Math.min(400, popup.offsetHeight + (scroll ? scroll.scrollHeight - scroll.clientHeight : 0));
      const up = below < height && above > below;
      const right = Math.min(window.innerWidth, bounds?.right ?? window.innerWidth);
      Object.assign(popup.style, {
        left: Math.max(10, Math.min(rect.left - 8, right - popup.offsetWidth - 10)) + 'px',
        top: (up ? rect.top - 8 : rect.bottom + 8) + 'px',
        maxHeight: Math.min(400, up ? above : Math.max(below, Math.min(210, window.innerHeight - rect.bottom - 18))) + 'px',
        transform: up ? 'translateY(-100%)' : 'none',
      });
    }
    const outside = (event: PointerEvent) => {
      if (!popup.contains(event.target as Node) && !button.contains(event.target as Node)) setOpen(false);
    };
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !event.isComposing) {
        event.preventDefault();
        event.stopPropagation();
        dismiss();
      }
    };
    place();
    popup.focus({ preventScroll: true });
    thread?.addEventListener('scroll', place);
    window.addEventListener('resize', place);
    document.addEventListener('pointerdown', outside, true);
    document.addEventListener('keydown', escape, true);
    return () => {
      thread?.removeEventListener('scroll', place);
      window.removeEventListener('resize', place);
      document.removeEventListener('pointerdown', outside, true);
      document.removeEventListener('keydown', escape, true);
    };
  }, [open]);

  return <>
    <button type="button" ref={trigger} className="da-resource" aria-expanded={open}
      aria-controls={open ? id : undefined} aria-haspopup="dialog" onClick={() => setOpen(!open)}>
      <Icon name="table" />原始表<span>{groups.length}</span>
    </button>
    {open && createPortal(
      <div ref={panel} id={id} className="da-report-popup" tabIndex={-1} role="dialog" aria-label="原始表与关联报表"
        onBlur={event => {
          const next = event.relatedTarget;
          if (!next || next === trigger.current || event.currentTarget.contains(next)) return;
          // The HTTP clipboard fallback briefly focuses a textarea outside the popup.
          queueMicrotask(() => { if (next.isConnected) setOpen(false); });
        }}>
        <header><b>原始表与关联报表</b><span>{groups.length} 张表</span>
          <button type="button" aria-label="关闭原始表" onClick={dismiss}><Icon name="close" size="sm" /></button>
        </header>
        <div ref={list} className="da-report-scroll">
          {groups.map(({ name, reports, count }) => <section key={name}>
            {reports.map(t => <div className="da-report-name" key={t.reportId || t.reportName}>
              <ReportLink name={t.reportName} id={t.reportId} prefix={prefix} />
              {!reportHref(prefix, t.reportId) && <small>暂无链接</small>}
            </div>)}
            <TableName name={name} count={count} />
            {!reports.length && <small>未关联报表</small>}
          </section>)}
          {offline > 0 && <p>另有 {offline} 项线下填报，无原始表</p>}
        </div>
      </div>, document.body)}
  </>;
}

function TableName({ name, count }: { name: string; count: number }) {
  const [status, setStatus] = useState<'copied' | 'failed'>();
  useEffect(() => {
    if (status !== 'copied') return;
    const timer = window.setTimeout(() => setStatus(undefined), 1800);
    return () => window.clearTimeout(timer);
  }, [status]);
  return <>
    <div className="da-report-table">
      <code title={name}>{name}</code>
      {count > 0 && <small>{count} 项口径</small>}
      <button type="button" aria-label={`复制表名 ${name}`} title="复制表名"
        onClick={() => void copyText(name).then(() => setStatus('copied'), () => setStatus('failed'))}>
        {status === 'copied' ? <span role="status">已复制</span> : <Icon name="copy" size="sm" />}
      </button>
    </div>
    {status === 'failed' && <div role="alert">复制未成功，请选中表名复制。</div>}
  </>;
}
