import React, { useEffect, useMemo, useRef, useState } from 'react';
import Brand, { BrandMark } from './Brand';
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { ACTIVE_AGENT_ID } from '../api/activeAgent';
import { apiFetch, getToken, isAdmin } from '../api/auth';
import { InboxEntry, batchDeleteSessions, inboxPage } from '../api/sessions';
import { navKey, reportError, useHistoryState } from './SessionState';
import { Confirm, SessionActions } from './SessionActions';
import { toast } from './Toast';
import { maxBatchSize, selectLoaded, updateHistory, mergeHistory } from '../utils/sessionHistory';
import { createPortal } from 'react-dom';
import { setHelpOpen } from '../api/onboarding';
import Icon, { IconName } from './Icon';
import { OnboardingSidebarEntry } from './Onboarding';

interface UtilityItem {
  label: string;
  path: string;
  icon: IconName;
}

/** Primary nav (新建对话 and 更多 are rendered separately). */
const NAV_ITEMS: UtilityItem[] = [
  { label: '分析主题', path: '/configure/datasets', icon: 'book' },
  { label: '分析主题建仪表盘', path: '/dashboards', icon: 'chart' },
  { label: '数据集建仪表盘', path: '/dataease-dashboards', icon: 'database' },
  { label: '例行任务', path: '/configure/scheduled-tasks', icon: 'calendar' },
];

function decodeJwt(token: string): Record<string, unknown> {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    return JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(payload), c => c.charCodeAt(0))));
  } catch { return {}; }
}

function getUsername(): string {
  const token = getToken();
  if (!token) return '';
  const p = decodeJwt(token);
  return (p.username as string) || (p.sub as string) || '';
}

function startOfDay(d: Date): number {
  const x = new Date(d);
  x.setHours(0, 0, 0, 0);
  return x.getTime();
}

type Bucket = 'pinned' | 'today' | 'yesterday' | 'week' | 'earlier';

function bucketOf(ms: number): Bucket {
  const today = startOfDay(new Date());
  const yesterday = today - 86_400_000;
  if (ms >= today) return 'today';
  if (ms >= yesterday) return 'yesterday';
  return ms >= today - 6 * 86_400_000 ? 'week' : 'earlier';
}

const BUCKET_LABEL: Record<Bucket, string> = {
  pinned: '置顶', week: '近 7 天', today: '今天',
  yesterday: '昨天',
  earlier: '更早',
};

export interface SessionsSidebarProps {
  refreshKey: number;
  /** Icon-only rail; the modeling workbench starts collapsed to give the work area the width. */
  collapsed?: boolean;
  onNewChat: () => void;
}

