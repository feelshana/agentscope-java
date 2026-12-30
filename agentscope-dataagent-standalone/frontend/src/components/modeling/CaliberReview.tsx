import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { resolveCaliberConflict, reviewCalibers } from '../../api/calibers';
import type { CaliberRow, CaliberTable } from '../../api/calibers';
import { getDocumentContent } from '../../api/draftReview';
import { conditionLines, findDocumentExcerpt, isRedundantConditionText, keyText, nextTodo, reviewQueue, routeText, scopeText, SCENARIO_ITEM, stepProgress, valueIssueLabel, WHOLE_TABLE } from './caliberPresentation';
import type { QueueFilter, QueueState } from './caliberPresentation';
import CaliberRowForm from './CaliberRowForm';
import CaliberStepper from './CaliberStepper';

const FILTERS: { id: QueueFilter; label: string }[] = [
  { id: 'todo', label: '待处理' }, { id: 'problem', label: '有问题' }, { id: 'done', label: '已核对' }, { id: 'all', label: '全部' },
];
const MARK: Record<QueueState, { mark: string; label: string }> = {
  todo: { mark: '○', label: '待核对' }, done: { mark: '✓', label: '已核对' },
  problem: { mark: '●', label: '验证不符合' }, conflict: { mark: '●', label: '有冲突' },
};
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const typing = (target: EventTarget | null) => target instanceof HTMLElement
  && (target.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName));

/**
 * spec153 review: one caliber (or the table description) at a time. Passing binds to the content as
 * shown, so the person reads every condition before the click; J/K move, A passes and moves on.
 */
