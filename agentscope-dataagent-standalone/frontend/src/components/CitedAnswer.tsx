import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ComponentProps, type ReactNode } from 'react';
import AnswerContent from './AnswerContent';
import Icon from './Icon';
import LongQuestion from './LongQuestion';
import { CaliberCard, caliberCards } from './CaliberCards';
import RelatedReports, { ReportLine, ReportLink } from './RelatedReports';
import { useReportUrlPrefix } from '../api/reports';
import { FileList, filesForAnswer, type AnswerFile } from './AnswerFiles';
import './CitedAnswer.css';
import './AnswerActions.css';
import {
  answerSources, citationKindLabel, citeNumbers, markQuestion, answerTables, sourceCatalog, superscript, tablesBehind, withCitations,
  type AnswerSource, type Citation,
} from '../utils/answerSources';

interface ToolLike { name: string; input?: string; result?: string }

type Evidence = { sources: AnswerSource[]; question?: string };
export type SourceDetail = { answerId: string; trigger: HTMLButtonElement } & (
  | { view: 'files'; files: AnswerFile[] }
  | (Evidence & { view: 'catalog'; catalog: AnswerSource[] })
  | (Evidence & { view: 'citation'; index: number; citation: Citation })
);

type Props = Omit<ComponentProps<typeof AnswerContent>, 'children' | 'onCite' | 'activeCitation'> & {
  answerId: string;
  answer: string;
  selected?: SourceDetail;
  onSource: (detail: SourceDetail) => void;
  tools: ToolLike[];
  question?: string;
  pending?: boolean;
  failed?: boolean;
  children?: ReactNode;
  actions?: ReactNode;
};

/** Citations, the footer and the inspector all refer to the same receipts for this answer. */
export default function CitedAnswer({
  answerId, answer, selected, onSource, tools, question, pending, failed, children, actions, ...rest
}: Props) {
  const sources = useMemo(() => pending ? [] : answerSources(tools), [tools, pending]);
  const citations = useMemo(() => failed || !answer || !sources.length ? [] : citeNumbers(answer, sources, question ?? ''),
    [answer, sources, question, failed]);
  const text = useMemo(() => withCitations(answer, citations), [answer, citations]);
  const catalog = useMemo(() => failed ? [] : sourceCatalog(sources, citations), [sources, citations, failed]);
  const related = useMemo(() => answerTables(catalog), [catalog]);
  const reportPrefix = useReportUrlPrefix(related.tables.some(t => t.reportId));
  // A failed or textless turn can still have files that were saved before it stopped.
  const files = useMemo(() => pending ? [] : filesForAnswer(tools, sources), [tools, sources, pending]);
  const hasResources = files.length > 0 || catalog.length > 0;
  return <>
    {answer && <AnswerContent {...rest} activeCitation={selected?.view === 'citation' ? selected.index : undefined}
      onCite={(index, trigger) => {
        const citation = citations[index];
        if (citation) onSource({ view: 'citation', answerId, index, citation, trigger, sources, question });
      }}>{text}</AnswerContent>}
    {children}
    {related.offline > 0 && !related.tables.length && <small className="da-offline-note">线下填报，无原始表</small>}
    {(actions || hasResources) && <div className="da-answer-actions">
      {actions}
      {hasResources && <div className="da-resources" role="group" aria-label="本轮资料">
        {related.tables.length > 0 && <RelatedReports {...related} prefix={reportPrefix} />}
        {files.length > 0 && <button type="button" className="da-resource" aria-pressed={selected?.view === 'files'}
          title="查看和下载查询数据与分析文件"
          onClick={e => onSource({ view: 'files', answerId, trigger: e.currentTarget, files })}>
          <Icon name="downloadFolder" />文件<span>{files.length}</span>
        </button>}
        {catalog.length > 0 && <button type="button" className="da-resource" aria-pressed={selected?.view === 'catalog'}
          title="查看查询与计算依据"
          onClick={e => onSource({ view: 'catalog', answerId, trigger: e.currentTarget, catalog, sources, question })}>
          <Icon name="sourceLayers" />来源<span>{catalog.length}</span>
        </button>}
      </div>}
    </div>}
  </>;
}

