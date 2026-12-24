import { useMemo, useState, type ComponentProps } from 'react';
import AnswerContent from './AnswerContent';
import { CaliberCard, caliberCards } from './CaliberCards';
import RelatedReports, { ReportLine } from './RelatedReports';
import { useReportUrlPrefix } from '../api/reports';
import {
  answerSources, citationKindLabel, citeNumbers, markQuestion, answerTables, superscript, tablesBehind, withCitations,
  type AnswerSource, type Citation,
} from '../utils/answerSources';

interface ToolLike { name: string; input?: string; result?: string }

type Props = Omit<ComponentProps<typeof AnswerContent>, 'onCite'> & {
  tools: ToolLike[];
  question?: string;
  /** While the answer streams its numbers are not cited yet. */
  pending?: boolean;
};

/**
 * spec170 (ADR0173): an answer whose numbers carry superscripts the platform ties to this turn's
 * results. A superscript opens the source read-only: the row, the caliber, how the user's words
 * became conditions, and where it all comes from. The list of sources sits below the answer.
 */
export default function CitedAnswer({ tools, question, pending, children, ...rest }: Props) {
  const sources = useMemo(() => (pending ? [] : answerSources(tools)), [tools, pending]);
  const citations = useMemo(
    () => (pending || sources.length === 0 ? [] : citeNumbers(children, sources, question ?? '')),
    [children, sources, question, pending]);
  const text = useMemo(() => withCitations(children, citations), [children, citations]);
  const [open, setOpen] = useState<{ source?: AnswerSource; citation?: Citation } | null>(null);
  const cited = sources.filter(s => citations.some(c => c.source === s.id));
  const listed = cited.length > 0 ? cited : sources.filter(s => s.kind === 'query' && (s.caliber || s.tables?.length));
  const related = answerTables(listed);
  const reportPrefix = useReportUrlPrefix(related.tables.some(t => t.reportId));
  return <>
    <AnswerContent {...rest} onCite={index => {
      const citation = citations[index];
      setOpen({ citation, source: sources.find(s => s.id === citation?.source) });
    }}>{text}</AnswerContent>
    <RelatedReports {...related} prefix={reportPrefix} />
    {listed.length > 0 && (
      <details className="da-web-sources da-answer-sources">
        <summary>来源（{listed.length}）</summary>
        <ul style={{ listStyle: 'none', paddingLeft: 0, margin: '4px 0' }}>
          {listed.map(s => (
            <li key={s.id} style={{ margin: '2px 0' }}>
              <button type="button" className="da-link-button" onClick={() => setOpen({ source: s })}
                style={{ border: 'none', background: 'none', padding: 0, cursor: 'pointer', color: 'var(--da-primary)', textAlign: 'left' }}>
                {superscript(s.id)} {summary(s)}
              </button>
            </li>
          ))}
        </ul>
      </details>
    )}
    {open && <SourcePanel {...open} question={question} sources={sources} reportPrefix={reportPrefix} onClose={() => setOpen(null)} />}
  </>;
}

function summary(s: AnswerSource): string {
  if (s.kind === 'python' || s.kind === 'compute') return s.label;
  const caliber = s.caliber && Array.isArray(s.caliber.calibers)
    ? s.caliber.calibers.map(c => (c && typeof c === 'object' && 'name' in c ? String((c as { name: unknown }).name) : '')).filter(Boolean).join('、')
    : '';
  // The Cube a query names is an intermediate of the platform; people know the source tables.
  const read = (s.tables ?? []).map(t => t.table);
  const from = read.length === 0 ? s.label
    : [read.length > 2 ? `${read.slice(0, 2).join('、')} 等 ${read.length} 张原始表` : read.join('、'),
      s.kind === 'companion' ? s.label : ''].filter(Boolean).join(' · ');
  return [from, caliber, s.period ? `账期 ${s.period}` : ''].filter(Boolean).join(' · ');
}

const SECTION = { margin: '12px 0 4px', fontWeight: 600, fontSize: 13 } as const;
const MUTED = { color: 'var(--da-text-muted)' } as const;
const MAX_ROWS = 50;

