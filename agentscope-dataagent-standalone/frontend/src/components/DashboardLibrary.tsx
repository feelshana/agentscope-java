import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { createDashboard, Dashboard, listDashboards } from '../api/dashboards';
import { parseDashboardCreateSearch } from '../utils/queryGuidance';
import { getToken } from '../api/auth';
import DashboardMetadataDialog from './DashboardMetadataDialog';
import DashboardKnowledgePicker from './DashboardKnowledgePicker';
import DashboardKnowledgeDrawer from './DashboardKnowledgeDrawer';
import { dashboardNameFromKnowledgeBase, dashboardStatuses, dashboardViewKey, readDashboardView, saveDashboardView, selectDashboards, DashboardSort, DashboardView } from './dashboardLibraryState';
import { DatasetGroup, listGroups } from '../api/datasets';
import DataSourceDialog from './DataSourceDialog';
import { KnowledgeBreadcrumb, WorkspaceMenu } from './KnowledgeWorkspace';
import DashboardPermissions from './DashboardPermissions';
import DashboardDeleteDialog from './DashboardDeleteDialog';
import { dashboardErrorText, dashboardStatus } from './dashboardState';
import { dashboardThumbnail } from './dashboardThumbnails';
import Icon from './Icon';

const filters = [['all', '全部'], ['mine', '我创建的'], ['manage', '可管理'], ['use', '可使用']] as const;
const sortOptions: readonly [DashboardSort, string][] = [['updated', '最近更新'], ['created', '最近创建'], ['name', '名称排序']];

function DashboardSelectMenu<T extends string>({ label, value, options, onChange }: {
  label: string;
  value: T;
  options: readonly (readonly [T, string])[];
  onChange: (next: T) => void;
}) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const current = options.find(([v]) => v === value)?.[1] ?? options[0]?.[1] ?? '';

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(event.target as Node)) setOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setOpen(false);
    };
    document.addEventListener('mousedown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('mousedown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  return <div ref={rootRef} className="dashboard-select">
    <button
      type="button"
      className="dashboard-select-trigger"
      aria-label={label}
      aria-haspopup="listbox"
      aria-expanded={open}
      onClick={() => setOpen(v => !v)}
    >
      <span>{current}</span>
      <Icon name="chevron" size="sm" />
    </button>
    {open && <div className="dashboard-select-menu" role="listbox" aria-label={label}>
      {options.map(([optValue, optLabel]) => (
        <button
          key={optValue}
          type="button"
          role="option"
          aria-selected={optValue === value}
          onClick={() => { onChange(optValue); setOpen(false); }}
        >
          <span>{optLabel}</span>
          {optValue === value && <Icon name="check" size="sm" />}
        </button>
      ))}
    </div>}
  </div>;
}
function updated(value: string) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '更新时间暂不可用' : `更新于 ${date.toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })}`;
}