function SourceCatalog({ catalog, prefix, onSelect }: {
  catalog: AnswerSource[];
  prefix: string;
  onSelect: (source: AnswerSource, trigger: HTMLButtonElement) => void;
}) {
  return <div className="da-source-catalog">
    {catalog.map(s => {
      const math = s.kind === 'compute' || s.kind === 'python';
      const conditions = s.conditions.filter(c => c.value !== s.period);
      const names = Array.isArray(s.caliber?.calibers) ? s.caliber.calibers.map(c => c?.name).filter(Boolean) : [];
      const origins = math
        ? !!s.tables?.length && <div>取自　{s.tables.map(t => t.reportName || t.table).join('、')}</div>
        : s.tables?.map((t, i) => <div key={i}>
          {t.reportName && <ReportLink name={t.reportName} id={t.reportId} prefix={prefix} />}
          <div>原始表　{t.table}</div>
        </div>);
      return <section key={s.id}>
        <h3><span>{s.id}</span>{math ? '计算依据' : s.kind === 'companion' ? '附带查询' : '查询结果'}</h3>
        {(math || s.kind === 'companion' || (!s.tables?.length && !s.offline?.length)) && <strong>{s.label}</strong>}
        {(s.tables?.length ?? 0) > 3
          ? <details><summary>原始表与关联报表</summary>{origins}</details>
          : origins}
        {!!s.offline?.length && <div>线下填报　{s.offline.join('、')}</div>}
        {names.length > 0 && <div>口径　{names.join('、')}</div>}
        {s.period && <div>账期　{s.period}</div>}
        {conditions.length > 0 && <div>条件　{conditions.map(c => c.value).join(' · ')}</div>}
        {s.limits?.map(note => <div key={note} className="da-source-limit">{note}</div>)}
        <button type="button" onClick={e => onSelect(s, e.currentTarget)}>
          {math ? '查看计算明细' : '查看数据与口径'}<Icon name="chevron" size="sm" />
        </button>
      </section>;
    })}
  </div>;
}

const SECTION = { margin: '12px 0 4px', fontWeight: 600, fontSize: 13 } as const;
const MUTED = { color: 'var(--da-text-muted)' } as const;
const MAX_ROWS = 50;