export default function SessionsSidebar({ refreshKey, collapsed = false, onNewChat }: SessionsSidebarProps) {
  const navigate = useNavigate();
  const location = useLocation();
  const navigationItems = NAV_ITEMS;
  const moreActive = ['/more', '/more/mobilework', '/more/deployment', '/workspace', '/admin/models', '/admin/public-knowledge-bases', '/admin/conversation-history', '/admin/administrators'].includes(location.pathname)
    || location.pathname.startsWith('/admin/bi-sync');
  const isNavigationActive = (path: string) => location.pathname.startsWith(path)
    || (path === '/configure/datasets' && location.pathname === '/configure/datasources');
  const [searchParams] = useSearchParams();
  const activeKey = searchParams.get('session');
  const newChatActive = location.pathname === '/chat' && !activeKey;

  const [entries, setEntries] = useState<InboxEntry[]>([]);
  const [err, setErr] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [retryNonce, setRetryNonce] = useState(0);
  const { batch, setBatch, register, meta, changes } = useHistoryState();
  const [confirm, setConfirm] = useState(false);
  const [batchQuery, setBatchQuery] = useState('');
  const search = useRef<HTMLInputElement>(null);
  const [historyQuery, setHistoryQuery] = useState('');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [batchDeleting, setBatchDeleting] = useState(false);
  const attempts = useRef(0);
  const query = batch ? batchQuery : historyQuery;
  useEffect(() => {
    setSelected(new Set(batch?.selected ? [batch.key] : []));
    setBatchQuery('');
    if (batch) search.current?.focus();
  }, [batch]);
  useEffect(() => {
    const shortcut = (e: KeyboardEvent) => {
      if (e.defaultPrevented || document.querySelector('dialog[open]')) return;
      if (e.key === 'Escape' && batch && !batchDeleting) setBatch(null);
    };
    window.addEventListener('keydown', shortcut);
    return () => window.removeEventListener('keydown', shortcut);
  }, [batch, batchDeleting, setBatch]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [loadingMore, setLoadingMore] = useState(false);
  const generation = useRef(0);
  const moreRequest = useRef<AbortController | null>(null);
  const [pageError, setPageError] = useState<string | null>(null);

  const loadedQuery = useRef<string | null>(null);
  const expanded = useRef(false);
  const mutation = useRef(0);
  useEffect(() => {
    changes.current = (key, row) => {
      mutation.current++;
      setEntries(old => updateHistory(old, key, row, query));
    };
    return () => { changes.current = null; };
  }, [changes, query]);

  async function loadMore() {
    if (!nextCursor || loading || moreRequest.current) return;
    const version = generation.current;
    const revision = mutation.current;
    const controller = new AbortController();
    moreRequest.current = controller;
    setLoadingMore(true); setPageError(null);
    try {
      const page = await inboxPage(ACTIVE_AGENT_ID, { limit: 20, cursor: nextCursor, q: query, signal: controller.signal });
      if (generation.current !== version || revision !== mutation.current) return;
      expanded.current = true;
      register(page.items.map(e => [navKey(e), e]), false);
      setEntries(old => {
        const seen = new Set(old.map(e => e.sessionKey));
        return [...old, ...page.items.filter(e => !seen.has(e.sessionKey))];
      });
      setNextCursor(page.nextCursor);
    } catch (e) {
      if (!controller.signal.aborted) setPageError('加载更多失败，请重试');
    } finally {
      if (moreRequest.current === controller) { moreRequest.current = null; setLoadingMore(false); }
    }
  }

  useEffect(() => {
    let cancelled = false;
    generation.current += 1;
    moreRequest.current?.abort(); moreRequest.current = null;
    const background = loadedQuery.current === query;
    if (!background) {
      loadedQuery.current = null;
      expanded.current = false;
      setNextCursor(null);
    }
    setLoadingMore(false); setPageError(null);
    const controller = new AbortController();
    setErr(null);
    setLoading(!background);
    const timer = window.setTimeout(() => {
      const revision = mutation.current;
      inboxPage(ACTIVE_AGENT_ID, { limit: 20, q: query, signal: controller.signal })
        .then(page => {
          if (cancelled) return;
          if (revision !== mutation.current) {
            setRetryNonce(n => n + 1);
            return;
          }
          const rows = [...(page.pinnedItems ?? []), ...page.items];
          const preserve = background && expanded.current;
          loadedQuery.current = query;
          setEntries(old => preserve ? mergeHistory(old, rows) : rows);
          register(rows.map(e => [navKey(e), e]));
          if (!preserve) setNextCursor(page.nextCursor);
        })
        .catch(e => {
          if (cancelled || background) return;
          setErr(e instanceof Error ? e.message : '加载失败');
          // The backend may still be booting right after a restart: retry once.
          if (attempts.current < 1) {
            attempts.current += 1;
            window.setTimeout(() => { if (!cancelled) setRetryNonce(n => n + 1); }, 1500);
          }
        })
        .finally(() => { if (!cancelled) setLoading(false); });
    }, query ? 300 : 0);
    return () => { clearTimeout(timer); cancelled = true; controller.abort(); moreRequest.current?.abort(); };
  }, [refreshKey, retryNonce, query, register]);

  const nonPinned = entries.filter(e => !e.pinned);
  const grouped = useMemo(() => {
    const map: Record<Bucket, InboxEntry[]> = { pinned: [], today: [], yesterday: [], week: [], earlier: [] };
    for (const e of entries) map[e.pinned ? 'pinned' : bucketOf(e.lastActivityMs)].push(e);
    return map;
  }, [entries]);

  function handleNewChat() {
    setBatch(null);
    onNewChat();
    navigate('/chat');
  }
  function toggle(key: string) {
    const next = new Set(selected);
    if (!next.delete(key)) {
      if (next.size >= maxBatchSize) return toast('每次最多选择 100 个会话');
      next.add(key);
    }
    setSelected(next);
  }
  async function removeBatch() {
    const keys = new Map(entries.map(e => [navKey(e), e.sessionKey]));
    const chosen = [...selected].map(k => keys.get(k) ?? k);
    setBatchDeleting(true);
    try {
      const res = await batchDeleteSessions(ACTIVE_AGENT_ID, chosen);
      mutation.current++;
      const deleted = new Set(res.deleted);
      if (activeKey && deleted.has(keys.get(activeKey) ?? activeKey)) navigate('/chat', {replace:true});
      setEntries(old => old.filter(e => !deleted.has(e.sessionKey) && !deleted.has(navKey(e))));
      setSelected(new Set([...selected].filter(k => !deleted.has(keys.get(k) ?? k))));
      if (res.failed.length) toast(`已删除 ${deleted.size} 项，${res.failed.length} 项失败。${[...new Set(res.failed.map(x => x.reason))].join('、')}`, 'error');
      else { toast(`已删除 ${deleted.size} 个会话`, 'success'); setBatch(null); }
    } catch (e) { reportError(e); }
    finally { setBatchDeleting(false); }
  }
  const pinnedCount = [...selected].filter(k => meta[k]?.pinned).length;
  const historyList = <section className="rail-history" aria-label="历史会话">
    <div className="rail-history-search"><Icon name="search" size="sm" />
      <input ref={search} type="search" disabled={batchDeleting} placeholder="搜索会话…" aria-label="搜索会话" value={query}
        onChange={e => { if (batch) { setSelected(new Set()); setBatchQuery(e.target.value); } else setHistoryQuery(e.target.value); }} />
    </div>
    {batch && <label className="rail-select-all" title="防误删保护：置顶会话需逐条勾选，新加载的会话不会自动勾选"><input type="checkbox" disabled={loading || batchDeleting || !nonPinned.length}
      checked={!!nonPinned.length && nonPinned.every(e => selected.has(navKey(e)))}
      ref={el => { if (el) el.indeterminate = !el.checked && nonPinned.some(e => selected.has(navKey(e))); }}
      onChange={e => {
        const { next, limited } = selectLoaded(selected, nonPinned.map(navKey), e.target.checked);
        if (limited) toast('每次最多选择 100 条，已保留先前选中的会话');
        setSelected(next);
      }} />全选已加载的未置顶会话</label>}
    <div className="rail-history-scroll" key={query} onScroll={e => {
      const el = e.currentTarget;
      if (!pageError && el.scrollHeight - el.scrollTop - el.clientHeight < 120) void loadMore();
    }}>
      {err ? <button className="da-btn" onClick={() => setRetryNonce(n => n + 1)}>加载失败，重试</button>
        : loading ? <div style={S.muted}>加载中…</div> : !entries.length ? <div style={S.muted}>{query ? '没有匹配的会话' : '暂无历史会话'}</div>
        : (Object.keys(grouped) as Bucket[]).map(b => !!grouped[b].length && <div key={b} className="rail-history-group">
          <div className="rail-history-day">{BUCKET_LABEL[b]}</div>
          {grouped[b].map(e => {
            const id = navKey(e);
            const title = meta[id]?.title || e.title || e.label || '新对话';
            if (batch) return <label key={id} className="history-check" title={title}>
              <input type="checkbox" checked={selected.has(id)} disabled={batchDeleting} onChange={() => toggle(id)} />
              <span className="rail-session-title">{title}</span>{e.pinned && <small>置顶</small>}</label>;
            return <div className={`rail-session${id === activeKey ? ' is-active' : ''}`} key={id} title={`${title} · ${new Date(e.lastActivityMs).toLocaleString()}`}>
              <SessionActions id={id} title={title} pinned={e.pinned} active={id === activeKey}
                open={() => navigate('/chat?session=' + encodeURIComponent(id))} />
            </div>;
          })}
        </div>)}
      {nextCursor && <button className="da-btn da-btn-ghost da-btn-sm" disabled={loadingMore} onClick={() => void loadMore()}>
        {loadingMore ? '加载中…' : pageError ?? '加载更多'}</button>}
    </div>
  </section>;

  if (collapsed) {
    const rail = (label: string, icon: IconName, active: boolean, onClick: () => void) =>
      <button key={label} type="button" aria-label={label} aria-current={active ? 'page' : undefined} onClick={onClick}
        className={`da-navitem rail-icon-button${active ? ' da-navitem-active' : ''}`} style={S.railItem}>
        <Icon name={icon} size="lg" variant={active ? 'solid' : 'outline'} />
        <span className="rail-icon-label" aria-hidden="true">{label}</span>
      </button>;
    return (
      <div id="app-sidebar-content" className="rail-collapsed-wrap">
        {batch && createPortal(<>
          <div className="history-overlay" onClick={() => !batchDeleting && setBatch(null)} />
          <aside className="history-drawer" role="dialog" aria-modal="true" aria-label="批量管理">
            <header><span>批量管理会话 <small>{loading ? "…" : entries.length}</small></span><button disabled={batchDeleting} aria-label="关闭批量管理" className="history-action" onClick={() => setBatch(null)}><Icon name="close"/></button></header>
            {historyList}
            <footer><span aria-live="polite">已选 {selected.size} 项</span>
              <button className="da-btn" disabled={batchDeleting} onClick={() => setBatch(null)}>取消</button>
              <button className="rail-batch-delete" disabled={!selected.size || batchDeleting || loading || !!err} onClick={() => setConfirm(true)}>{batchDeleting ? '删除中…' : '删除'}</button>
            </footer>
            {confirm && <Confirm title={`批量删除 ${selected.size} 个会话？`} danger action={`删除 ${selected.size} 项`}
              text={`删除后不可恢复。${pinnedCount ? '其中包含 ' + pinnedCount + ' 个置顶会话。' : ''}已收藏的常用查询会保留。`}
              close={() => setConfirm(false)} confirm={() => void removeBatch()} />}
          </aside></>, document.body)}
        <div className="rail-brand-mark"><BrandMark label="智能分析" /></div>
        <nav className="rail-icon-nav" aria-label="主导航">
          {rail('新建对话', 'compose', newChatActive, handleNewChat)}
          {navigationItems.map(item => rail(item.label, item.icon, isNavigationActive(item.path), () => navigate(item.path)))}
          {rail('更多', 'moreHorizontal', moreActive, () => navigate('/more'))}
        </nav>
        <div className="rail-collapsed-footer">
          <UserMenu username={getUsername()} compact />
        </div>
      </div>
    );
  }

  return (
    <div id="app-sidebar-content" className="app-rail">
      <div className="rail-brand"><Brand /></div>
      <nav className="rail-nav" aria-label="主导航">
        <button type="button" onClick={handleNewChat} className="rail-nav-item rail-new-chat"
          aria-current={newChatActive ? 'page' : undefined}><span>新建对话</span><Icon name="compose" /></button>
        {navigationItems.map(item => {
          const active = isNavigationActive(item.path);
          return <button key={item.path} onClick={() => navigate(item.path)} aria-current={active ? 'page' : undefined}
            className={`rail-nav-item${active ? ' is-active' : ''}`}><Icon name={item.icon} variant={active ? 'solid' : 'outline'} />{item.label}</button>;
        })}
        <button className={`rail-nav-item${moreActive ? ' is-active' : ''}`}
          aria-current={moreActive ? 'page' : undefined} onClick={() => navigate('/more')}><Icon name="moreHorizontal" variant={moreActive ? 'solid' : 'outline'} />更多</button>
      </nav>

      {historyList}
      <OnboardingSidebarEntry />
      <div className="rail-footer">
        <UserMenu username={getUsername()} />
      </div>
    </div>
  );
}

function UserMenu({ username, compact = false }: { username: string; compact?: boolean }) {
  const [profile, setProfile] = useState<{ displayName?: string; company?: string; department?: string } | null>(null);
  useEffect(() => { const controller = new AbortController(); void apiFetch('/api/auth/profile', { signal: controller.signal, headers: { Authorization: `Bearer ${getToken()}` } })
    .then(r => r.ok ? r.json() : null).then(p => { if (!controller.signal.aborted) setProfile(p); }).catch(() => {});
    return () => controller.abort(); }, [username]);
  const location = useLocation();
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    const outside = (event: PointerEvent) => { if (!ref.current?.contains(event.target as Node)) setOpen(false); };
    const escape = (event: KeyboardEvent) => { if (event.key === 'Escape') { setOpen(false); trigger.current?.focus(); } };
    document.addEventListener('pointerdown', outside); document.addEventListener('keydown', escape);
    return () => { document.removeEventListener('pointerdown', outside); document.removeEventListener('keydown', escape); };
  }, [open]);
  useEffect(() => { setOpen(false); }, [location.pathname]);
  const displayName = profile?.displayName?.trim() || username || '用户';
  const showHandle = !!username && displayName !== username;
  const orgText = [profile?.company?.trim(), profile?.department?.trim()].filter(Boolean).join(' · ');
  return <div ref={ref} className={`rail-account${compact ? ' is-compact' : ''}`}>
    <button ref={trigger} type="button" className="rail-account-button" onClick={() => setOpen(value => !value)}
      aria-label="查看当前用户" title={compact ? displayName : undefined} aria-expanded={open}>
      <span className="rail-avatar">{displayName.charAt(0).toUpperCase() || '用'}</span>
      {!compact && <span className="rail-account-copy"><span>{displayName}</span><small>{profile?.company || (isAdmin() ? '全局管理员' : '普通用户')}</small></span>}
    </button>
    {open && <div className="rail-account-popover" role="dialog" aria-label="当前账号信息">
      <div className="rail-account-head">
        <div className="rail-account-name">
          <span>{displayName}</span>
          {showHandle && <small>@{username}</small>}
        </div>
        {orgText && <div className="rail-account-org">{orgText}</div>}
        <span className="rail-account-role">{isAdmin() ? '全局管理员' : '普通用户'}</span>
      </div>
      <div className="rail-account-actions">
        <button type="button" className="rail-account-action" onClick={() => { setOpen(false); setHelpOpen(true); }}>
          <Icon name="book" size="sm" />帮助与引导
        </button>
      </div>
    </div>}
  </div>;
}