function DashboardCard({ item, group, onPermissions, onDelete, onEdit, onKnowledge }: { item: Dashboard; group?: DatasetGroup; onPermissions: () => void; onDelete: () => void; onEdit: () => void; onKnowledge: () => void }) {
  const status = dashboardStatus(item);
  const publishedImage = dashboardThumbnail(item.id, item.publishedRevision);
  const image = !item.deletionPending && (publishedImage || (item.canEdit ? dashboardThumbnail(item.id, item.revision) : undefined));
  const path = `/dashboards/${item.id}`;
  const viewing = item.publishedRevision ? `${path}?view=published` : path;
  const hasCreatedAt = Boolean(item.createdAt && Number.isFinite(Date.parse(item.createdAt)));
  return <article className="dashboard-library-item">
    <Link className={`dashboard-cover${image ? '' : ' is-empty'}`} to={viewing} aria-disabled={item.deletionPending || undefined} onClick={event => { if (item.deletionPending) event.preventDefault(); }} aria-label={`${item.publishedRevision ? '查看' : '预览草稿'}：${item.title}`}>
      {image ? <><img src={image} alt={`${item.title}的图表预览`} /><span className="dashboard-cover-caption">{publishedImage ? '最近查看的图表' : '最近查看的草稿图表'}</span></>
        : <div className="dashboard-cover-empty"><span className="dashboard-feature-icon"><Icon name="chart" /></span><strong>{item.publishedRevision ? '业务全景，一目了然' : '从一个想法开始'}</strong><span>{item.publishedRevision ? '打开看板，查看完整图表' : '继续对话，完善第一版看板'}</span></div>}
    </Link>
    <div className="dashboard-card-body"><div className="dashboard-card-heading"><h3 title={item.title}>{item.title}</h3><WorkspaceMenu label={`${item.title}的操作`} items={[...(item.canEdit && !item.deletionPending ? [{ label: '编辑基本信息', icon: 'edit' as const, onClick: onEdit }] : []), { label: '访问权限', icon: 'shield', onClick: onPermissions }, ...(item.canEdit ? [{ label: item.deletionPending ? '重试清理' : '删除看板', icon: 'trash' as const, danger: true, onClick: onDelete }] : [])]} /></div><div className="dashboard-card-badges"><span className={`dashboard-badge ${status.kind}`}>{status.label}</span><span className="dashboard-access-badge">{item.canPublish ? '可管理' : '可使用'}</span></div>
      {item.description?.trim() && <p className="dashboard-card-description" title={item.description}>{item.description}</p>}
      <div className="dashboard-card-meta"><div className="dashboard-card-provenance"><button type="button" className="dashboard-card-source" disabled={!group?.canQuery || group.deletionPending} title={group?.name ? `查看分析主题资料：${group.name}` : '分析主题暂不可用'} aria-label={`查看分析主题资料：${group?.name || '分析主题暂不可用'}`} onClick={onKnowledge}><Icon name="book" size="sm" /><span className="dashboard-card-source-name">{group?.name || '分析主题暂不可用'}</span><Icon name="chevron" size="sm" /></button><span className="dashboard-card-creator" title={`创建人：${item.creatorName || '暂不可用'}`}><Icon name="user" size="sm" /><span>{item.creatorName || '创建人暂不可用'}</span></span></div><div className="dashboard-card-dates"><span className="dashboard-card-updated" title={item.updatedAt}>{updated(item.updatedAt)}</span>{hasCreatedAt && <span className="dashboard-card-created">{`创建于 ${new Date(item.createdAt!).toLocaleDateString('zh-CN')}`}</span>}</div></div>
    </div>
    <footer className="dashboard-card-bottom">{item.deletionPending ? <button onClick={onDelete}>重试清理</button> : <><Link to={viewing}><Icon name="chart" size="sm" />{item.publishedRevision ? '查看看板' : '预览草稿'}</Link>{item.canEdit && <Link to={path}><Icon name="edit" size="sm" />继续编辑</Link>}</>}</footer>
  </article>;
}