/** The source of one number, or of one listed source, read-only. */
export function SourcePanel({ detail, onClose }: { detail: SourceDetail; onClose: () => void }) {
  const { trigger } = detail;
  const [checked, setChecked] = useState<AnswerSource>();
  const previous = useRef<HTMLButtonElement>();
  const back = useRef<HTMLButtonElement>(null);
  const files = detail.view === 'files' ? detail.files : undefined;
  const catalog = detail.view === 'catalog' ? detail.catalog : undefined;
  const citation = detail.view === 'citation' ? detail.citation : undefined;
  const sources = detail.view === 'files' ? [] : detail.sources;
  const question = detail.view === 'files' ? undefined : detail.question;
  const source = checked ?? sources.find(s => s.id === citation?.source);
  const reportPrefix = useReportUrlPrefix(sources.some(s => s.tables?.some(t => t.reportId)));
  useLayoutEffect(() => {
    if (checked) back.current?.focus({ preventScroll: true });
    else previous.current?.focus({ preventScroll: true });
  }, [checked]);
  const panel = useRef<HTMLElement>(null);
  useEffect(() => {
    if (trigger.matches(':focus-visible')) panel.current?.querySelector('button')?.focus({ preventScroll: true });
    const handleKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.defaultPrevented || document.querySelector('dialog[open]')) return;
      if (event.target !== trigger && event.target !== document.body && !panel.current?.contains(event.target as Node)) return;
      event.preventDefault();
      onClose();
    };
    document.addEventListener('keydown', handleKey);
    return () => document.removeEventListener('keydown', handleKey);
  }, [trigger, onClose]);
  const cards = source?.raw ? caliberCards([source.raw]) : [];
  const caliber = cards[0];
  const behind = source ? tablesBehind(source, citation, sources) : { tables: [], offline: [] };
  const limits = citation?.basis
    ? [...new Set(citation.basis.flatMap(b => sources.find(s => s.id === b.source)?.limits ?? []))]
    : source?.limits ?? [];
  return (
    <aside ref={panel} aria-label={files ? '本轮文件' : '答案来源'} className="da-source-panel">
      <header className="da-source-heading">
        {checked
          ? <button ref={back} type="button" title="返回全部来源" aria-label="返回全部来源" onClick={() => setChecked(undefined)}><Icon name="back" size="sm" /></button>
          : <span className="da-source-icon"><Icon name={files ? 'downloadFolder' : 'sourceLayers'} /></span>}
        <h2 aria-live="polite">
          {files ? `本轮文件（${files.length}）` : citation ? `「${citation.text}」的来源`
            : catalog && !checked ? `数据来源（${catalog.length}）` : '来源'}
          {source ? ` ${superscript(source.id)}` : ''}
        </h2>
        <button type="button" aria-label={files ? '关闭文件' : '关闭来源'} title="关闭" onClick={onClose}><Icon name="close" size="sm" /></button>
      </header>
      {catalog && <div className="da-source-body" hidden={!!checked}>
        <SourceCatalog catalog={catalog} prefix={reportPrefix} onSelect={(s, button) => {
          previous.current = button;
          setChecked(s);
        }} />
      </div>}
      {(!catalog || checked) && <div className="da-source-body">
        {files && <FileList files={files} />}
        {citation && (
          <div style={{ ...MUTED, marginTop: 4 }}>
            {citationKindLabel(citation.kind)}
            {citation.kind === 'conversion' && citation.from ? `：由 ${citation.from} 换算` : ''}
            {citation.kind === 'computation' ? `：来自本轮${source?.kind === 'compute' ? '平台计算（compute）' : ' run_python '}的输出` : ''}
            {citation.kind === 'unverified' ? '：本轮查询结果和计算输出里都没有找到这个数，请以查询数据为准。' : ''}
          </div>
        )}
        {source && source.kind !== 'python' && <>
          {(source.table || behind.tables.length > 0 || behind.offline.length > 0 || source.period || source.catalogPeriod || caliber) && <>
            <div style={SECTION}>出处</div>
            <div className="da-source-origin">
              {source.table && behind.tables.length === 0 && behind.offline.length === 0 && <div>表：{source.table}{source.kind === 'companion' ? `（${source.label}）` : ''}</div>}
              {behind.tables.map((t, i) => <div key={i}>
                <ReportLine table={t} prefix={reportPrefix} />
                原始表：{t.table}
              </div>)}
              {behind.offline.length > 0 && <div>{behind.offline.join('、')}：线下填报，无原始表</div>}
              {source.period && <div>账期：{source.period}{source.periodBasis ? `（${source.periodBasis}）` : ''}</div>}
              {source.catalogPeriod && <div>名称核对依据：发布时采样期 {source.catalogPeriod}</div>}
              {caliber?.document && <div>业务文档：{caliber.document}</div>}
              {caliber?.version !== undefined && <div>知识库发布版本：v{caliber.version}</div>}
            </div>
          </>}
          {limits.length > 0 && <div className="da-source-limit">
            <strong>查询结果已截断</strong>
            {limits.map(note => <div key={note}>{note}</div>)}
            请缩小时间范围或减少分组后重查，再核对完整结果。
          </div>}
          <div style={SECTION}>数据</div>
          <DataTable source={source} citation={citation} />
          {caliber && <><div style={SECTION}>口径</div><CaliberCard item={caliber} /></>}
          {(source.conditions.length > 0 || source.unused.length > 0) && <>
            <div style={SECTION}>条件怎么来的</div>
            {question && (
              <LongQuestion text={question} compact>
                {markQuestion(question, source).map((part, i) => part.mark === 'condition'
                  ? <mark key={i} style={{ background: '#dbeafe', padding: '0 2px' }}>{part.text}</mark>
                  : part.mark === 'unused'
                    ? <span key={i} title="未使用" style={{ textDecoration: 'line-through', color: '#b45309' }}>{part.text}</span>
                    : <span key={i}>{part.text}</span>)}
              </LongQuestion>
            )}
            <ul style={{ margin: '4px 0', paddingLeft: 18 }}>
              {source.conditions.map((c, i) => (
                <li key={i}>
                  {c.word ? <>「{c.word}」→ </> : null}{c.column}＝{c.value}
                  <span style={{ ...MUTED, marginLeft: 6 }}>（{c.source}）</span>
                </li>
              ))}
              {source.unused.map(w => <li key={`u-${w}`} style={{ color: '#b45309' }}>「{w}」未使用：没有用作筛选条件</li>)}
            </ul>
          </>}
        </>}
        {source?.kind === 'compute' && <>
          <div style={SECTION}>计算 SQL</div>
          <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{source.code ?? '（没有记录 SQL）'}</pre>
        </>}
        {source?.kind === 'python' && <>
          <div style={SECTION}>计算代码</div>
          <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{source.code ?? '（没有记录代码）'}</pre>
          <div style={SECTION}>输出</div>
          <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{source.output}</pre>
        </>}
        {source && source.kind !== 'python' && source.args !== undefined && (
          <details style={{ marginTop: 12 }}>
            <summary style={MUTED}>技术详情</summary>
            <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{JSON.stringify(source.args, null, 2)}</pre>
          </details>
        )}
      </div>}
    </aside>
  );
}

