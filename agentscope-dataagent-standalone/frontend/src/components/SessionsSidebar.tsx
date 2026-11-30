import React, { useEffect, useMemo, useRef, useState } from 'react';
import Brand, { BrandMark } from './Brand';
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { ACTIVE_AGENT_ID } from '../api/activeAgent';
import { apiFetch, clearToken, getEntryOptions, getToken, isAdmin } from '../api/auth';
import { InboxEntry, deleteSession, inboxPage } from '../api/sessions';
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
  { label: '知识库', path: '/configure/datasets', icon: 'book' },
  { label: '仪表盘', path: '/dashboards', icon: 'chart' },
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

type Bucket = 'today' | 'yesterday' | 'earlier';

function bucketOf(ms: number): Bucket {
  const today = startOfDay(new Date());
  const yesterday = today - 86_400_000;
  if (ms >= today) return 'today';
  if (ms >= yesterday) return 'yesterday';
  return 'earlier';
}

const BUCKET_LABEL: Record<Bucket, string> = {
  today: '今天',
  yesterday: '昨天',
  earlier: '更早',
};

function relTime(ms: number): string {
  const diff = Date.now() - ms;
  if (diff < 60_000) return '刚刚';
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`;
  return `${Math.floor(diff / 86_400_000)} 天前`;
}

function compactTime(ms: number): string {
  const diff = Date.now() - ms;
  if (diff < 60_000) return '刚刚';
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}分前`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)}时前`;
  const d = new Date(ms);
  return `${d.getMonth() + 1}/${d.getDate()}`;
}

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
  const moreActive = ['/more', '/workspace', '/admin/models', '/admin/public-knowledge-bases', '/admin/conversation-history', '/admin/administrators'].includes(location.pathname)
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
  const [batchMode, setBatchMode] = useState(false);
  const [historySearchOpen, setHistorySearchOpen] = useState(false);
  const [historyQuery, setHistoryQuery] = useState('');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [batchDeleting, setBatchDeleting] = useState(false);
  const attempts = useRef(0);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [loadingMore, setLoadingMore] = useState(false);
  const generation = useRef(0);
  const moreRequest = useRef<AbortController | null>(null);
  const [pageError, setPageError] = useState<string | null>(null);

  async function loadMore() {
    if (!nextCursor || loading || moreRequest.current) return;
    const version = generation.current;
    const controller = new AbortController();
    moreRequest.current = controller;
    setLoadingMore(true); setPageError(null);
    try {
      const page = await inboxPage(ACTIVE_AGENT_ID, { limit: 20, cursor: nextCursor, signal: controller.signal });
      if (generation.current !== version) return;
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
    setLoadingMore(false); setNextCursor(null); setPageError(null);
    const controller = new AbortController();
    setErr(null);
    setLoading(true);
    inboxPage(ACTIVE_AGENT_ID, { limit: 20, signal: controller.signal })
      .then(page => { if (!cancelled) { setEntries(page.items); setNextCursor(page.nextCursor); } })
      .catch(e => {
        if (cancelled) return;
        setErr(e instanceof Error ? e.message : '加载失败');
        // The backend may still be booting right after a restart: retry once.
        if (attempts.current < 1) {
          attempts.current += 1;
          window.setTimeout(() => { if (!cancelled) setRetryNonce(n => n + 1); }, 1500);
        }
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; controller.abort(); moreRequest.current?.abort(); };
  }, [refreshKey, retryNonce]);

  const filteredEntries = useMemo(() => {
    const q = historyQuery.trim().toLowerCase();
    if (!q) return entries;
    return entries.filter(e => `${e.title ?? ''} ${e.label ?? ''}`.toLowerCase().includes(q));
  }, [entries, historyQuery]);

  // Missing entries may be on a later page; do not fabricate a draft for an old URL.
  const grouped = useMemo(() => {
    const map: Record<Bucket, InboxEntry[]> = { today: [], yesterday: [], earlier: [] };

    for (const e of filteredEntries) map[bucketOf(e.lastActivityMs)].push(e);
    return map;
  }, [filteredEntries]);

  function handleNewChat() {
    onNewChat();
    navigate('/chat');
  }

  function entryNavKey(entry: InboxEntry): string {
    // Prefer the conversationId so the URL stays stable across turns; fall back to the storage
    // key for legacy entries that pre-date multi-session routing.
    return entry.conversationId ?? entry.sessionKey;
  }

  function openSession(entry: InboxEntry) {
    navigate(`/chat?session=${encodeURIComponent(entryNavKey(entry))}`);
  }

  async function handleDelete(entry: InboxEntry, ev: React.MouseEvent) {
    ev.stopPropagation();
    if (!confirm(`确定删除该对话？「${entry.title ?? entry.label ?? '新对话'}」`)) return;
    try {
      await deleteSession(ACTIVE_AGENT_ID, entryNavKey(entry));
      setEntries(prev => prev.filter(e => e.sessionKey !== entry.sessionKey));
      if (activeKey === entryNavKey(entry)) navigate('/chat');
    } catch (e: unknown) {
      alert(e instanceof Error ? e.message : '删除失败');
    }
  }

  function toggleBatchMode() {
    setBatchMode(m => {
      if (m) setSelected(new Set());
      return !m;
    });
  }

  function toggleSelect(key: string) {
    setSelected(prev => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key); else next.add(key);
      return next;
    });
  }

  function toggleSelectAll() {
    const allKeys = filteredEntries.map(e => entryNavKey(e));
    const allSelected = allKeys.length > 0 && allKeys.every(k => selected.has(k));
    setSelected(allSelected ? new Set() : new Set(allKeys));
  }

  async function handleBatchDelete() {
    if (selected.size === 0) return;
    if (!confirm(`确定删除选中的 ${selected.size} 个对话？`)) return;
    setBatchDeleting(true);
    try {
      const keys = Array.from(selected);
      const results = await Promise.allSettled(keys.map(k => deleteSession(ACTIVE_AGENT_ID, k)));
      const deleted = new Set(keys.filter((_, i) => results[i].status === 'fulfilled'));
      const failed = new Set(keys.filter(k => !deleted.has(k)));
      setEntries(prev => prev.filter(e => !deleted.has(entryNavKey(e))));
      if (activeKey && deleted.has(activeKey)) navigate('/chat');
      setSelected(failed);
      setBatchMode(failed.size > 0);
      if (failed.size) alert(`${failed.size} 个会话未删除，请先停止正在进行的回答后重试。`);
    } catch (e: unknown) {
      alert(e instanceof Error ? e.message : '批量删除失败');
    } finally {
      setBatchDeleting(false);
    }
  }

  if (collapsed) {
    const rail = (label: string, icon: IconName, active: boolean, onClick: () => void) =>
      <button key={label} type="button" aria-label={label} aria-current={active ? 'page' : undefined} onClick={onClick}
        className={`da-navitem rail-icon-button${active ? ' da-navitem-active' : ''}`} style={S.railItem}>
        <Icon name={icon} size="lg" variant={active ? 'solid' : 'outline'} />
        <span className="rail-icon-label" aria-hidden="true">{label}</span>
      </button>;
    return (
      <div id="app-sidebar-content" className="rail-collapsed-wrap">
        <div className="rail-brand-mark"><BrandMark label="红海 DataAgent" /></div>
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

      <section className="rail-history" aria-label="历史会话">
          <div className="rail-history-head">
            <span className="rail-history-label">{batchMode ? '选择会话' : '历史会话'}</span>
            {batchMode ? (
              <button type="button" className="rail-history-cancel" disabled={batchDeleting} onClick={toggleBatchMode}>取消</button>
            ) : entries.length > 0 && (
              <>
                <button
                  type="button"
                  onClick={() => setHistorySearchOpen(open => { if (open) setHistoryQuery(''); return !open; })}
                  className={`rail-history-more${historySearchOpen ? ' is-active' : ''}`}
                  title="筛选历史会话"
                  aria-label="筛选历史会话"
                  aria-expanded={historySearchOpen}
                >
                  <Icon name="search" size="sm" />
                </button>
                <button
                  type="button"
                  onClick={toggleBatchMode}
                  className="rail-history-more"
                  title="批量管理"
                  aria-label="批量管理历史会话"
                >
                  <Icon name="moreHorizontal" size="sm" />
                </button>
              </>
            )}
          </div>
        {historySearchOpen && !batchMode && (
          <div className="rail-history-search">
            <Icon name="search" size="sm" />
            <input
              type="text"
              autoFocus
              value={historyQuery}
              onChange={e => setHistoryQuery(e.target.value)}
              placeholder="筛选对话标题…"
              aria-label="筛选历史会话"
              onKeyDown={e => { if (e.key === 'Escape') { setHistoryQuery(''); setHistorySearchOpen(false); } }}
            />
            {historyQuery && (
              <button type="button" aria-label="清空筛选" onClick={() => setHistoryQuery('')}>
                <Icon name="close" size="sm" />
              </button>
            )}
          </div>
        )}
        {batchMode && <label className="rail-select-all">
          <input type="checkbox" disabled={batchDeleting || filteredEntries.length === 0}
            checked={filteredEntries.length > 0 && filteredEntries.every(e => selected.has(entryNavKey(e)))}
            ref={el => { if (el) el.indeterminate = filteredEntries.some(e => selected.has(entryNavKey(e))) && !filteredEntries.every(e => selected.has(entryNavKey(e))); }}
            onChange={toggleSelectAll} />
          <span>全选</span>
        </label>}
        <div className="rail-history-scroll" onScroll={e => {
          const el = e.currentTarget;
          if (!pageError && el.scrollHeight - el.scrollTop - el.clientHeight < 120) void loadMore();
        }}>
        {loading && <div style={S.muted}>加载中…</div>}
        {err && (
          <div style={S.error}>
            加载历史会话失败
            <button
              type="button"
              className="da-btn da-btn-ghost da-btn-sm"
              style={{ marginLeft: 8 }}
              onClick={() => setRetryNonce(n => n + 1)}
            >
              重试
            </button>
          </div>
        )}
        {!loading && !err && entries.length === 0 && (
          <div style={S.muted}>暂无会话。发送消息即可开始第一段对话。</div>
        )}
        {!loading && !err && entries.length > 0 && filteredEntries.length === 0 && (
          <div style={S.muted}>没有匹配的对话。</div>
        )}

        {(['today', 'yesterday', 'earlier'] as Bucket[]).map(b => {
          const list = grouped[b];
          if (list.length === 0) return null;
          return (
            <div key={b} className="rail-history-group">
              <div className="rail-history-day">{BUCKET_LABEL[b]}</div>
              {list.map(e => {
                const isActive = entryNavKey(e) === activeKey && location.pathname === '/chat';
                const isSelected = selected.has(entryNavKey(e));
                return (
                  <SessionRow
                    key={e.sessionKey}
                    entry={e}
                    active={isActive}
                    batchMode={batchMode}
                    selected={isSelected}
                    disabled={batchDeleting}
                    onOpen={() => openSession(e)}
                    onDelete={ev => handleDelete(e, ev)}
                    onToggleSelect={() => toggleSelect(entryNavKey(e))}
                  />
                );
              })}
            </div>
          );
        })}
        {nextCursor && <button className="da-btn da-btn-ghost da-btn-sm" disabled={loadingMore}
          onClick={() => void loadMore()}>{loadingMore ? '加载中…' : pageError ?? '加载更多'}</button>}
        </div>
        {batchMode && <div className="rail-batch-actions">
          <span aria-live="polite">已选 {selected.size} 项</span>
          <button type="button" className="rail-batch-delete" onClick={handleBatchDelete} disabled={selected.size === 0 || batchDeleting}>
            <Icon name="trash" size="sm" />{batchDeleting ? '删除中…' : '删除'}
          </button>
        </div>}
      </section>

      <OnboardingSidebarEntry />
      <div className="rail-footer">
        <UserMenu username={getUsername()} />
      </div>
    </div>
  );
}

interface RowProps {
  entry: InboxEntry;
  active: boolean;
  batchMode: boolean;
  selected: boolean;
  disabled: boolean;
  onOpen: () => void;
  onDelete: (e: React.MouseEvent) => void;
  onToggleSelect: () => void;
}

function SessionRow({ entry, active, batchMode, selected, disabled, onOpen, onDelete, onToggleSelect }: RowProps) {
  const title = entry.title ?? entry.label ?? '新对话';
  return <div className={`rail-session${active ? ' is-active' : ''}${selected && batchMode ? ' is-selected' : ''}${batchMode ? ' is-batch' : ''}`}>
    {batchMode && <input type="checkbox" aria-label={`选择对话：${title}`} checked={selected} disabled={disabled} onChange={onToggleSelect} />}
    <button className="rail-session-open" title={`${title} · ${relTime(entry.lastActivityMs)}`} aria-current={active ? 'page' : undefined}
      disabled={disabled} onClick={batchMode ? onToggleSelect : onOpen}>
      <span className="rail-session-title">{title}</span>
      <span className="rail-session-time" aria-hidden="true">{compactTime(entry.lastActivityMs)}</span>
    </button>
    {!batchMode && <button className="rail-session-delete" onClick={onDelete} aria-label={`删除对话：${title}`}><Icon name="trash" size="sm" /></button>}
  </div>;
}

function UserMenu({ username, compact = false }: { username: string; compact?: boolean }) {
  const [profile, setProfile] = useState<{ displayName?: string; company?: string; department?: string } | null>(null);
  useEffect(() => { const controller = new AbortController(); void apiFetch('/api/auth/profile', { signal: controller.signal, headers: { Authorization: `Bearer ${getToken()}` } })
    .then(r => r.ok ? r.json() : null).then(p => { if (!controller.signal.aborted) setProfile(p); }).catch(() => {});
    return () => controller.abort(); }, [username]);
  const location = useLocation();
  const navigate = useNavigate();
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
  const canLogout = getEntryOptions().passwordLoginEnabled;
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
        {canLogout && (
          <button type="button" className="rail-account-action is-danger" onClick={() => { setOpen(false); clearToken(); navigate('/login', { replace: true }); }}>
            <Icon name="close" size="sm" />退出登录
          </button>
        )}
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
