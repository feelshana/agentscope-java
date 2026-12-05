import type { ReactNode } from 'react';
import type { CaliberTable } from '../../api/calibers';
import type { Dataset, GroupDetail } from '../../api/datasets';
import type { DraftChange } from '../../api/draftReview';
import { caliberStage, nextStep, publishCheck, selectionDirectory, stageCounts, stepProgress } from '../../components/modeling/caliberPresentation';
import { draftChangeGroups, splitScaffoldingChanges } from '../../components/modeling/draftChangeGroups';
import type { KnowledgeReleaseDecision } from '../../components/modeling/releaseDecision';
import Icon, { type IconName } from '../../components/Icon';
import KnowledgeSourceConnection from './KnowledgeSourceConnection';
import type { KnowledgeSection } from './knowledgeWorkspaceRoutes';

export const datasetSource = (dataset: Dataset) =>
  dataset.origin === 'datasource' ? '数据源关联' : dataset.origin === 'derived' ? '派生数据' : '文件上传';

export function WorkspaceHeading({ title, description, children }: { title: string; description?: string; children?: ReactNode }) {
  return <header className="kbw-page-heading">
    <div><h1>{title}</h1>{description && <p>{description}</p>}</div>{children && <div className="kbw-page-actions">{children}</div>}
  </header>;
}

export const describedColumns = (table: Dataset) => table.columns.filter(column => column.description?.trim()).length;

const CALIBER_STAGE_LABEL = {
  draft: '待起草',
  review: '待核对',
  verify: '待验证',
  ready: '已完成',
} as const;