/** The source of one number, or of one listed source, read-only. */
function SourcePanel({ source, sources, citation, question, reportPrefix, onClose }: {
  source?: AnswerSource; sources: AnswerSource[]; citation?: Citation; question?: string; reportPrefix: string; onClose: () => void;
}) {
  const cards = source?.raw ? caliberCards([source.raw]) : [];
  const caliber = cards[0];
  const behind = source ? tablesBehind(source, citation, sources) : { tables: [], offline: [] };
  return (
    <div role="dialog" aria-modal="true" aria-label="答案来源" className="da-source-panel"
      onKeyDown={e => { if (e.key === 'Escape') onClose(); }}
      style={{ position: 'fixed', inset: 0, zIndex: 1000, background: 'rgba(15,23,42,0.35)', display: 'flex', justifyContent: 'flex-end' }}
      onClick={onClose}>
      <div onClick={e => e.stopPropagation()}
        style={{ width: 'min(560px, 100vw)', height: '100%', overflow: 'auto', background: 'var(--da-surface, #fff)', padding: '16px 20px', boxShadow: '-8px 0 24px rgba(0,0,0,0.12)', fontSize: 14 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <strong style={{ flex: 1 }}>
            {citation ? `「${citation.text}」的来源` : '来源'}{source ? ` ${superscript(source.id)}` : ''}
          </strong>
          <button type="button" className="da-btn da-btn-sm" onClick={onClose} autoFocus>关闭</button>
        </div>
        {citation && (
          <div style={{ ...MUTED, marginTop: 4 }}>
            {citationKindLabel(citation.kind)}
            {citation.kind === 'conversion' && citation.from ? `：由 ${citation.from} 换算` : ''}
            {citation.kind === 'computation' ? `：来自本轮${source?.kind === 'compute' ? '平台计算（compute）' : ' run_python '}的输出` : ''}
            {citation.kind === 'unverified' ? '：本轮查询结果和计算输出里都没有找到这个数，请以查询数据为准。' : ''}
          </div>
        )}
        {source && source.kind !== 'python' && <>
          <div style={SECTION}>数据</div>
          <DataTable source={source} citation={citation} />
          {caliber && <><div style={SECTION}>口径</div><CaliberCard item={caliber} /></>}
          {(source.conditions.length > 0 || source.unused.length > 0) && <>
            <div style={SECTION}>条件怎么来的</div>
            {question && (
              <div style={{ lineHeight: 1.8 }}>
                {markQuestion(question, source).map((part, i) => part.mark === 'condition'
                  ? <mark key={i} style={{ background: '#dbeafe', padding: '0 2px' }}>{part.text}</mark>
                  : part.mark === 'unused'
                    ? <span key={i} title="未使用" style={{ textDecoration: 'line-through', color: '#b45309' }}>{part.text}</span>
                    : <span key={i}>{part.text}</span>)}
              </div>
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
          <div style={SECTION}>出处</div>
          <div style={{ lineHeight: 1.8 }}>
            {source.table && behind.tables.length === 0 && behind.offline.length === 0 && <div>表：{source.table}{source.kind === 'companion' ? `（${source.label}）` : ''}</div>}
            {behind.tables.map(t => <div key={t.table}>
              原始表：{t.table}<ReportLine table={t} prefix={reportPrefix} />
            </div>)}
            {behind.offline.length > 0 && <div>{behind.offline.join('、')}：线下填报，无原始表</div>}
            {source.period && <div>账期：{source.period}{source.periodBasis ? `（${source.periodBasis}）` : ''}</div>}
            {source.catalogPeriod && <div>名称核对依据：发布时采样期 {source.catalogPeriod}</div>}
            {caliber?.document && <div>业务文档：{caliber.document}</div>}
            {caliber?.version !== undefined && <div>知识库发布版本：v{caliber.version}</div>}
          </div>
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
      </div>
    </div>
  );
}

function DataTable({ source, citation }: { source: AnswerSource; citation?: Citation }) {
  if (source.rows.length === 0) return <div style={MUTED}>这一项没有返回数据行。</div>;
  return (
    <div style={{ overflow: 'auto', maxHeight: 260 }}>
      <table style={{ borderCollapse: 'collapse', fontSize: 12 }}>
        {source.columns.length > 0 && (
          <thead><tr>{source.columns.map(c => <th key={c} style={{ textAlign: 'left', padding: '2px 8px', borderBottom: '1px solid #e2e8f0' }}>{c}</th>)}</tr></thead>
        )}
        <tbody>
          {source.rows.slice(0, MAX_ROWS).map((r, i) => (
            <tr key={i}>{r.map((cell, j) => {
              const hit = citation?.cell?.row === i && citation.cell.column === j;
              return <td key={j} style={{ padding: '2px 8px', background: hit ? '#fef08a' : undefined, fontWeight: hit ? 600 : undefined }}>
                {cell === null || cell === undefined ? '' : String(cell)}
              </td>;
            })}</tr>
          ))}
        </tbody>
      </table>
      {source.rows.length > MAX_ROWS && <div style={MUTED}>共 {source.rows.length} 行，只显示前 {MAX_ROWS} 行。</div>}
    </div>
  );
}