export default function CaliberReview({ groupId, table, item, assistantIdle, onItem, onReplace, onBack, onVerify, onAsk, onDraft, onCheck, onPublish, onDimensions, onCalibers, completionAction }: {
  onPublish?: () => void;
  onDimensions?: () => void;
  onCalibers?: () => void;
  completionAction: ReactNode;
  groupId: string;
  table: CaliberTable;
  item: string | null;
  assistantIdle: boolean;
  onItem: (item: string) => void;
  onReplace: (table: CaliberTable) => void;
  onBack: () => void;
  onVerify: () => void;
  onAsk: (text: string) => void;
  onDraft: () => void;
  onCheck: () => void;
}) {
  // A finished table opens on the whole queue rather than an empty "to do" list.
  const [filter, setFilter] = useState<QueueFilter>(() => reviewQueue(table, 'todo').length ? 'todo' : 'all');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  // spec153 P1.5: the caliber being edited in the form, if any.
  const [editing, setEditing] = useState<string | null>(null);
  const [docOpen, setDocOpen] = useState(() => table.documents.length > 0 && typeof window !== 'undefined' && window.innerWidth >= 1200);
  const [selectedDoc, setSelectedDoc] = useState<string | null>(null);
  const [docCache, setDocCache] = useState<Record<string, { content?: string; error?: string; loading?: boolean }>>({});
  const fetchedDocs = useRef<Set<string>>(new Set());
  useEffect(() => {
    fetchedDocs.current = new Set();
    setDocCache({});
  }, [groupId]);
  const all = reviewQueue(table, 'all');
  const shown = reviewQueue(table, filter);
  const current = all.find(i => i.id === item) ?? all.find(i => i.state !== 'done') ?? all[0] ?? null;
  const index = current ? all.indexOf(current) : -1;
  const row = current && current.id !== SCENARIO_ITEM ? table.rows.find(r => r.name === current.id) ?? null : null;
  const conflict = row ? table.conflicts.find(c => c.caliber === row.name) ?? null : null;
  const progress = stepProgress(table);
  const reviewedAll = progress.reviewed === progress.reviewTotal && table.conflicts.length === 0;
  const isEditing = !!row && editing === row.name;
  const canPass = !!current && !!table.listPath && current.state === 'todo' && !isEditing;

  const activeDoc = selectedDoc && table.documents.includes(selectedDoc)
    ? selectedDoc
    : row?.source?.document && table.documents.includes(row.source.document)
      ? row.source.document
      : table.documents[0] ?? null;
  const docEntry = activeDoc ? docCache[activeDoc] : undefined;
  useEffect(() => {
    if (!docOpen || !activeDoc) return;
    if (fetchedDocs.current.has(activeDoc)) return;
    fetchedDocs.current.add(activeDoc);
    let active = true;
    setDocCache(prev => ({ ...prev, [activeDoc]: { loading: true } }));
    void getDocumentContent(groupId, activeDoc).then(
      res => { if (active) setDocCache(prev => ({ ...prev, [activeDoc]: { content: res.content } })); },
      err => {
        fetchedDocs.current.delete(activeDoc);
        if (active) setDocCache(prev => ({ ...prev, [activeDoc]: { error: message(err) } }));
      },
    );
    return () => { active = false; };
  }, [docOpen, activeDoc, groupId]);

  const docNeedles = useMemo(() => {
    if (row) {
      return [
        row.name,
        ...row.synonyms,
        ...Object.values(row.where).flat().filter(v => v && v !== '不限' && v !== '全部'),
      ];
    }
    return [table.scenario?.subject, table.scenario?.business?.name, table.scenario?.audience?.name, table.subject, table.model];
  }, [row, table.scenario, table.subject, table.model]);

  const move = (delta: number) => {
    if (!all.length) return;
    const list = shown.length ? shown : all;
    const at = Math.max(0, list.findIndex(i => i.id === current?.id));
    onItem(list[(at + delta + list.length) % list.length].id);
  };
  const pass = async () => {
    if (!current || !table.listPath || !canPass || busy) return;
    setBusy(true); setError('');
    try {
      const scenario = current.id === SCENARIO_ITEM;
      const next = await reviewCalibers(groupId, table.listPath, scenario, scenario ? [] : [current.id]);
      onReplace(next);
      const following = nextTodo(next, current.id);
      if (following) onItem(following);
    } catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  const settle = async (keep: 'document' | 'current') => {
    if (!conflict || !table.listPath || busy) return;
    setBusy(true); setError('');
    try { onReplace(await resolveCaliberConflict(groupId, table.listPath, conflict.caliber, keep)); }
    catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  const keys = useRef({ move, pass, toggleDoc: () => { if (table.documents.length) setDocOpen(v => !v); } });
  keys.current = {
    move: (delta: number) => { if (!isEditing) move(delta); },
    pass,
    toggleDoc: () => { if (!isEditing && table.documents.length) setDocOpen(v => !v); },
  };
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || typing(event.target)) return;
      const key = event.key.toLowerCase();
      if (key === 'j') { event.preventDefault(); keys.current.move(1); }
      else if (key === 'k') { event.preventDefault(); keys.current.move(-1); }
      else if (key === 'a') { event.preventDefault(); void keys.current.pass(); }
      else if (key === 'd') { event.preventDefault(); keys.current.toggleDoc(); }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const ask = () => {
    if (!current) return;
    if (table.kind === 'DETAIL') { onAsk(`请修改模型 ${table.model} 的明细声明 ${table.listPath ?? ''}：`); return; }
    const subject = current.id === SCENARIO_ITEM ? '表说明' : `口径「${current.id}」`;
    onAsk(`请修改模型 ${table.model} 的口径清单 ${table.listPath ?? ''} 中的${subject}：`);
  };
  const groups: { name: string | null; items: typeof shown }[] = [];
  for (const i of shown) {
    const last = groups[groups.length - 1];
    if (last && last.name === i.group) last.items.push(i); else groups.push({ name: i.group, items: [i] });
  }

  return <div className="cw-step-page">
    <CaliberStepper table={table} step="review" onBack={onBack} onCheck={onCheck} onPublish={onPublish} onDimensions={onDimensions} onCalibers={onCalibers}
      onStep={next => { if (next === 'verify') onVerify(); }}
      extraAction={table.documents.length > 0 ? <button type="button" className={`da-btn da-btn-sm ${docOpen ? 'cw-doc-toggle-on' : ''}`}
        aria-pressed={docOpen} title="切换右侧业务文档原文高亮溯源（快捷键 D）" onClick={() => setDocOpen(v => !v)}>
        原文溯源</button> : undefined} />
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {!table.listPath ? <div className="da-card sm-empty">{table.kind === 'DETAIL' ? '还没有明细声明。' : '还没有口径清单。'}
      <button type="button" className="da-btn da-btn-primary" disabled={!assistantIdle} onClick={onDraft}>{table.kind === 'DETAIL' ? '起草明细声明' : '起草口径清单'}</button></div>
    : <div className="cw-review" data-doc-open={docOpen && !!activeDoc || undefined}>
      <aside className="cw-queue" aria-label="口径队列">
        <div className="cw-filters" role="tablist" aria-label="筛选">
          {FILTERS.map(f => <button key={f.id} type="button" role="tab" aria-selected={filter === f.id}
            className={`cw-filter ${filter === f.id ? 'cw-filter-on' : ''}`} onClick={() => setFilter(f.id)}>
            {f.label} {reviewQueue(table, f.id).length}</button>)}
        </div>
        <div className="cw-queue-list">
          {shown.length === 0 && <p className="da-small cw-queue-empty">{filter === 'todo' ? '都核对完了。' : '没有符合条件的口径。'}</p>}
          {groups.map((g, gi) => <div key={`${g.name}-${gi}`}>
            {g.name && <div className="cw-queue-group">{g.name}</div>}
            {g.items.map(i => <button key={i.id} type="button" className={`cw-queue-item cw-q-${i.state} ${i.id === current?.id ? 'cw-queue-on' : ''}`}
              aria-current={i.id === current?.id} onClick={() => onItem(i.id)}>
              <span className="cw-queue-mark" aria-label={MARK[i.state].label}>{MARK[i.state].mark}</span>
              <span className="cw-queue-name">{i.name}</span>
              {i.state === 'problem' && <span className="cw-queue-tag">不符合</span>}
              {i.state === 'conflict' && <span className="cw-queue-tag">冲突</span>}
            </button>)}
          </div>)}
        </div>
        <div className="da-small cw-queue-legend">○ 待核对　✓ 已核对　● 需修改</div>
      </aside>

      <main className="cw-detail">
        <div className="cw-detail-body">
          {table.status === 'OUTDATED' && <p className="da-alert">文档{table.changedDocuments.map(d => `《${d}》`).join('、')}在上次起草后有变化。
            <button type="button" className="sm-text-link" disabled={!assistantIdle} onClick={onDraft}>按文档更新</button></p>}
          {table.errors.length > 0 && <div role="alert" className="da-alert da-alert-error">{table.kind === 'DETAIL' ? '明细声明' : '口径清单'}有问题：{table.errors.join('；')}</div>}
          {table.ruleWarnings.map(w => <div key={w} className="da-alert">{w}</div>)}
          {!current ? <p className="da-small">清单中还没有口径。</p>
            : current.id === SCENARIO_ITEM ? <ScenarioDetail table={table} state={current.state} />
            : row && isEditing ? <CaliberRowForm key={row.name} groupId={groupId} table={table} row={row} onCancel={() => setEditing(null)}
              onSaved={next => { setEditing(null); onReplace(next); }} />
            : row && <RowDetail row={row} state={current.state} position={`第 ${index + 1} / ${all.length} 项`} conflict={conflict} detail={table.kind === 'DETAIL'} />}
          {(table.viewYaml || table.cubeYaml) && <details className="cw-generated"><summary className="da-small">{table.kind === 'DETAIL'
            ? `查看生成的查询入口 ${table.viewName ?? ''}（只读，修改请改明细声明）` : '查看生成的查询模板与指标（只读，修改请改口径清单）'}</summary>
            {table.cubeYaml && <pre className="cw-sql">{table.cubeYaml}</pre>}
            {table.viewYaml && <pre className="cw-sql">{table.viewYaml}</pre>}
          </details>}
        </div>
        {!isEditing && <footer className="cw-actions">
          <span className="da-small cw-keys"><kbd>K</kbd> 上一个　<kbd>J</kbd> 下一个　<kbd>A</kbd> 核对通过{table.documents.length > 0 && <>　<kbd>D</kbd> 原文</>}</span>
          <span className="mo-grow" />
          {current?.state === 'problem' && <button type="button" className="da-btn" onClick={onVerify}>重新验证</button>}
          {conflict && <>
            <button type="button" className="da-btn" disabled={busy || !assistantIdle} onClick={() => void settle('current')}>保留当前版本</button>
            <button type="button" className="da-btn" disabled={busy || !assistantIdle} onClick={() => void settle('document')}>
              {conflict.proposed ? '采用文档版本' : '按文档删除'}</button>
          </>}
          <button type="button" className="da-btn" disabled={!current || !assistantIdle} title={!assistantIdle ? '助手正在工作' : undefined} onClick={ask}>让助手改这一条…</button>
          {row && table.kind !== 'DETAIL' && row.name !== WHOLE_TABLE && <button type="button" className="da-btn" disabled={!!conflict || !assistantIdle}
            title={conflict ? '先选择保留哪个版本' : !assistantIdle ? '助手正在工作，完成后再编辑' : undefined}
            onClick={() => setEditing(row.name)}>编辑</button>}
          {reviewedAll && current?.state === 'done' && progress.passed === progress.verifyTotal
            ? completionAction
            : reviewedAll && current?.state === 'done'
            ? <button type="button" className="da-btn da-btn-primary" onClick={onVerify}>去验证</button>
            : <button type="button" className="da-btn da-btn-primary" disabled={!canPass || busy}
              title={current?.state === 'problem' ? '验证不符合，修改后再核对' : current?.state === 'conflict' ? '先选择保留哪个版本' : undefined}
              onClick={() => void pass()}>{busy ? '提交中…' : current?.state === 'done' ? '已核对' : '核对通过，下一个'}</button>}
        </footer>}
      </main>

      {docOpen && activeDoc && <DocumentProvenancePane
        documents={table.documents}
        activeDoc={activeDoc}
        onSelectDoc={setSelectedDoc}
        entry={docEntry}
        needles={docNeedles}
        focusKey={`${activeDoc}:${current?.id ?? ''}`}
        onClose={() => setDocOpen(false)}
      />}
    </div>}
  </div>;
}

function DocumentProvenancePane({ documents, activeDoc, onSelectDoc, entry, needles, focusKey, onClose }: {
  documents: string[];
  activeDoc: string;
  onSelectDoc: (doc: string) => void;
  entry?: { content?: string; error?: string; loading?: boolean };
  needles: (string | null | undefined)[];
  focusKey: string;
  onClose: () => void;
}) {
  const bodyRef = useRef<HTMLDivElement>(null);
  const excerpt = useMemo(() => (entry?.content !== undefined ? findDocumentExcerpt(entry.content, needles) : null), [entry?.content, needles]);
  const hitSet = useMemo(() => new Set(excerpt?.matchIndices ?? []), [excerpt]);
  const [matchCursor, setMatchCursor] = useState(0);

  useEffect(() => { setMatchCursor(0); }, [focusKey]);

  const activeLine = excerpt?.matchIndices.length
    ? excerpt.matchIndices[Math.min(matchCursor, excerpt.matchIndices.length - 1)]
    : excerpt?.firstMatchLine ?? null;

  useEffect(() => {
    if (activeLine === null) return;
    const node = bodyRef.current?.querySelector<HTMLElement>(`[data-doc-line="${activeLine}"]`);
    node?.scrollIntoView({ block: 'center', behavior: 'smooth' });
  }, [focusKey, activeLine]);

  const jumpMatch = (delta: number) => {
    const count = excerpt?.matchIndices.length ?? 0;
    if (count <= 1) return;
    setMatchCursor(prev => (prev + delta + count) % count);
  };

  const highlightLine = (text: string, term: string | null) => {
    if (!term) return text || ' ';
    const idx = text.toLocaleLowerCase().indexOf(term.toLocaleLowerCase());
    if (idx < 0) return text || ' ';
    return <>{text.slice(0, idx)}<mark>{text.slice(idx, idx + term.length)}</mark>{text.slice(idx + term.length)}</>;
  };

  return <aside className="cw-doc-pane" aria-label="业务文档原文溯源">
    <header className="cw-doc-head">
      <strong>业务文档原文</strong>
      {documents.length > 1 ? <select className="da-input" aria-label="切换对照文档" value={activeDoc} onChange={e => onSelectDoc(e.target.value)}>
        {documents.map(doc => <option key={doc} value={doc}>{doc}</option>)}
      </select> : <span className="da-small mo-grow" title={activeDoc} style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>《{activeDoc}》</span>}
      <button type="button" className="cw-close" aria-label="收起原文溯源" onClick={onClose}>×</button>
    </header>
    <div className="cw-doc-meta">
      <span>{excerpt?.matchedTerm ? <>已定位「{excerpt.matchedTerm}」</> : '当前项未在文档中找到精确原文'}</span>
      {excerpt && excerpt.matchIndices.length > 0 && <span className="cw-doc-hit-nav">
        <span className="cw-doc-hit-badge">{excerpt.matchIndices.length > 1 ? `${Math.min(matchCursor + 1, excerpt.matchIndices.length)} / ${excerpt.matchIndices.length}` : '1 处匹配'}</span>
        {excerpt.matchIndices.length > 1 && <>
          <button type="button" className="cw-doc-nav-btn" aria-label="上一处匹配" title="上一处匹配" onClick={() => jumpMatch(-1)}>↑</button>
          <button type="button" className="cw-doc-nav-btn" aria-label="下一处匹配" title="下一处匹配" onClick={() => jumpMatch(1)}>↓</button>
        </>}
      </span>}
    </div>
    <div className="cw-doc-body" ref={bodyRef}>
      {entry?.loading ? <p className="cw-doc-status" role="status">正在读取业务文档…</p>
        : entry?.error ? <p className="cw-doc-status" role="alert">读取失败：{entry.error}</p>
        : excerpt ? excerpt.lines.map((line, idx) => {
          const hit = hitSet.has(idx);
          const isTableRow = /^\s*\|/.test(line);
          return <div key={idx} data-doc-line={idx} className={`cw-doc-line${hit ? ' cw-doc-line-hit' : ''}${activeLine === idx ? ' cw-doc-line-current' : ''}${isTableRow ? ' cw-doc-line-table' : ''}`}>
            <span className="cw-doc-line-num">{idx + 1}</span>
            <span className="cw-doc-line-text">{hit ? highlightLine(line, excerpt.matchedTerm) : (line || ' ')}</span>
          </div>;
        }) : <p className="cw-doc-status">暂无文档内容。</p>}
    </div>
  </aside>;
}

function RowDetail({ row, state, position, conflict, detail }: {
  row: CaliberRow; state: QueueState; position: string; conflict: CaliberTable['conflicts'][number] | null;
  /** spec160: the row is a detail declaration: fixed conditions, then its constraints. */
  detail?: boolean;
}) {
  const synonyms = row.synonyms.filter(s => s !== row.name);
  const source = row.source?.kind === 'document' ? `文档《${row.source.document ?? ''}》` : row.source?.kind === 'chat' ? '对话' : row.source?.kind === 'edit' ? '手工编辑' : '—';
  const lines = conditionLines(row);
  const showConditionText = !detail && !!row.condition && !isRedundantConditionText(row.condition, lines);
  const issuesFor = (columnGroup: string) => {
    const cols = new Set(columnGroup.split('、').map(c => c.trim().toLowerCase()));
    return row.valueIssues.filter(issue => cols.has(issue.column.toLowerCase()));
  };
  return <article className="cw-row" aria-label={`口径 ${row.name}`}>
    <div className="cw-row-title"><h2>{row.name}</h2>
      <span className={`mo-pill ${state === 'done' ? 'mo-green' : state === 'todo' ? 'mo-amber' : 'cw-pill-problem'}`}>{MARK[state].label}</span>
      <span className="mo-pill">{position}</span></div>
    <p className="da-small">{synonyms.length ? `也叫：${synonyms.join('、')} · ` : ''}所属：{row.group ?? '未分组'} · 来源：{source}
      {row.reviewedBy ? ` · ${row.reviewedBy} 核对` : ''}{row.verifiedBy ? ` · ${row.verifiedBy} 验证` : ''}</p>
    {conflict && <div className="da-alert" role="status">这个口径此前由人修改过，文档{conflict.document ? `《${conflict.document}》` : ''}中的版本不同，未覆盖。
      选择保留哪个版本后才能核对：点下方“采用文档版本”或“保留当前版本”。
      {conflict.proposed && <pre className="cw-sql">{JSON.stringify(conflict.proposed, null, 2)}</pre>}</div>}
    <section className="cw-block" aria-label={detail ? '固定条件' : '取数条件'}>
      <h3>{detail ? '固定条件（写进查询入口）' : '取数条件'}</h3>
      {showConditionText && <p className="cw-condition-text">{row.condition}</p>}
      <dl className="cw-conditions">{lines.map(line => {
        const lineIssues = issuesFor(line.column);
        return <div key={line.column} className={line.unrestricted ? 'cw-unrestricted' : ''}>
          <dt><code>{line.column}</code></dt>
          <dd>
            <span className={`cw-cond-val-pill${line.unrestricted ? ' is-unrestricted' : ''}`}>{line.text}</span>
            {lineIssues.map(issue => (
              <span key={`${issue.column}:${issue.value}`} className="cw-value-issue-pill"
                title="取值检查仅供参考，以业务文档为准。">
                {valueIssueLabel(issue.kind)}：{issue.value}
              </span>
            ))}
          </dd>
        </div>;
      })}</dl>
      {row.combine && <p className="da-small">合并方式：{row.combine === 'sum' ? '按条件合并后在一行内统计' : row.combine}</p>}
      <p className="da-small">{detail ? '对象统计表：问数只对查询入口写 SQL，平台检查时间条件、必须筛选的范围和不可相加的列。' : '汇总指标表：一个结果只取一行，不同口径、汇总行与明细行之间不相加。'}</p>
    </section>
    {detail && <section className="cw-block"><h3>查询约束</h3><p>{row.condition}</p></section>}
    {row.note && <section className="cw-block"><h3>说明</h3><p style={{ whiteSpace: 'pre-line' }}>{row.note}</p></section>}
    {row.pending && <section className="cw-block cw-block-warn"><h3>待业务确认</h3><p>{row.pending}</p></section>}
    {row.valueIssues.length > 0 && <p className="cw-hint" aria-label="取值检查">
      取值检查仅供参考，核对时以业务文档为准。</p>}
  </article>;
}

function ScenarioDetail({ table, state }: { table: CaliberTable; state: QueueState }) {
  const s = table.scenario!;
  const fixed = Object.entries(s.fixedScope);
  return <article className="cw-row" aria-label="表说明">
    <div className="cw-row-title"><h2>表说明</h2>
      <span className={`mo-pill ${state === 'done' ? 'mo-green' : 'mo-amber'}`}>{state === 'done' ? '已核对' : '待核对'}</span></div>
    <p className="da-small">问数先按业务和统计对象选表，再按指标、时间和范围取数。表说明结构由助手维护，如需调整请点下方「让助手改这一条…」。</p>
    <dl className="cw-scenario">
      <dt>业务</dt><dd>{keyText(s.business)}</dd>
      <dt>统计对象</dt><dd>{keyText(s.audience)}</dd>
      {s.description && <><dt>说明</dt><dd>{s.description}</dd></>}
      {s.time && <><dt>时间</dt><dd>{s.time.column}（{s.time.grain === 'month' ? '按月' : '按日'}，{s.time.format}）</dd></>}
      <dt>指标</dt><dd><ul>{s.measures.map(m => <li key={m.name}>
        {m.isDefault && <span className="mo-pill mo-green">默认</span>} {m.label ?? m.column} <code>{m.name}</code>
        {m.description ? `：${m.description}` : ''}{m.synonyms.length ? `（说法：${m.synonyms.join('、')}）` : ''}</li>)}</ul>
        {!s.measures.some(m => m.isDefault) && <p className="cw-hint cw-hint-warn">没有默认指标：问数时没说指标，助手会先问用哪个。</p>}</dd>
      {s.scope.length > 0 && <><dt>范围</dt><dd><ul>{s.scope.map(d => <li key={d.name}>{scopeText(d)}</li>)}</ul></dd></>}
      {fixed.length > 0 && <><dt>固定范围</dt><dd>{fixed.map(([k, v]) => `${k}=${v}`).join('；')}</dd></>}
      {s.useFor.length > 0 && <><dt>适用</dt><dd>{s.useFor.join('；')}</dd></>}
      {s.notFor.length > 0 && <><dt>不适用</dt><dd>{s.notFor.join('；')}</dd></>}
      {(s.routes?.length ?? 0) > 0 && <><dt>问题路由</dt><dd><ul>{s.routes!.map(r => <li key={r.ask.join('|')}>{routeText(r, s.measures)}</li>)}</ul>
        <p className="da-small">发布后写进选表目录，问数时每次都读：用户用到这些说法就查本表的这些指标。</p></dd></>}
    </dl>
    {(table.routeIssues?.length ?? 0) > 0 && <div role="alert" className="da-alert da-alert-error" aria-label="问题路由冲突">
      问题路由冲突，处理后才能发布：{table.routeIssues!.join('；')}</div>}
    {table.scopeIssues.length > 0 && <p className="cw-hint" aria-label="范围取值检查">
      范围取值检查：{table.scopeIssues.map(i => `${i.column}=${i.value}（${valueIssueLabel(i.kind)}）`).join('、')}。以业务文档为准。</p>}
  </article>;
}
