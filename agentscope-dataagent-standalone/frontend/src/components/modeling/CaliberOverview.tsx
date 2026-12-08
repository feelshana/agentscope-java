import type { CaliberTable } from '../../api/calibers';
import { caliberStage, nextStep, publishCheck, publishedText, selectionDirectory, stageCounts, stepProgress, tableTypeSummary } from './caliberPresentation';
import type { CaliberAction, CaliberStage } from './caliberPresentation';
import RecommendedQuestionSetting from './RecommendedQuestionSetting';

const STAGES: { id: CaliberStage; label: string; hint: string }[] = [
  { id: 'draft', label: '待起草', hint: '有文档还没有清单，或文档有更新' },
  { id: 'review', label: '待核对', hint: '逐条核对口径与表说明' },
  { id: 'verify', label: '待验证', hint: '每个口径一道问题，由你判定' },
  { id: 'ready', label: '已完成', hint: '核对并验证通过' },
];
const ORDER: Record<CaliberStage, number> = { draft: 0, review: 1, verify: 2, ready: 3 };

/** spec153 overview: one card per table with its four steps and a single next action. */
export default function CaliberOverview({ groupId, tables, assistantIdle, manualDraft, onGo, onCheck, onPublish }: {
  groupId: string;
  tables: CaliberTable[];
  assistantIdle: boolean;
  manualDraft: boolean;
  onGo: (model: string, step: Exclude<CaliberAction, 'publish'>) => void;
  onCheck: () => void;
  onPublish: () => void;
}) {
  const counts = stageCounts(tables);
  const directory = selectionDirectory(tables);
  const types = tableTypeSummary(tables);
  const blocking = publishCheck(tables).blocking.length;
  const allPublished = tables.length > 0 && tables.every(t => t.published === 'CURRENT');
  const primaryCheck = blocking === 0 && !allPublished;
  return <div className="cw-overview">
    <header className="cw-head">
      <div className="mo-grow">
        <h2>口径</h2>
        <p>每张表一份口径清单，问数只按清单取数。每张表依次完成 起草 → 核对 → 验证，全部完成后分析主题才能发布。</p>
      </div>
      <RecommendedQuestionSetting groupId={groupId} />
      {tables.length > 0 && <button type="button" className={`da-btn ${primaryCheck ? 'da-btn-primary' : ''}${blocking ? ' cw-check-blocked' : ''}`} onClick={onCheck}>
        发布检查{blocking ? `（${blocking} 项阻断）` : ''}</button>}
    </header>
    {tables.length === 0 ? <div className="da-card cw-empty-card">
      <strong>还没有绑定业务口径文档的数据表</strong>
      <p className="da-small">前往「资料 → 业务文档」选择适用数据表并上传口径文档，{manualDraft ? '再回到这里逐表起草口径清单。' : '助手会自动起草口径清单。'}</p>
      <button type="button" className="da-btn da-btn-primary" onClick={() => onGo('', 'document')}>去资料绑定文档</button>
    </div> : <>
      <div className="cw-stats-bar" aria-label="进度汇总">
        {STAGES.map(s => <div key={s.id} className={`cw-stat-item${counts[s.id] > 0 ? ` cw-stat-active cw-stat-${s.id}` : ''}`} title={s.hint}>
          <span className="cw-stat-label">{s.label}</span>
          <strong>{counts[s.id]}</strong>
        </div>)}
        <span className="cw-stats-note">共 {tables.length} 张表 · 全部核对并验证通过后可发布</span>
      </div>
      <TableTypes types={types} />
      <div className="cw-overview-body">
        <section className="cw-cards" aria-label="口径清单">
          {[...tables].sort((a, b) => ORDER[caliberStage(a)] - ORDER[caliberStage(b)]).map(t => <TableCard key={t.model} table={t} assistantIdle={assistantIdle}
            releaseBlocked={blocking > 0} onGo={(model, step) => step === 'publish' ? onPublish() : onGo(model, step)} />)}
          <p className="da-small cw-foot">在「资料」页绑定适用表并上传口径文档后，{manualDraft ? '可为对应表起草或更新清单。' : '系统会自动匹配对应数据表并排队起草清单。'}</p>
        </section>
        <aside className="cw-directory" aria-label="选表目录">
          <h3>选表目录</h3>
          <p className="da-small">问数先按「业务 × 统计对象」精准选表，由各表的表说明生成，发布后生效。</p>
          {directory.length === 0 ? <p className="da-small">核对表说明后在这里显示。</p>
            : <div className="cw-table-wrap"><table className="da-table">
              <thead><tr><th>业务</th><th>统计对象</th><th>默认指标</th><th>时间</th></tr></thead>
              <tbody>{directory.map(d => {
                const rawIdent = /^[a-z][a-z0-9_]*$/i.test(d.metric);
                return <tr key={d.model} title={d.model}>
                  <td>{d.business}</td><td>{d.audience}</td>
                  <td className={d.hasDefault ? '' : 'cw-warn-text'}>{rawIdent ? <code className="cw-dir-metric-code" title={`默认按字段 ${d.metric} 汇总`}>{d.metric}</code> : d.metric}</td>
                  <td>{d.grain}</td></tr>;
              })}</tbody>
            </table></div>}
          {directory.some(d => !d.hasDefault) && <p className="cw-hint cw-hint-warn">没有默认指标的表，问数时用户没说指标，助手会先问用哪个。可在表说明里补充。</p>}
        </aside>
      </div>
    </>}
  </div>;
}