function DataTable({ source, citation }: { source: AnswerSource; citation?: Citation }) {
  const viewport = useRef<HTMLDivElement>(null);
  const match = useRef<HTMLTableCellElement>(null);
  // Include the cited row even when it lies outside the first preview page.
  const start = Math.floor((citation?.cell?.row ?? 0) / MAX_ROWS) * MAX_ROWS;
  const rows = source.rows.slice(start, start + MAX_ROWS);
  useLayoutEffect(() => {
    const cell = match.current;
    const area = viewport.current;
    if (!cell || !area) return;
    const rect = cell.getBoundingClientRect();
    const box = area.getBoundingClientRect();
    if (rect.bottom > box.bottom) area.scrollTop = rect.top - box.top - area.clientHeight / 2;
    if (rect.right > box.right) area.scrollLeft = rect.right - box.right + 12;
  }, [citation]);
  if (source.rows.length === 0) return <div style={MUTED}>这一项没有返回数据行。</div>;
  return (
    <div ref={viewport} style={{ overflow: 'auto', maxHeight: 'min(260px, 40dvh)' }}>
      <table style={{ borderCollapse: 'collapse', fontSize: 12, whiteSpace: 'nowrap' }}>
        {source.columns.length > 0 && (
          <thead><tr>{source.columns.map(c => <th key={c} style={{ textAlign: 'left', padding: '2px 8px', borderBottom: '1px solid #e2e8f0' }}>{c}</th>)}</tr></thead>
        )}
        <tbody>
          {rows.map((r, i) => (
            <tr key={i}>{r.map((cell, j) => {
              const hit = citation?.cell?.row === start + i && citation.cell.column === j;
              return <td key={j} ref={hit ? match : undefined} style={{ padding: '3px 8px', background: hit ? '#fef08a' : undefined, fontWeight: hit ? 600 : undefined }}>
                {cell === null || cell === undefined ? '' : String(cell)}
              </td>;
            })}</tr>
          ))}
        </tbody>
      </table>
      {source.rows.length > MAX_ROWS && <div style={MUTED}>回执中有 {source.rows.length.toLocaleString('zh-CN')} 行，预览第 {start + 1} 至 {start + rows.length} 行。</div>}
    </div>
  );
}
