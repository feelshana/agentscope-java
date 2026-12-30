import { useState } from 'react';
import { detectCaliberMix, saveCaliberMix } from '../../api/calibers';
import type { CaliberTable } from '../../api/calibers';
import { businessGroups, caliberStage, isWholeTable, mixText, nextStep, publishCheck, selectionDirectory, tableStatus, unreadMix } from './caliberPresentation';
import type { CaliberAction, CaliberStep } from './caliberPresentation';
import RecommendedQuestionSetting from './RecommendedQuestionSetting';

type Filter = 'all' | 'todo' | 'problem' | 'ready';

const FILTERS: { id: Filter; label: string }[] = [
  { id: 'all', label: '全部' },
  { id: 'todo', label: '待处理' },
  { id: 'problem', label: '有问题' },
  { id: 'ready', label: '已就绪' },
];

function bucket(t: CaliberTable): Exclude<Filter, 'all'> {
  const tone = tableStatus(t).tone;
  if (tone === 'problem') return 'problem';
  return caliberStage(t) === 'ready' && tone === 'ok' ? 'ready' : 'todo';
}

/**
 * spec163 A4 overview: one compact row per table, grouped by business. Each row shows what the table
 * holds, a single status and the next action; a table's own pages open from the row.
 */
export default function CaliberOverview({ groupId, tables, assistantIdle, manualDraft, onGo, onOpen, onCheck, onPublish, onReplace, onReload }: {
  groupId: string;
  /** Opens a table's dimensions or calibers tab directly. */
  onOpen?: (model: string, step: CaliberStep) => void;
  tables: CaliberTable[];
  assistantIdle: boolean;
  manualDraft: boolean;
  onGo: (model: string, step: Exclude<CaliberAction, 'publish'>) => void;
  onCheck: () => void;
  onPublish: () => void;
  onReplace: (table: CaliberTable) => void;
  onReload: (tables: CaliberTable[]) => void;
}) {
  const [detecting, setDetecting] = useState(false);
  const [error, setError] = useState('');
  const unread = unreadMix(tables);
  const detect = async () => {
    setDetecting(true); setError('');
    try { onReload(await detectCaliberMix(groupId)); }
    catch (e) { setError(e instanceof Error ? e.message : String(e)); } finally { setDetecting(false); }
  };
  const [filter, setFilter] = useState<Filter>('all');
  const blocking = publishCheck(tables).blocking.length;
  const allPublished = tables.length > 0 && tables.every(t => t.published === 'CURRENT');
  const metrics = new Map(selectionDirectory(tables).map(d => [d.model, d]));
  const counts: Record<Filter, number> = { all: tables.length, todo: 0, problem: 0, ready: 0 };
  for (const t of tables) counts[bucket(t)]++;
  const shown = filter === 'all' ? tables : tables.filter(t => bucket(t) === filter);
  const groups = businessGroups(shown);

  return <div className="cw-overview">
    <header className="cw-head">
      <div className="mo-grow">
        <h2>口径与维度</h2>
        <p>每张表在“维度”“口径”里配置，核对和验证后统一发布；问数只按已发布的口径取数。</p>
      </div>
      <RecommendedQuestionSetting groupId={groupId} />
      {tables.length > 0 && <button type="button"
        className={`da-btn ${blocking === 0 && !allPublished ? 'da-btn-primary' : ''}${blocking ? ' cw-check-blocked' : ''}`} onClick={onCheck}>
        发布检查{blocking ? `（${blocking} 项阻断）` : ''}</button>}
    </header>
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {unread.length > 0 && <div className="da-alert" role="status">
      还有 {unread.length} 张表没有检查过是否把汇总和明细混在一起：{unread.join('、')}。
      <button type="button" className="da-btn da-btn-sm" disabled={detecting || !assistantIdle} onClick={() => void detect()}>{detecting ? '检查中…' : '检查'}</button>
    </div>}
    {tables.length === 0 ? <div className="da-card cw-empty-card">
      <strong>还没有绑定业务文档的数据表</strong>
      <p className="da-small">前往「资料 → 业务文档」选择适用数据表并上传业务文档，{manualDraft ? '再回到这里逐表起草。' : '助手会自动起草表说明与指标。'}</p>
      <button type="button" className="da-btn da-btn-primary" onClick={() => onGo('', 'document')}>去资料绑定文档</button>
    </div> : <>
      <div className="cw-filter-bar" role="tablist" aria-label="筛选">
        {FILTERS.map(f => <button key={f.id} type="button" role="tab" aria-selected={filter === f.id}
          className={`cw-filter${filter === f.id ? ' cw-filter-on' : ''}${f.id === 'problem' && counts.problem ? ' cw-filter-problem' : ''}`}
          onClick={() => setFilter(f.id)}>{f.label}<span>{counts[f.id]}</span></button>)}
      </div>
      {shown.length === 0 ? <div className="da-card sm-empty">没有{FILTERS.find(f => f.id === filter)?.label}的表。</div>
        : <div className="cw-list-wrap"><table className="cw-list" aria-label="口径清单">
          <thead><tr><th>表</th><th>统计对象 · 默认指标</th><th>口径</th><th>状态</th><th aria-label="操作" /></tr></thead>
          {groups.map(g => <tbody key={g.business}>
            <tr className="cw-list-group"><th colSpan={5}>{g.business}<span>{g.tables.length} 张</span></th></tr>
            {g.tables.map(t => <TableRow key={t.model} groupId={groupId} onReplace={onReplace} table={t} metric={metrics.get(t.model)} assistantIdle={assistantIdle}
              releaseBlocked={blocking > 0} onOpen={onOpen} onGo={(model, step) => step === 'publish' ? onPublish() : onGo(model, step)} />)}
          </tbody>)}
        </table></div>}
      <details className="cw-explain">
        <summary>表类型与流程说明</summary>
        <ul>
          <li><strong>汇总指标表</strong>：每行是预先算好的汇总数，问数按口径和统计范围取对应的一行，不能相加。</li>
          <li><strong>对象统计表</strong>：每行是一个具体对象（如剧集）某天的统计，可以按名称查找和排名；由业务文档开头的“对象统计表：`表名`”声明。</li>
          <li><strong>维度组合表</strong>：同一列里既有汇总值（全部、全国等）又有明细的表，由平台读数据判断，问数按维度组合找到对应的一行。</li>
          <li>助手照业务文档起草表说明与指标；维度（用途、上级、取值别名）和口径由人在每张表的“维度”“口径”中配置，取值来自采样（日表前天一天）。</li>
          <li>在页面上保存的口径记为你已核对，仍需验证；每张表都核对、验证完才能发布。</li>
        </ul>
      </details>
    </>}
  </div>;
}

