import { tourActive, tourSignal } from '../../state/guidedTour';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { KnowledgeBreadcrumb, WorkspaceMenu } from '../../components/KnowledgeWorkspace';
import KnowledgeBaseMembersModal from '../../components/KnowledgeBaseMembersModal';
import EmptyIllustration from '../../components/EmptyIllustration';
import Icon from '../../components/Icon';
import { toast } from '../../components/Toast';
import { isAdmin } from '../../api/auth';
import { createGroup, DatasetGroup, deleteGroup, KnowledgeMode, listGroups, updateGroup } from '../../api/datasets';
import { listModelingHubSummaries, type ModelingHubSummary } from '../../api/semanticModeling';
import { knowledgePath, modelingPath, openKnowledgeWorkspace } from './knowledgeWorkspaceRoutes';
import './DatasetsPage.css';

const NAME_RE = /^[一-龥A-Za-z0-9_-]{1,100}$/;
/** spec149 P7-2: how the knowledge base answers questions, chosen once at creation. */
const MODE_CHOICES: {
  mode: KnowledgeMode;
  title: string;
  badge: string;
  flow: string;
  summary: string;
  specs: [string, string][];
}[] = [
  {
    mode: 'NORMAL',
    title: '普通问数',
    badge: '灵活分析',
    flow: '多表关联 → 语义模型与业务规则',
    summary: '基于语义模型、关系与业务规则智能分析，适合明细表与多维自由探索。',
    specs: [
      ['适用数据', '订单/交易等明细表、多表关联'],
      ['问数方式', '语义模型 + 业务规则 + 自由追问'],
      ['发布节奏', '自动建模校验通过即可发布'],
    ],
  },
  {
    mode: 'CALIBER',
    title: '口径问数',
    badge: '口径管控',
    flow: '业务文档 → 逐条核对与验证发布',
    summary: '按业务文档建立口径清单，逐条人工核对与验证后按标准口径精准取数。',
    specs: [
      ['适用数据', '预汇总结果表、强治理核心报表'],
      ['问数方式', '口径清单 + 人工核验 + 严格取数'],
      ['发布节奏', '全部口径核对验证通过后方可发布'],
    ],
  },
];

function FilterDropdown<T extends string>({ label, value, options, onChange }: {
  label: string;
  value: T;
  options: readonly { value: T; label: string }[];
  onChange: (next: T) => void;
}) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') { event.stopPropagation(); setOpen(false); }
    };
    document.addEventListener('pointerdown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('pointerdown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);
  const current = options.find(opt => opt.value === value) ?? options[0];
  return <div ref={root} className="kb-filter-menu">
    <button type="button" className="kb-filter-trigger" aria-label={label} aria-haspopup="listbox" aria-expanded={open}
      onClick={() => setOpen(v => !v)}>
      <span>{current.label}</span>
      <Icon name="chevron" size="sm" />
    </button>
    {open && <div className="kb-filter-popover" role="listbox" aria-label={label}>
      {options.map(opt => (
        <button key={opt.value} type="button" role="option" aria-selected={opt.value === value}
          className={`kb-filter-option${opt.value === value ? ' is-selected' : ''}`}
          onClick={() => { onChange(opt.value); setOpen(false); }}>
          <span>{opt.label}</span>
          {opt.value === value && <Icon name="check" size="sm" />}
        </button>
      ))}
    </div>}
  </div>;
}

const TOUR_GROUP_NAME = '我的第一个分析主题';
const PAGE_SIZE = 20;
const PERMISSIONS = [
  ['all', '全部'],
  ['manage', '可管理'],
  ['use', '仅可使用'],
] as const;
type Permission = (typeof PERMISSIONS)[number][0];
type GroupStatus = 'published' | 'model' | 'data';
const STATUS_LABELS: Record<GroupStatus, string> = {
  published: '已发布',
  model: '待建模',
  data: '待添加数据',
};
const shortDate = new Intl.DateTimeFormat('zh-CN', { month: 'long', day: 'numeric' });
const chatCountFormat = new Intl.NumberFormat('zh-CN');