// The expanded rail uses AppShell.css; update its rail-* classes for visual changes.
const S: Record<string, React.CSSProperties> = {
  root: {
    width: 280, flexShrink: 0,
    background: 'var(--da-sidebar-bg)', borderRight: '1px solid var(--da-border)',
    display: 'flex', flexDirection: 'column', minHeight: 0,
  },
  railItem: { width: 40, height: 40, padding: 0, justifyContent: 'center', fontSize: 16 },
  brand: {
    display: 'flex', alignItems: 'center', gap: 12,
    height: 'var(--da-shell-header-height)', boxSizing: 'border-box',
    padding: '0 16px', flexShrink: 0,
  },
  brandName: { fontSize: 16, fontWeight: 700, color: 'var(--da-text)', letterSpacing: '-0.01em' },
  brandTag: { fontSize: 12, color: 'var(--da-text-3)', marginTop: 1 },
  moreMenu: {
    position: 'fixed', width: 180, zIndex: 1100,
    background: 'var(--da-surface)', border: '1px solid var(--da-border)',
    borderRadius: 'var(--da-radius-lg)', boxShadow: 'var(--da-shadow-pop)',
    padding: 6, display: 'flex', flexDirection: 'column', gap: 2,
  },
  scroll: { flex: 1, overflowY: 'auto', padding: '12px 10px 18px' },
  listHeader: {
    display: 'flex', alignItems: 'center', gap: 6,
    padding: '4px 6px 8px',
  },
  listHeaderTitle: {
    flex: 1, fontSize: '0.78rem', fontWeight: 600, color: 'var(--da-text-3)',
  },
  muted: { padding: '8px 12px', fontSize: '0.9rem', color: 'var(--da-text-muted)' },
  error: { padding: '8px 12px', fontSize: '0.9rem', color: 'var(--da-danger)' },
  group: { marginBottom: 18 },
  groupLabel: {
    fontSize: '0.72rem', fontWeight: 500,
    color: 'var(--da-text-3)', textTransform: 'uppercase', padding: '8px 12px 6px',
  },
  rowMain: { flex: 1, minWidth: 0 },
  rowTitle: {
    fontSize: '0.88rem', fontWeight: 400, color: 'var(--da-text)',
    overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
  },
  rowMeta: {
    display: 'flex', alignItems: 'center', gap: 4,
    fontSize: '0.75rem', color: 'var(--da-text-muted)', flexShrink: 0,
  },
  footer: {
    padding: '12px 14px', flexShrink: 0, display: 'flex', alignItems: 'center', gap: 8,
  },
};