export default function KnowledgeWorkspaceOverview({ detail, decision, releaseStatus, calibers, draftFiles, pendingReviewCount = 0, pendingConfirmations = 0, publishedViews, version, publishedAt, ruleCount, queryAvailable, preparing, onGo, onReview, onCaliberCheck, onDataset, onUpload, onAssociate, onAsk }: {
  detail: GroupDetail;
  decision: KnowledgeReleaseDecision;
  releaseStatus: 'loading' | 'failed' | 'ready';
  calibers?: CaliberTable[] | null;
  draftFiles?: DraftChange[];
  pendingReviewCount?: number;
  pendingConfirmations?: number;
  publishedViews?: number;
  version: number;
  publishedAt?: string | null;
  ruleCount?: number;
  queryAvailable: boolean;
  preparing: string | null;
  onGo: (section: KnowledgeSection) => void;
  onReview?: () => void;
  onCaliberCheck?: () => void;
  onDataset: (id: string, tab?: 'fields') => void;
  onUpload: () => void;
  onAssociate: () => void;
  onAsk?: () => void;
}) {
  const { group, datasets } = detail;
  const isCaliber = group.mode === 'CALIBER';
  const canManage = group.canManage && !group.deletionPending;
  const count = datasets.length;
  const external = datasets.filter(table => table.origin === 'datasource').length;
  const publishedDate = publishedAt && new Date(publishedAt).toLocaleDateString('zh-CN');
  const caliberList = calibers ?? [];
  const caliberStats = stageCounts(caliberList);
  const caliberCheck = publishCheck(caliberList);
  const caliberBlocking = caliberCheck.blocking.length;
  const caliberHints = caliberCheck.hints.length;
  const directory = selectionDirectory(caliberList);
  const draftObjects = draftChangeGroups(splitScaffoldingChanges(draftFiles ?? []).semantic);
  const hasNormalDraftFeed = !isCaliber && canManage && (draftObjects.length > 0 || pendingConfirmations > 0 || pendingReviewCount > 0);
  const openCaliberGate = onCaliberCheck ?? onReview ?? (() => onGo('calibers'));
  const releaseText = !canManage ? '查看当前模型和版本。' : releaseStatus === 'loading' ? '正在读取发布状态…'
    : releaseStatus === 'failed' ? '发布状态读取失败。'
      : isCaliber && caliberBlocking > 0 ? `口径清单还有 ${caliberBlocking} 项阻断未完成，完成后方可发布。`
        : isCaliber && caliberHints > 0 && !decision.objectCount && !decision.taskCount ? `全部口径已通过核对与验证，另有 ${caliberHints} 条取值提示可供参考。`
          : decision.blocker ? '有事项需要处理后才能发布。'
            : decision.objectCount ? `${decision.objectCount} 项语义草稿变更待审阅`
              : decision.republish ? '需要重新发布以恢复问数。'
                : decision.taskCount ? `${decision.taskCount} 项待办待处理`
                  : version ? '暂无待发布变更。' : isCaliber ? '口径清单尚未发布。' : '语义模型尚未发布。';
  const metric = (title: string, value: string | number, description: string, icon: IconName, onClick: () => void) =>
    <button type="button" className="kbw-card kbw-metric" onClick={onClick}>
      <span><Icon name={icon} size="sm" />{title}</span><Icon name="chevron" size="sm" className="kbw-metric-arrow" /><strong>{value}</strong><small>{description}</small>
    </button>;
  const progress = (label: string, description: string, step: number, done: boolean, active: boolean, action: () => void, link: string) =>
    <button type="button" className="kbw-step" data-done={done || undefined} data-active={active || undefined} onClick={action}>
      <span>{done ? <Icon name="check" size="sm" /> : step}</span><div><b>{label}</b>{description && <small>{description}</small>}</div><em>{link}<Icon name="chevron" size="sm" /></em>
    </button>;
  return <div className="kbw-page">
    <WorkspaceHeading title="概览" description={group.description?.trim() || (isCaliber
      ? (version ? '口径问数严格按核查验证后的口径清单取数。' : '上传结果表与业务文档，逐表完成起草、核对与验证后即可发布。')
      : (version ? '业务口径可持续完善，问数使用已发布版本。' : '添加数据集后即可准备语义模型。'))}>
      {canManage && <button type="button" className="da-btn" onClick={() => onGo('settings')}><Icon name="edit" size="sm" />编辑说明</button>}
    </WorkspaceHeading>
    <div className="kbw-steps" aria-label="分析主题准备状态">
      {progress('数据', count ? `已就绪 · ${count} 张表` : '上传文件或关联数据表', 1, count > 0, !count, () => onGo('datasets'), '数据集')}
      {isCaliber
        ? progress(
            '口径清单',
            !count ? '准备数据后开始'
              : !caliberList.length ? '待上传文档并起草口径'
                : caliberBlocking > 0 ? `${caliberStats.ready}/${caliberList.length} 张表就绪 · ${caliberBlocking} 项阻断`
                  : `${caliberStats.ready}/${caliberList.length} 张表全部验证通过`,
            2,
            count > 0 && caliberList.length > 0 && caliberBlocking === 0,
            count > 0 && (caliberBlocking > 0 || !version),
            () => onGo('calibers'),
            '口径工坊',
          )
        : progress('语义模型', decision.objectCount && releaseStatus === 'ready' ? `${decision.objectCount} 处草稿待审阅` : version ? '已建立语义模型' : count ? '待建模并发布' : '准备数据后开始', 2, version > 0, count > 0 && !version, () => onGo('graph'), '关系图')}
      {progress('问数', preparing ?? (onAsk ? '已启用' : queryAvailable ? '' : '待启用'), 3, !!onAsk, queryAvailable && !preparing, onAsk ?? (() => onGo(isCaliber ? 'calibers' : 'coach')), onAsk ? '去问数' : isCaliber ? '完成口径' : canManage ? '问数优化' : '已确认问答')}
    </div>
    <div className="kbw-metrics">
      {metric('数据集', count, external === count && count ? '全部来自数据源关联' : count ? '分析主题已接入的数据' : '上传或关联数据表', 'table', () => onGo('datasets'))}
      {isCaliber ? <>
        {canManage && metric('口径完成度', caliberList.length ? `${caliberStats.ready} / ${caliberList.length}` : '—',
          caliberList.length ? `待起草 ${caliberStats.draft} · 待核对 ${caliberStats.review} · 待验证 ${caliberStats.verify}` : '上传文档后按表起草', 'terms', () => onGo('calibers'))}
        {canManage && metric('发布门禁', caliberBlocking > 0 ? `${caliberBlocking} 项阻断` : caliberList.length ? '已就绪' : '待准备',
          caliberBlocking > 0 ? '全部解除后方可发布上线' : caliberHints > 0 ? `已全部验证 · ${caliberHints} 条取值提示` : '每张表均通过核对与验证', 'shield', openCaliberGate)}
      </> : <>
        {canManage && metric('业务规则', ruleCount ?? '—', count ? '供问数理解业务口径' : '数据就绪后可添加', 'terms', () => onGo('rules'))}
        {canManage && metric('公共视图', publishedViews ?? '—', count ? '已发布的公共视图' : '建模后可用', 'graph', () => onGo('assets'))}
      </>}
      <button type="button" className="kbw-card kbw-metric kbw-publish-metric" onClick={isCaliber ? openCaliberGate : (onReview ?? (() => onGo('graph')))}>
        <span><Icon name="file" size="sm" />发布状态</span>
        <strong data-live={version > 0 || undefined}>{version ? `v${version} 已发布` : '尚未发布'}</strong>
        <small>{version ? [publishedDate, isCaliber ? '问数按认证口径取数' : '问数使用线上版本'].filter(Boolean).join(' · ') : '发布后可基于此库提问'}</small>
      </button>
    </div>
    <div className="kbw-overview-columns">
      {count > 0 ? <div className="kbw-overview-stack">
        {isCaliber && canManage && caliberList.length > 0 && <section className="kbw-card">
          <div className="kbw-card-head"><h2>口径完成进度</h2><small>{caliberList.length} 张表</small>
            <button className="da-btn" type="button" onClick={() => onGo('calibers')}>进入口径工坊<Icon name="chevron" size="sm" /></button></div>
          <div className="kbw-overview-table"><table><thead><tr><th>数据表与文档</th><th>当前阶段</th><th>核对 / 验证</th><th>下一步</th></tr></thead>
            <tbody>{caliberList.map(t => {
              const stage = caliberStage(t);
              const p = stepProgress(t);
              const step = nextStep(t);
              const tableName = t.model.replace(/^ds_/, '');
              return <tr key={t.model}>
                <td><button title={`${tableName} · ${t.subject ?? t.model}`} type="button" onClick={() => onGo('calibers')}>
                  <Icon name="file" size="sm" />
                  <span className="kbw-table-tag">{tableName}</span>
                  {t.subject && t.subject !== tableName ? t.subject : null}
                  {t.documents.length > 0 && <span className="kbw-field-covered"> · {t.documents[0]}</span>}
                </button></td>
                <td><span className="kbw-caliber-stage" data-stage={stage}>{t.status === 'NO_DOCUMENT' ? '缺业务文档' : CALIBER_STAGE_LABEL[stage]}</span></td>
                <td>{t.listPath ? `核对 ${p.reviewed}/${p.reviewTotal} · 验证 ${p.passed}/${p.verifyTotal}` : '未起草'}</td>
                <td><button className="kbw-field-link" type="button" onClick={() => onGo(step.step === 'document' ? 'materials' : 'calibers')}>{step.label}<Icon name="chevron" size="sm" /></button></td>
              </tr>;
            })}</tbody></table></div>
          {caliberList.length > 0 && <div className="kbw-card-foot">共 {caliberList.length} 张结果表 · 全部验证通过后方可发布</div>}
        </section>}
        {isCaliber && canManage && directory.length > 0 && <section className="kbw-card">
          <div className="kbw-card-head">
            <h2>选表目录预览</h2><small>业务 × 统计对象</small>
            <span className="kbw-dir-status-pill" data-live={version > 0 || undefined}>{version > 0 ? '已发布生效' : '发布后生效'}</span>
          </div>
          <div className="kbw-overview-table kbw-directory-table"><table>
            <thead><tr><th>数据表</th><th>业务域</th><th>统计对象</th><th>默认指标</th><th>时间粒度</th></tr></thead>
            <tbody>{directory.map(row => {
              const tableName = row.model.replace(/^ds_/, '');
              return <tr key={row.model}>
                <td><span className="kbw-table-tag">{tableName}</span></td>
                <td title={row.business}>{row.business}</td>
                <td title={row.audience}>{row.audience}</td>
                <td title={row.metric}>{row.hasDefault ? row.metric : <span className="kbw-dir-muted">{row.metric}</span>}</td>
                <td>{row.grain}</td>
              </tr>;
            })}</tbody>
          </table></div>
        </section>}
        <section className="kbw-card">
          <div className="kbw-card-head"><h2>数据集</h2><small>{count} 个</small><button className="da-btn" type="button" onClick={() => onGo('datasets')}>查看全部<Icon name="chevron" size="sm" /></button></div>
          <div className="kbw-overview-table"><table><thead><tr><th>数据集</th><th>字段</th><th>字段说明</th><th>操作</th></tr></thead>
            <tbody>{datasets.slice(0, 5).map(table => {
              const described = describedColumns(table);
              const missing = table.columns.length - described;
              const desc = table.description?.trim();
              return <tr key={table.id}><td><button className="kbw-ov-table-btn" title={desc ? `${table.name} · ${desc}` : table.name} type="button" onClick={() => onDataset(table.id)}><Icon name="table" size="sm" /><span className="kbw-ov-table-copy"><strong>{table.name}</strong>{desc && <small>{desc}</small>}</span></button></td>
                <td>{table.columns.length}</td><td>{missing ? <button type="button" className="kbw-field-count" data-missing title={`缺 ${missing} 个字段的说明`}
                  onClick={() => onDataset(table.id, 'fields')}>{described}/{table.columns.length} · 缺 {missing}</button> : <span className="kbw-field-covered">已覆盖</span>}</td>
                <td><button className="kbw-field-link" type="button" aria-label={`查看 ${table.name}`} onClick={() => onDataset(table.id)}>查看<Icon name="chevron" size="sm" /></button></td></tr>;
            })}</tbody></table></div>
          <div className="kbw-card-foot">共 {count} 个数据集</div>
        </section>
        {hasNormalDraftFeed && <section className="kbw-card kbw-overview-drafts" aria-label="当前草稿变更">
          <div className="kbw-card-head">
            <h2>当前草稿变更</h2>
            <small>{draftObjects.length ? `${draftObjects.length} 处待发布变更` : '待处理事项'}</small>
            {onReview && <button className="da-btn" type="button" onClick={onReview}>审阅草稿<Icon name="chevron" size="sm" /></button>}
          </div>
          <ul className="kbw-draft-feed">
            {draftObjects.slice(0, 5).map(obj => <li key={obj.key}>
              <button type="button" className="kbw-draft-feed-row" onClick={() => (onReview ? onReview() : onGo('graph'))}>
                <span className="kbw-draft-dot" aria-hidden="true" />
                <span className="kbw-draft-cat">{obj.category}</span>
                <span className="kbw-draft-title" title={obj.title}>{obj.title}</span>
                <span className="kbw-draft-meta">{obj.files.length} 个文件</span>
                <span className="kbw-draft-pill">草稿</span>
              </button>
            </li>)}
            {pendingConfirmations > 0 && <li>
              <button type="button" className="kbw-draft-feed-row" onClick={() => (onReview ? onReview() : onGo('graph'))}>
                <span className="kbw-draft-dot is-warn" aria-hidden="true" />
                <span className="kbw-draft-cat is-warn">待确认</span>
                <span className="kbw-draft-title">有 {pendingConfirmations} 项建模口径需要你确认</span>
                <span className="kbw-draft-pill is-warn">待确认</span>
              </button>
            </li>}
            {pendingReviewCount > 0 && <li>
              <button type="button" className="kbw-draft-feed-row" onClick={() => onGo('coach')}>
                <span className="kbw-draft-dot is-warn" aria-hidden="true" />
                <span className="kbw-draft-cat is-warn">问数优化</span>
                <span className="kbw-draft-title">{pendingReviewCount} 条问答待复核（发布时暂缓生效）</span>
                <span className="kbw-draft-pill is-warn">待复核</span>
              </button>
            </li>}
          </ul>
          {draftObjects.length > 5 && <div className="kbw-card-foot">还有 {draftObjects.length - 5} 处变更，点击「审阅草稿」查看全部</div>}
        </section>}
      </div> : <section className="kbw-card kbw-empty-intro kbw-overview-intro">
        <h2><Icon name="database" size="sm" />{canManage ? '先放一份数据进来' : '暂无数据集'}</h2>
        <p>{canManage ? '可以上传 Excel、CSV，也可以关联数据库中的业务表。' : '添加数据后，这里会展示数据集和模型准备情况。'}</p>
        {canManage && <div className="kbw-page-actions">
          <button type="button" className="da-btn da-btn-primary" onClick={onUpload}><Icon name="upload" size="sm" />上传文件</button>
          <button type="button" className="da-btn" onClick={onAssociate}><Icon name="database" size="sm" />关联数据源</button>
        </div>}
        {canManage && <small>支持 Excel、CSV 与多工作表文件。</small>}
      </section>}
      <div className="kbw-side-cards kbw-overview-side">
        {canManage && !count && <section className="kbw-card kbw-card-pad">
          <h2><Icon name="file" size="sm" />没有文件？</h2><p>用内置示例数据体验从建模到问数的流程。</p>
          <button type="button" className="da-btn" onClick={onUpload}>查看示例数据<Icon name="chevron" size="sm" /></button>
        </section>}
        {count > 0 && <section className="kbw-card kbw-card-pad">
          <h2><Icon name="file" size="sm" />{isCaliber ? '口径发布门禁' : '发布'}</h2>
          <p>{releaseText}</p>
          <button type="button" className="da-btn" onClick={isCaliber ? openCaliberGate : (hasNormalDraftFeed ? () => onGo('engineering') : (onReview ?? (() => onGo('graph'))))}>
            {isCaliber
              ? (caliberBlocking > 0 ? `发布检查（${caliberBlocking} 项阻断）` : caliberHints > 0 ? `发布检查（${caliberHints} 条提示）` : '发布检查')
              : hasNormalDraftFeed ? '查看工程快照' : onReview ? '审阅草稿' : '查看模型'}<Icon name="chevron" size="sm" />
          </button>
        </section>}
        <section className="kbw-card kbw-card-pad">
          <h2><Icon name="shield" size="sm" />成员与权限</h2>
          <p>{group.ownerUsername && `创建者 ${group.ownerUsername} · `}你的角色为{canManage ? '「管理」' : '「使用」'}。</p>
          <button className="da-btn" type="button" onClick={() => onGo('members')}>{canManage ? '管理成员' : '查看权限'}</button>
        </section>
        {count > 0 && <KnowledgeSourceConnection datasets={datasets} canManage={canManage} compact onAssociate={onAssociate} />}
      </div>
    </div>
  </div>;
}