function groupStatus(group: DatasetGroup): GroupStatus {
  if (group.publishedVersion) return 'published';
  return group.datasetCount > 0 ? 'model' : 'data';
}

export default function DatasetsPage() {
  const navigate = useNavigate();
  const admin = isAdmin();
  const [groups, setGroups] = useState<DatasetGroup[]>([]);
  const [error, setError] = useState<string | null>(null);
  const creating = useRef(false);
  const [formOpen, setFormOpen] = useState(false);
  const [editGroup, setEditGroup] = useState<DatasetGroup | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [nameError, setNameError] = useState<string | null>(null);
  const nameInputRef = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [mode, setMode] = useState<KnowledgeMode>('NORMAL');
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [query, setQuery] = useState('');
  const [sort, setSort] = useState('date');
  const [page, setPage] = useState(0);
  const [permission, setPermission] = useState<Permission>('all');
  const [status, setStatus] = useState('all');
  const [modeFilter, setModeFilter] = useState<'all' | KnowledgeMode>('all');
  const [includeExamples, setIncludeExamples] = useState(false);
  const [search, setSearch] = useState('');
  const [memberGroup, setMemberGroup] = useState<DatasetGroup | null>(null);
  const [viewMode, setViewMode] = useState<'grid' | 'rows'>('grid');
  const [summaries, setSummaries] = useState<Map<string, ModelingHubSummary>>(() => new Map());

  const request = useRef<AbortController | null>(null);
  const refresh = useCallback(async () => {
    request.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setLoading(true);
    try {
      const result = await listGroups(controller.signal, false, {
        search, sort, listing: 'LIBRARY', includeExamples: admin && includeExamples,
      });
      if (controller.signal.aborted) return;
      setGroups(result);
      setError(null);
    } catch (e) {
      if (controller.signal.aborted) return;
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      if (request.current === controller) setLoading(false);
    }
  }, [search, sort, admin, includeExamples]);

  useEffect(() => {
    const timer = window.setTimeout(() => setSearch(query), 250);
    return () => window.clearTimeout(timer);
  }, [query]);

  useEffect(() => {
    refresh();
    return () => request.current?.abort();
  }, [refresh]);

  useEffect(() => {
    if (!formOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !busy) setFormOpen(false);
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [formOpen, busy]);

  // spec104: the new-user checklist links here to create a knowledge base or a data source.
  const [searchParams, setSearchParams] = useSearchParams();
  useEffect(() => {
    const create = searchParams.get('create') === '1';
    const datasource = searchParams.get('datasource') === '1';
    if (!create && !datasource) return;
    if (create) { openCreate(); if (tourActive()) setName(TOUR_GROUP_NAME); }
    if (datasource) { navigate('/configure/datasources?create=1', { replace: true }); return; }
    setSearchParams({}, { replace: true });
  }, [searchParams, setSearchParams, navigate]);

  function openCreate() {
    setEditGroup(null);
    setName('');
    setDescription('');
    setMode('NORMAL');
    setFormError(null);
    setNameError(null);
    setFormOpen(true);
  }

  function openEdit(group: DatasetGroup, event?: React.MouseEvent) {
    event?.stopPropagation();
    setEditGroup(group);
    setName(group.name);
    setDescription(group.description ?? '');
    setFormError(null);
    setNameError(null);
    setFormOpen(true);
  }

  async function handleSave() {
    if (creating.current) return;
    const trimmed = name.trim();
    if (!trimmed) {
      setNameError('请输入分析主题名称');
      setFormError(null);
      nameInputRef.current?.focus();
      return;
    }
    if (!NAME_RE.test(trimmed)) {
      setNameError('名称只能包含中文、字母、数字、- 或 _，长度 1–100 字符');
      setFormError(null);
      nameInputRef.current?.focus();
      return;
    }
    if (description.length > 1000) {
      setFormError('描述不能超过 1000 字');
      return;
    }
    creating.current = true;
    setBusy(true);
    setFormError(null);
    setNameError(null);
    try {
      const g = editGroup
        ? await updateGroup(editGroup.id, trimmed, description.trim())
        : await createGroup(trimmed, description.trim(), mode);
      setFormOpen(false);
      setName('');
      setDescription('');
      toast(editGroup ? '分析主题已更新' : '分析主题已创建', 'success');
      await refresh();
      if (!editGroup) { tourSignal('kb-created', { groupId: g.id }); navigate(`${knowledgePath(g.id)}?section=datasets`); }
    } catch (e) {
      const text = e instanceof Error ? e.message : String(e);
      // The tour's suggested name may be taken; a new one lets the user just click again.
      if (tourActive() && text.includes('already exists')) {
        setName(`${TOUR_GROUP_NAME}-${Math.floor(Math.random() * 900) + 100}`);
        setFormError('这个名称已经用过，已换一个新名称，再点一次“创建”。');
      } else setFormError(text);
    } finally {
      creating.current = false;
      setBusy(false);
    }
  }

  async function handleDelete(id: string, ev?: React.MouseEvent) {
    ev?.stopPropagation();
    if (!window.confirm('删除该分析主题？将停止相关执行，清理导入数据表、建模文件和库内配置。外部数据库原表、历史回答及附件保留。')) return;
    setBusy(true);
    try {
      await deleteGroup(id);
      toast('分析主题已删除', 'success');
      await refresh();
    } catch (e) {
      const message = e instanceof Error ? e.message : String(e);
      await refresh();
      setError(message);
    } finally {
      setBusy(false);
    }
  }

  const matching = groups.filter(group => {
    if (status !== 'all' && groupStatus(group) !== status) return false;
    if (modeFilter !== 'all' && (group.mode ?? 'NORMAL') !== modeFilter) return false;
    return true;
  });
  const manageable = matching.filter(group => group.canManage).length;
  const permissionCounts = { all: matching.length, manage: manageable, use: matching.length - manageable };
  const filtered = permission === 'all' ? matching : matching.filter(group => group.canManage === (permission === 'manage'));
  const total = filtered.length;
  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));
  const currentPage = Math.min(page, pages - 1);
  const visible = filtered.slice(currentPage * PAGE_SIZE, (currentPage + 1) * PAGE_SIZE);
  const summaryKey = visible.filter(g => g.canManage && !g.deletionPending).map(g => g.id).join(',');
  useEffect(() => {
    if (!summaryKey) return;
    const ids = summaryKey.split(',');
    const controller = new AbortController();
    const chunks: string[][] = [];
    for (let i = 0; i < ids.length; i += 10) chunks.push(ids.slice(i, i + 10));
    void Promise.all(chunks.map(chunk => listModelingHubSummaries(chunk, controller.signal).catch(() => [] as ModelingHubSummary[])))
      .then(batches => {
        if (controller.signal.aborted) return;
        setSummaries(previous => {
          const next = new Map(previous);
          for (const batch of batches) for (const item of batch) next.set(item.groupId, item);
          return next;
        });
      });
    return () => controller.abort();
  }, [summaryKey]);
  const hasFilters = Boolean(query.trim()) || permission !== 'all' || status !== 'all' || modeFilter !== 'all';
  const showCreateCard = viewMode === 'grid' && !loading && !error && !hasFilters && currentPage === pages - 1;
  const clearFilters = () => {
    setQuery('');
    setSearch('');
    setPermission('all');
    setStatus('all');
    setModeFilter('all');
    setPage(0);
  };
  const openCard = (group: DatasetGroup, section?: 'datasets') => {
    if (group.deletionPending) return;
    const path = knowledgePath(group.id) + (section ? '?section=datasets' : '');
    if (!openKnowledgeWorkspace(path)) navigate(path);
  };
  return (
    <div className="kw-page workspace-overview kb-library">
      <KnowledgeBreadcrumb items={[{ label: '返回对话', to: '/chat' }, { label: '分析主题' }]} />
      <div className="kw-scroll"><div className="kw-content">
        <div className="kw-pagehead">
          <div className="kw-heading"><h1>分析主题</h1><p>面向统计结果表、少量明细表，适合单源、中小数据量场景，快速支撑Data Agent开展智能问数与自助分析。</p></div>
          <div className="kw-actions">
            <button className="da-btn" onClick={() => navigate('/configure/datasources')}><Icon name="database" size="sm" />数据源管理</button>
            <button className="da-btn da-btn-primary" onClick={openCreate} disabled={busy}><Icon name="plus" size="sm" />创建分析主题</button>
          </div>
        </div>
        {error && <div className="kw-alert" role="alert">{error}<button className="da-btn da-btn-sm" onClick={refresh}>重试</button></div>}
        <div className="kw-toolbar">
          <label className="kw-search">
            <Icon name="search" size="sm" />
            <input type="search" aria-label="搜索分析主题" placeholder="搜索分析主题名称或说明…" maxLength={100}
              value={query} onChange={e => { setQuery(e.target.value); setPage(0); }} />
          </label>
          <div className="kb-permission-filter" role="group" aria-label="按分析主题权限筛选">
            {PERMISSIONS.map(([value, label]) => (
              <button key={value} type="button" aria-pressed={permission === value}
                onClick={() => { setPermission(value); setPage(0); }}>
                {label}{!loading && !error && <b>{permissionCounts[value]}</b>}
              </button>
            ))}
          </div>
          <div className="kb-toolbar-end">
            {admin && <label className="kb-example-toggle">
              <input type="checkbox" checked={includeExamples}
                onChange={e => { setIncludeExamples(e.target.checked); setPage(0); }} />
              显示示例库
            </label>}
            <FilterDropdown
              label="按问数方式筛选"
              value={modeFilter}
              options={[
                { value: 'all', label: '方式 · 全部' },
                { value: 'NORMAL', label: '普通问数' },
                { value: 'CALIBER', label: '口径问数' },
              ]}
              onChange={next => { setModeFilter(next); setPage(0); }}
            />
            <FilterDropdown
              label="按分析主题状态筛选"
              value={status}
              options={[
                { value: 'all', label: '状态 · 全部' },
                ...Object.entries(STATUS_LABELS).map(([value, label]) => ({ value, label })),
              ]}
              onChange={next => { setStatus(next); setPage(0); }}
            />
            <FilterDropdown
              label="分析主题排序"
              value={sort}
              options={[
                { value: 'date', label: '最近创建' },
                { value: 'name', label: '名称排序' },
                { value: 'visits', label: '访问量排序' },
              ]}
              onChange={next => { setSort(next); setPage(0); }}
            />
            <div className="kw-viewtoggle" role="group" aria-label="分析主题视图">
              <button type="button" aria-label="卡片视图" aria-pressed={viewMode === 'grid'} onClick={() => setViewMode('grid')}><Icon name="table" size="sm" /></button>
              <button type="button" aria-label="列表视图" aria-pressed={viewMode === 'rows'} onClick={() => setViewMode('rows')}><Icon name="list" size="sm" /></button>
            </div>
          </div>
        </div>
        <p className="kb-result-count" role="status">{loading ? '加载中…' : error ? null : <>共 <strong>{total}</strong> 个分析主题</>}</p>
        <div className={viewMode === 'grid' ? 'kw-grid kb-grid' : 'kw-rows kb-list'}
          hidden={!loading && !total && !showCreateCard}>
          {loading && [0, 1, 2, 3].map(i => <div key={i} className="kw-card kb-card kb-skeleton" aria-hidden="true"><div className="da-skeleton da-skeleton-line" /><div className="da-skeleton da-skeleton-line" style={{ marginTop: 20 }} /></div>)}
          {!loading && visible.map(g => {
            const state = groupStatus(g);
            const preparing = !g.publishedVersion && g.canManage;
            const detailPath = knowledgePath(g.id);
            const isCaliber = g.mode === 'CALIBER';
            const summary = g.canManage ? summaries.get(g.id) : undefined;
            const action = preparing
              ? state === 'data'
                ? { label: '添加数据', icon: 'database', path: `${detailPath}?section=datasets` } as const
                : isCaliber
                  ? { label: '继续完成口径', icon: 'terms', path: `${modelingPath(g.id)}?asset=calibers` } as const
                  : { label: '进入建模', icon: 'model', path: modelingPath(g.id) } as const
              : { label: '开始提问', icon: 'chat', path: `/chat?groups=${encodeURIComponent(g.id)}` } as const;
            const owner = g.ownerUsername || '已移除用户';
            const created = g.createdAt ? new Date(g.createdAt) : null;
            const createdTitle = created ? `创建于 ${created.toLocaleDateString('zh-CN')}` : '创建时间未知';
            return <article key={g.id} className={`kw-card kb-card${g.deletionPending ? ' kb-deleting' : ''}`}
              data-mode={isCaliber ? 'caliber' : 'normal'} tabIndex={g.deletionPending ? -1 : 0} aria-label={`查看${g.name}`}
            onClick={() => openCard(g)}
            onKeyDown={e => { if (!g.deletionPending && e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); openCard(g); } }}>
            <div className="kb-card-header">
              <div className="overview-icon kb-symbol"><Icon name={isCaliber ? 'terms' : 'model'} /></div>
              <div className="kb-card-heading">
                <h2 className="kb-card-title" title={g.name}>{g.name}</h2>
                <div className="kb-card-state">
                  <span className={`overview-status${state === 'published' ? ' is-published' : ''}`}>
                    {STATUS_LABELS[state]}{state === 'published' ? ` v${g.publishedVersion}` : ''}
                  </span>
                  {summary?.draft?.assistantRunning ? (
                    <span className="kb-draft-badge is-running">助手建模中</span>
                  ) : summary?.confirmations ? (
                    <span className="kb-draft-badge is-warn">待确认 {summary.confirmations} 项</span>
                  ) : summary?.draft?.changes ? (
                    <span className="kb-draft-badge">{summary.draft.changes} 处草稿</span>
                  ) : null}
                  <span className="kb-mode-tag" data-mode={isCaliber ? 'caliber' : 'normal'}
                    title={isCaliber ? '按业务文档核查验证后的口径清单精准取数' : '按语义模型、关系与业务规则自由分析'}>
                    {isCaliber ? '口径问数' : '普通问数'}
                  </span>
                  <span className="kb-permission">{g.canManage ? '可管理' : '仅可使用'}</span>
                  {admin && g.example && <span className="kb-mode-tag">示例库</span>}
                </div>
              </div>
              <div className="kb-card-controls">
                <WorkspaceMenu label={`${g.name}的更多操作`} items={g.canManage ? [
                { label: '查看详情', icon: 'book', disabled: g.deletionPending, onClick: () => openCard(g) },
                { label: '编辑名称和说明', icon: 'edit', disabled: busy || g.deletionPending, onClick: () => openEdit(g) },
                { label: '成员与权限', icon: 'user', disabled: g.deletionPending, onClick: () => setMemberGroup(g) },
                { label: g.deletionPending ? '重试删除' : '删除分析主题', icon: 'trash', danger: true, disabled: busy, onClick: () => void handleDelete(g.id) },
                ] : [{ label: '查看详情', icon: 'book', disabled: g.deletionPending, onClick: () => openCard(g) }]} />
              </div>
            </div>
            <div className="kb-card-description">
              {g.description?.trim() ? <p title={g.description}>{g.description}</p> : <p className="kb-no-description">暂无说明</p>}
            </div>
            <div className="kb-card-info">
              <span>{g.datasetCount} 个数据集</span>
              <span className="kb-meta-part"><i aria-hidden="true">·</i><span className="kb-card-owner" title={owner}>{owner}</span></span>
              <span className="kb-meta-part" title={createdTitle}>
                <i aria-hidden="true">·</i>
                {created && g.createdAt ? <time dateTime={g.createdAt}>{shortDate.format(created)}</time> : createdTitle}
              </span>
              <span className="kb-meta-part" title="所有用户累计问数次数（含追问）">
                <i aria-hidden="true">·</i>
                <Icon name="chat" size="sm" />
                <span>对话 {chatCountFormat.format(g.chatCount ?? 0)} 次</span>
              </span>
            </div>
            {g.deletionPending && <p className="kb-delete-status" role="status">删除待完成，后台正在重试清理。</p>}
            <div className="kb-card-footer">
              {g.deletionPending ? g.canManage && (
                <button type="button" className="kb-view-data" disabled={busy} onClick={e => handleDelete(g.id, e)}>重试删除</button>
              ) : <>
                <button type="button" className="kb-view-data" onClick={e => { e.stopPropagation(); openCard(g, 'datasets'); }}>
                  查看数据集<Icon name="chevron" size="sm" />
                </button>
                <button type="button" className="kb-ask"
                  aria-label={preparing ? `${action.label}：${g.name}` : `基于${g.name}提问`}
                  disabled={!preparing && !g.canQuery}
                  title={!preparing && !g.canQuery ? '当前分析主题暂不可提问' : undefined}
                  onClick={e => { e.stopPropagation(); navigate(action.path); }}>
                  <Icon name={action.icon} size="sm" />{action.label}
                </button>
              </>}
            </div>
          </article>;
          })}
          {showCreateCard && <button type="button" className="kw-card kb-card kb-create-card"
            aria-labelledby="kb-create-card-label" aria-describedby="kb-create-card-hint" onClick={openCreate} disabled={busy}>
            <span className="kb-create-card-icon"><Icon name="plus" /></span>
            <strong id="kb-create-card-label">创建分析主题</strong>
            <small id="kb-create-card-hint">上传 Excel / CSV，或连接数据库</small>
          </button>}
        </div>
        {!loading && !error && !total && !showCreateCard && (
          <div className="kw-empty kb-empty">
            {hasFilters ? <>
              <strong>没有匹配的分析主题</strong>
              <p>换个关键词，或清除筛选条件。</p>
              <button type="button" className="da-btn" onClick={clearFilters}>清除筛选</button>
            </> : <EmptyIllustration variant="table" caption="还没有分析主题，点击「创建分析主题」开始" />}
          </div>
        )}
        {!loading && pages > 1 && <div className="kw-pagination"><span>每页 {PAGE_SIZE} 个</span><span className="kw-spacer" />
          <button type="button" className="da-btn da-btn-sm" disabled={currentPage === 0} onClick={() => setPage(currentPage - 1)}>上一页</button>
          <span>{currentPage + 1} / {pages}</span>
          <button type="button" className="da-btn da-btn-sm" disabled={currentPage + 1 >= pages} onClick={() => setPage(currentPage + 1)}>下一页</button>
        </div>}
      </div></div>

      {formOpen && (
        <div className="da-modal-overlay" onClick={() => { if (!busy) setFormOpen(false); }}>
          <div className={`da-modal-shell kb-form-modal${editGroup ? '' : ' is-create'}`} role="dialog" aria-modal="true" aria-labelledby="kb-modal-title"
            style={{ width: editGroup ? 'min(520px, 92vw)' : 'min(760px, 94vw)' }} onClick={e => e.stopPropagation()}>
            <div className="da-modal-head">
              <div className="kb-modal-heading">
                <div id="kb-modal-title" className="da-modal-title">{editGroup ? '编辑分析主题' : '创建分析主题'}</div>
                {!editGroup && <p className="kb-modal-subtitle">根据你的数据形态选择问数方式</p>}
              </div>
              <button type="button" className="kb-modal-close" aria-label="关闭弹窗" disabled={busy} onClick={() => setFormOpen(false)}>
                <Icon name="close" size="sm" />
              </button>
            </div>
            <div className="da-modal-body">
              {formError && <div id="create-kb-error" role="alert" className="kb-form-error">{formError}</div>}
              <div className="da-form-grid">
                <label className="da-label" htmlFor="create-kb-name">分析主题名称 *</label>
                <div>
                  <input
                    ref={nameInputRef}
                    id="create-kb-name"
                    className={`da-input${nameError ? ' kb-input-invalid' : ''}`}
                    autoFocus
                    value={name}
                    disabled={busy}
                    aria-invalid={!!nameError}
                    aria-describedby={nameError ? 'create-kb-name-error' : undefined}
                    onChange={e => { setName(e.target.value); setNameError(null); setFormError(null); }}
                    placeholder="请输入分析主题名称"
                  />
                  {nameError ? (
                    <div id="create-kb-name-error" role="alert" className="kb-field-error">{nameError}</div>
                  ) : (
                    <div className="da-small" style={{ marginTop: 4 }}>
                      只能包含中文、字母、数字、连接线-或下划线_，长度 1-100 字符
                    </div>
                  )}
                </div>
                <label className="da-label" htmlFor="create-kb-description">描述</label>
                <div>
                  <textarea
                    id="create-kb-description"
                    className="da-input"
                    disabled={busy}
                    style={{ minHeight: 72, resize: 'vertical' }}
                    value={description}
                    onChange={e => { setDescription(e.target.value); setFormError(null); }}
                    placeholder="简述分析主题涵盖的业务域与适用场景（可选）"
                  />
                  <div className="da-small" style={{ marginTop: 4 }}>
                    限制 1000 个字符
                  </div>
                </div>
                {!editGroup && <>
                  <span className="da-label" id="create-kb-mode">问数方式 *</span>
                  <div className="kb-mode-section">
                    <div className="kb-mode-warning">
                      <span className="kb-mode-warning-dot" aria-hidden="true" />
                      <span><strong>重要：</strong>问数方式决定后续建模与取数边界，<strong>创建后不可更改</strong>。明细多表选「普通问数」，预汇总/月报结果表选「口径问数」。</span>
                    </div>
                    <div role="radiogroup" aria-labelledby="create-kb-mode" className="kb-mode-choices">
                      {MODE_CHOICES.map(choice => {
                        const selected = mode === choice.mode;
                        return <label key={choice.mode} data-mode={choice.mode === 'CALIBER' ? 'caliber' : 'normal'}
                          className={`kb-mode-choice${selected ? ' is-selected' : ''}`}>
                          <input className="kb-mode-radio-sr" type="radio" name="kb-mode" value={choice.mode} checked={selected}
                            disabled={busy} onChange={() => { setMode(choice.mode); setFormError(null); }} />
                          <div className="kb-mode-choice-body">
                            <div className="kb-mode-choice-head">
                              <span className="kb-mode-choice-title">
                                <Icon name={choice.mode === 'CALIBER' ? 'terms' : 'model'} size="sm" />
                                <strong>{choice.title}</strong>
                              </span>
                              <span className="kb-mode-choice-badge">{choice.badge}</span>
                              <span className="kb-mode-check" aria-hidden="true">{selected && <Icon name="check" size="sm" />}</span>
                            </div>
                            <div className="kb-mode-flow">{choice.flow}</div>
                            <p>{choice.summary}</p>
                            <dl className="kb-mode-specs">
                              {choice.specs.map(([label, detail]) => (
                                <div key={label}><dt>{label}</dt><dd>{detail}</dd></div>
                              ))}
                            </dl>
                          </div>
                        </label>;
                      })}
                    </div>
                  </div>
                </>}
              </div>
            </div>
            <div className="da-modal-foot">
              {!editGroup && <span className="kb-modal-mode-echo">
                将以 <strong data-mode={mode === 'CALIBER' ? 'caliber' : 'normal'}>{mode === 'CALIBER' ? '口径问数' : '普通问数'}</strong> 模式创建
              </span>}
              <button className="da-btn" onClick={() => setFormOpen(false)} disabled={busy}>
                取消
              </button>
              <button className={`da-btn da-btn-primary${!editGroup && mode === 'CALIBER' ? ' kb-btn-caliber' : ''}`}
                data-tour="kb-create" onClick={handleSave} disabled={busy}>
                {busy ? '保存中…' : editGroup ? '保存' : mode === 'CALIBER' ? '创建口径问数分析主题' : '创建普通问数分析主题'}
              </button>
            </div>
          </div>
        </div>
      )}
      {memberGroup && <KnowledgeBaseMembersModal groupId={memberGroup.id} name={memberGroup.name} onClose={() => setMemberGroup(null)} onChanged={() => void refresh()} />}
    </div>
  );
}