/** spec160 §17: which tables answer only their calibers and which can be queried in detail. */
function TableTypes({ types }: { types: ReturnType<typeof tableTypeSummary> }) {
  if (types.caliber.length + types.detail.length === 0) return null;
  return <section className="da-card cw-types" aria-label="表类型">
    <strong>表类型</strong>
    <ul className="cw-types-list">
      {types.caliber.length > 0 && <li><span className="mo-pill">汇总指标表 {types.caliber.length} 张</span>每行是平台预先算好的汇总数，问数按清单里的口径和范围直接取对应的那一行，不能相加，也不能自己拼条件；适合问“多少”“按分类对比”。问到清单外的口径会先请用户确认：
        {types.caliber.map(c => `${c.title}（${c.whole ? '不分口径，按范围取数' : `${c.count} 个口径${c.examples.length ? `，如 ${c.examples.join('、')}` : ''}`}）`).join('；')}</li>}
      {types.detail.length > 0 && <li><span className="mo-pill">对象统计表 {types.detail.length} 张</span>每行是一个具体对象（如剧集、赛事）某天的统计，可以按名称查找、排名和对比；助手写查询，平台检查日期、必须筛选的范围和不能相加的列：
        {types.detail.map(d => `${d.title}${d.entry ? `（查询入口 ${d.entry}）` : ''}`).join('；')}</li>}
      {types.undrafted.length > 0 && <li><span className="mo-pill mo-amber">未起草 {types.undrafted.length} 张</span>{types.undrafted.join('、')}</li>}
    </ul>
    <p className="da-small">表类型由业务文档开头的“对象统计表：`表名`”决定（旧写法“明细表：`表名`”同样有效），没有这样声明的表都按汇总指标表处理；要改类型就改文档后重新上传。</p>
  </section>;
}

function TableCard({ table: t, assistantIdle, releaseBlocked, onGo }: {
  table: CaliberTable; assistantIdle: boolean; releaseBlocked: boolean; onGo: (model: string, step: CaliberAction) => void;
}) {
  const stage = caliberStage(t);
  const action = nextStep(t);
  const next = releaseBlocked && action.step === 'publish' ? { step: 'review' as const, label: '查看口径' } : action;
  const p = stepProgress(t);
  const s = t.scenario;
  const showModelChip = !!t.subject && t.subject !== t.model && s?.audience?.name !== t.model && s?.business?.name !== t.model;
  const steps: { id: CaliberStage; name: string; detail: string }[] = [
    { id: 'draft', name: '起草', detail: t.status === 'NO_DOCUMENT' ? '缺业务文档' : !t.listPath ? (t.kind === 'DETAIL' ? '还没有明细声明' : '还没有清单') : t.status === 'OUTDATED' ? '文档有更新' : t.errors.length ? (t.kind === 'DETAIL' ? '声明有错误' : '清单有错误') : t.kind === 'DETAIL' ? `入口 ${t.viewName ?? ''}` : `${t.rows.length} 个口径` },
    { id: 'review', name: '核对', detail: `${p.reviewed} / ${p.reviewTotal} 已核对${t.scenario ? '（含表说明）' : ''}` },
    { id: 'verify', name: '验证', detail: p.problems ? `${p.passed} 符合 · ${p.problems} 不符合` : `${p.passed} / ${p.verifyTotal} 符合` },
    { id: 'ready', name: '发布', detail: stage === 'ready' ? (t.published === 'CURRENT' ? '已发布' : releaseBlocked ? '待统一发布' : '可发布') : '未就绪' },
  ];
  const tone = (id: CaliberStage) => ORDER[id] < ORDER[stage] || stage === 'ready' ? 'cw-step-done' : id === stage ? 'cw-step-now' : '';
  return <article className={`cw-card cw-card-${stage}`}>
    <div className="cw-card-head">
      <div className="mo-grow">
        <div className="cw-card-title"><strong>{t.subject ?? t.model}</strong>
          {s && <span className="mo-pill">{s.business?.name ?? '业务未写'} · {s.audience?.name ?? '统计对象未写'}</span>}
          {t.kind === 'DETAIL' && <span className="mo-pill" title="对象统计表：按具体对象查询、排名，问数对查询入口写 SQL，固定条件已写进入口">对象统计表</span>}
          {t.status === 'OUTDATED' && <span className="mo-pill mo-amber">文档有更新</span>}
          {t.status === 'NO_DOCUMENT' && <span className="mo-pill mo-amber">缺业务文档</span>}
          {p.problems > 0 && <span className="mo-pill cw-pill-problem">{p.problems} 个不符合</span>}</div>
        <div className="da-small cw-card-meta">
          {showModelChip && <><code className="cw-model-inline">{t.model}</code><span>·</span></>}
          <span>{t.documents.length ? t.documents.map(d => `《${d}》`).join('、') : '无对应文档'}</span>
          {s?.time && <><span>·</span><span>{s.time.grain === 'month' ? '按月' : '按日'}</span></>}
          <span>·</span><span>{publishedText(t)}</span>
        </div>
      </div>
      <button type="button" className={`da-btn ${next.step === 'review' && stage === 'ready' ? '' : 'da-btn-primary'}`} disabled={next.step === 'draft' && !assistantIdle}
        title={next.step === 'draft' && !assistantIdle ? '助手正在工作，完成后再起草' : undefined} onClick={() => onGo(t.model, next.step)}>{next.label}</button>
    </div>
    <ol className="cw-steps" aria-label="进度">
      {steps.map(x => <li key={x.id} className={`cw-step ${tone(x.id)}`} aria-current={x.id === stage && stage !== 'ready' ? 'step' : undefined}>
        <strong>{x.name}</strong><span>{x.detail}</span></li>)}
    </ol>
  </article>;
}