export default function DashboardLibrary() {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const [items, setItems] = useState<Dashboard[]>([]);
  const [groups, setGroups] = useState<DatasetGroup[]>([]);
  const [group, setGroup] = useState('');
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [initialPrompt, setInitialPrompt] = useState('');
  const [sourceUnavailable, setSourceUnavailable] = useState(false);
  const [fillNotice, setFillNotice] = useState('');
  const [permissions, setPermissions] = useState<Dashboard | null>(null);
  const [removing, setRemoving] = useState<Dashboard | null>(null);
  const [filter, setFilter] = useState<(typeof filters)[number][0]>('all');
  const [query, setQuery] = useState('');
  const [status, setStatus] = useState('all');
  const [sort, setSort] = useState<DashboardSort>('updated');
  const [viewKey] = useState(() => dashboardViewKey(getToken()));
  const [view, setView] = useState<DashboardView>(() => readDashboardView(dashboardViewKey(getToken())));
  const [editing, setEditing] = useState<Dashboard | null>(null);
  const [knowledgeId, setKnowledgeId] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [creating, setCreating] = useState(false);
  const [formOpen, setFormOpen] = useState(false);
  const [error, setError] = useState('');
  const [formError, setFormError] = useState('');
  useEffect(() => {
    let disposed = false;
    Promise.all([listDashboards(), listGroups()]).then(([dashboards, knowledge]) => {
      if (disposed) return;
      setItems(dashboards); setGroups(knowledge);
    }).catch(e => { if (!disposed) setError(dashboardErrorText(e)); }).finally(() => { if (!disposed) setLoading(false); });
    return () => { disposed = true; };
  }, []);
  const sources = useMemo(() => groups.filter(g => g.canQuery && (g.publishedVersion ?? 0) > 0 && !g.deletionPending), [groups]);
  const groupMap = useMemo(() => new Map(groups.map(g => [g.id, g])), [groups]);
  const visible = useMemo(() => selectDashboards(items, groupMap, filter, query, status, sort), [items, groupMap, filter, query, status, sort]);
  const filtered = filter !== 'all' || Boolean(query.trim()) || status !== 'all';
  const clearFilters = () => { setFilter('all'); setQuery(''); setStatus('all'); };
  const changeView = (next: DashboardView) => { setView(next); saveDashboardView(viewKey, next); };
  const refresh = async () => {
    try { const [dashboards, knowledge] = await Promise.all([listDashboards(), listGroups()]); setItems(dashboards); setGroups(knowledge); setError(''); }
    catch (e) { setError(dashboardErrorText(e)); }
  };
  const selectedSource = sources.find(source => source.id === group);
  const duplicateName = Boolean(title.trim()) && items.some(item => item.title.trim() === title.trim());
  useEffect(() => {
    if (loading) return;
    const prefill = parseDashboardCreateSearch(searchParams);
    if (!prefill.open) return;
    const targetSource = prefill.groupId ? sources.find(source => source.id === prefill.groupId) : sources[0];
    setGroup(targetSource?.id ?? '');
    setSourceUnavailable(Boolean(prefill.groupId && !targetSource));
    setTitle(prefill.title || (targetSource ? dashboardNameFromKnowledgeBase(targetSource.name) : ''));
    setDescription('');
    setInitialPrompt(prefill.prompt);
    setFillNotice('');
    setFormError('');
    setFormOpen(true);
    setSearchParams(previous => {
      const next = new URLSearchParams(previous);
      next.delete('create');
      next.delete('groupId');
      next.delete('title');
      next.delete('prompt');
      return next;
    }, { replace: true });
  }, [loading, searchParams, setSearchParams, sources]);
  const open = () => { setTitle(''); setDescription(''); setInitialPrompt(''); setSourceUnavailable(false); setFillNotice(''); setFormError(''); if (!selectedSource) setGroup(sources[0]?.id || ''); setFormOpen(true); };
  const useSourceName = () => {
    if (!selectedSource) return;
    setTitle(dashboardNameFromKnowledgeBase(selectedSource.name));
    setFillNotice(selectedSource.name.trim().length > 80 ? '已填入分析主题名称，超出80字的部分已截取，可继续修改。' : '已填入分析主题名称，可继续修改。');
  };
  const create = async (event: React.FormEvent) => {
    event.preventDefault(); if (!selectedSource || !title.trim() || creating) return;
    setCreating(true); setFormError('');
    try {
      const dashboard = await createDashboard(group, title, description);
      const nextUrl = initialPrompt
        ? `/dashboards/${dashboard.id}?prompt=${encodeURIComponent(initialPrompt)}`
        : `/dashboards/${dashboard.id}`;
      navigate(nextUrl);
    } catch (e) { setFormError(dashboardErrorText(e)); setCreating(false); }
  };
  return <div className="dashboard-library kw-page workspace-overview">
    <KnowledgeBreadcrumb items={[{ label: '返回对话', to: '/chat' }, { label: '分析主题建仪表盘' }]} />
    <div className="kw-scroll"><div className="kw-content">
    <header className="kw-pagehead"><div className="kw-heading"><h1>分析主题建仪表盘</h1><p>基于分析主题对话生成业务看板；要用 DataEase 数据集生成，请到“数据集建仪表盘”。</p></div><div className="kw-actions"><button className="dashboard-secondary" aria-label="刷新看板列表" disabled={loading} onClick={() => void refresh()}><Icon name="refresh" size="sm" /></button><button className="dashboard-primary" onClick={open} disabled={loading}><Icon name="plus" size="sm" />新建看板</button></div></header>
    {error && <div className="dashboard-notice error" role="alert">{error}</div>}
    <div className="dashboard-library-toolbar">
      <label className="dashboard-search"><Icon name="search" size="sm" /><input type="search" aria-label="搜索看板" placeholder="搜索看板名称、描述或分析主题…" maxLength={160} value={query} onChange={e => setQuery(e.target.value)} /></label>
      <div className="dashboard-segment" role="group" aria-label="看板范围">{filters.map(([value, label]) => <button type="button" key={value} aria-pressed={filter === value} onClick={() => setFilter(value)}>{label}</button>)}</div>
      <div className="dashboard-toolbar-end">
        <DashboardSelectMenu
          label="按看板状态筛选"
          value={status}
          options={[['all', '状态 · 全部'] as const, ...dashboardStatuses.filter(([value]) => value !== 'deleting' || items.some(item => item.deletionPending))]}
          onChange={setStatus}
        />
        <DashboardSelectMenu
          label="看板排序"
          value={sort}
          options={sortOptions}
          onChange={setSort}
        />
        <div className="dashboard-segment dashboard-view-toggle" role="group" aria-label="看板视图"><button type="button" aria-label="卡片视图" aria-pressed={view === 'grid'} onClick={() => changeView('grid')}><Icon name="table" size="sm" /></button><button type="button" aria-label="列表视图" aria-pressed={view === 'rows'} onClick={() => changeView('rows')}><Icon name="list" size="sm" /></button></div>
      </div>
    </div>
    {knowledgeId && <DashboardKnowledgeDrawer key={knowledgeId} groupId={knowledgeId} onClose={() => setKnowledgeId(null)} />}
    {!loading && !error && <p className="dashboard-result-count" role="status">共 <strong>{visible.length}</strong> 个看板{filtered && <button className="dashboard-secondary clear" onClick={clearFilters}>重置筛选</button>}</p>}
    {loading ? <div className="dashboard-loading" role="status">正在读取看板…</div> : visible.length ? <div className={view === 'grid' ? 'dashboard-grid' : 'dashboard-rows'}>{visible.map(item => <DashboardCard key={item.id} item={item} group={groupMap.get(item.groupId)} onPermissions={() => setPermissions(item)} onDelete={() => setRemoving(item)} onEdit={() => setEditing(item)} onKnowledge={() => setKnowledgeId(item.groupId)} />)}</div>
      : <div className="dashboard-library-empty"><span className="dashboard-feature-icon"><Icon name="chart" /></span><h3>{items.length ? '没有找到匹配的看板' : '你的第一张看板，从一个问题开始'}</h3><p>{items.length ? '试试其他关键词，或调整看板范围和状态。' : '选好分析主题，告诉助手你关心的指标、趋势和业务表现。'}</p>{filtered && <button className="dashboard-secondary" onClick={clearFilters}>重置筛选</button>}</div>}
    </div></div>
    {editing && <DashboardMetadataDialog dashboard={editing} onClose={() => setEditing(null)} onSaved={next => { setItems(previous => previous.map(item => item.id === next.id ? { ...item, ...next, html: null } : item)); setEditing(null); }} />}
    {permissions && <DashboardPermissions dashboard={permissions} name={groupMap.get(permissions.groupId)?.name || '当前分析主题'} onClose={() => setPermissions(null)} onChanged={() => void refresh()} />}
    {removing && <DashboardDeleteDialog dashboard={removing} onClose={() => setRemoving(null)} onChanged={() => void refresh()} onDeleted={() => { setItems(previous => previous.filter(item => item.id !== removing.id)); setRemoving(null); }} />}
    {formOpen && <DataSourceDialog className="dashboard-dialog" title="新建看板" description="选择分析主题并命名，也可以补充用途说明。进入创作页后再聊聊你的需求。" busy={creating} onClose={() => setFormOpen(false)}>
      <form onSubmit={create}><div className="dashboard-dialog-body">{formError && <p className="dashboard-notice error" role="alert">{formError}</p>}
        <div className="dashboard-field"><label id="dashboard-group-label" htmlFor="dashboard-group">分析主题 <span className="dashboard-required" aria-hidden="true">*</span></label>
          <DashboardKnowledgePicker id="dashboard-group" sources={sources} value={group} disabled={creating} onChange={value => { setGroup(value); setSourceUnavailable(false); setFillNotice(''); }} />
          {sourceUnavailable && <p className="dashboard-notice error" role="alert">问答使用的分析主题当前不可用。请重新选择看板的数据来源。</p>}
          <small>{sources.length ? '仅使用你有查询权限的已发布分析主题' : <>还没有可用的已发布分析主题。<Link to="/configure/datasets">前往分析主题完成建模并发布</Link></>}</small>
        </div>
        <div className="dashboard-field"><div className="dashboard-field-heading"><label htmlFor="dashboard-title">看板名称 <span className="dashboard-required" aria-hidden="true">*</span></label><button type="button" className="dashboard-use-source-name" disabled={creating || !selectedSource} title="用所选分析主题名称替换当前名称，填入后可自行修改" onClick={useSourceName}><Icon name="copy" size="sm" />使用分析主题名称</button></div>
          <input id="dashboard-title" aria-label="看板名称" required value={title} disabled={creating} maxLength={80} placeholder="例如：业务经营概览" onChange={event => { setTitle(event.target.value); setFillNotice(''); }} />
          {fillNotice && <small role="status">{fillNotice}</small>}{duplicateName && <small className="dashboard-name-hint">已有可见看板使用此名称，仍可创建；建议补充用途便于区分。</small>}
        </div>
        <label className="dashboard-field" htmlFor="dashboard-create-description">描述 <span className="dashboard-optional">选填</span><textarea id="dashboard-create-description" aria-label="描述（选填）" aria-describedby="dashboard-create-description-count" rows={3} maxLength={500} value={description} disabled={creating} placeholder="例如：供区域负责人每周查看销售表现与重点门店。" onChange={event => setDescription(event.target.value)} /><small id="dashboard-create-description-count">{description.length}/500</small></label>
      </div><footer className="dashboard-dialog-foot"><button className="dashboard-secondary clear" type="button" disabled={creating} onClick={() => setFormOpen(false)}>取消</button><button className="dashboard-primary" disabled={!selectedSource || !title.trim() || creating} type="submit">{creating ? '正在创建…' : '创建并进入'}</button></footer></form>
    </DataSourceDialog>}
  </div>;
}