function TableRow({ groupId, onReplace, table: t, metric, assistantIdle, releaseBlocked, onGo, onOpen }: {
  groupId: string; onReplace: (table: CaliberTable) => void;
  table: CaliberTable; metric?: ReturnType<typeof selectionDirectory>[number]; assistantIdle: boolean; releaseBlocked: boolean;
  onGo: (model: string, step: CaliberAction) => void; onOpen?: (model: string, step: CaliberStep) => void;
}) {
  const [saving, setSaving] = useState(false);
  const [mixError, setMixError] = useState('');
  const decide = async (combine: boolean) => {
    setSaving(true); setMixError('');
    try { onReplace(await saveCaliberMix(groupId, t.listPath ?? '', combine)); }
    catch (e) { setMixError(e instanceof Error ? e.message : String(e)); } finally { setSaving(false); }
  };
  const mixed = t.mix?.status === 'MIXED' && !t.lookup && !!t.listPath;
  const configurable = !!onOpen && t.kind !== 'DETAIL' && !!t.listPath?.startsWith('calibers/');
  const status = tableStatus(t);
  const action = nextStep(t);
  const next = releaseBlocked && action.step === 'publish' ? null : action;
  // "View" actions are the row's own link; only work that is still to do gets a button.
  const primary = next && next.label !== '查看口径' ? next : null;
  const s = t.scenario;
  const caliberCount = t.kind === 'DETAIL' ? '—' : !t.listPath ? '' : isWholeTable(t) ? '整表' : String(t.rows.length);
  return <tr className={`cw-list-row cw-row-${status.tone}`}>
    <td className="cw-list-name">
      <button type="button" className="cw-link" disabled={!t.listPath} onClick={() => onGo(t.model, 'review')}>{t.subject ?? t.model}</button>
      {t.kind === 'DETAIL' && <span className="mo-pill">对象统计表</span>}
      {t.lookup && <span className="mo-pill">维度组合表</span>}
      <div className="da-small cw-list-meta">
        <code>{t.model}</code>
        {s?.time && <span>{s.time.grain === 'month' ? '按月' : '按日'}</span>}
        <span title={t.documents.join('、')}>{t.documents.length ? t.documents.map(d => `《${d}》`).join('、') : '无业务文档'}</span>
      </div>
      {mixed && <div className={`da-small${t.mix?.kept ? '' : ' cw-warn-text'}`}>
        {mixText(t)}{t.mix?.kept ? '，已选择保持现状。' : '，问数时容易把汇总当成明细。'}
        <button type="button" className="da-btn da-btn-sm" disabled={saving || !assistantIdle} onClick={() => void decide(true)}>改为组合表</button>
        {!t.mix?.kept && <button type="button" className="da-btn da-btn-sm da-btn-ghost" disabled={saving || !assistantIdle} onClick={() => void decide(false)}>保持现状</button>}
      </div>}
      {mixError && <div role="alert" className="da-small cw-warn-text">{mixError}</div>}
    </td>
    <td className="cw-list-audience">
      {s?.audience?.name ?? <span className="da-small">—</span>}
      {metric && <div className={`da-small${metric.hasDefault ? '' : ' cw-warn-text'}`}>{metric.hasDefault ? metric.metric : '未设默认指标'}</div>}
    </td>
    <td className="cw-list-count">{caliberCount}</td>
    <td><span className={`cw-status cw-status-${status.tone}`}>{status.label}</span></td>
    <td className="cw-list-actions">
      {configurable && <>
        <button type="button" className="da-btn da-btn-sm da-btn-ghost" onClick={() => onOpen(t.model, 'dimensions')}>维度</button>
        <button type="button" className="da-btn da-btn-sm da-btn-ghost" onClick={() => onOpen(t.model, 'calibers')}>口径</button>
      </>}
      {primary && <button type="button" className="da-btn da-btn-sm da-btn-primary" disabled={primary.step === 'draft' && !assistantIdle}
        title={primary.step === 'draft' && !assistantIdle ? '助手正在工作，完成后再起草' : undefined}
        onClick={() => onGo(t.model, primary.step)}>{primary.label}</button>}
    </td>
  </tr>;
}
