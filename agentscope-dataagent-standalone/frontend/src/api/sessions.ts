import { apiFetch, getToken } from './auth';
import type { ChatCompletion } from './chat';

function authHeaders(): Record<string, string> {
  const token = getToken();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

// ── Agent-scoped session inbox / turns (claw-style) ──────────────────

export interface InboxEntry {
  sessionKey: string;
  sessionId: string;
  agentId: string;
  /**
   * Conversation id used as the URL `?session=` and the body `sessionKey` for chat requests.
   * Null for legacy single-session entries; callers should fall back to `sessionKey` in that case
   * (which the backend will also accept on session-management endpoints).
   */
  conversationId: string | null;
  /** First user question of the conversation, used as the sidebar title. */
  title: string | null;
  label: string | null;
  lastActivityMs: number;
  lastMessage: string | null;
  unread: boolean;
  pinned: boolean;
  pinnedAtMs?: number;
  customTitled: boolean;
}

export interface InboxOptions {
  limit?: number;
  unreadOnly?: boolean;
  cursor?: string;
  q?: string;
  signal?: AbortSignal;
}

export interface TurnEntry extends ChatCompletion {
  knowledgeScope?: import('./chat').KnowledgeScope;
  id: string;
  parentId: string | null;
  role: 'USER' | 'ASSISTANT' | 'TOOL' | string;
  content: string | null;
  timestampMs: number;
  toolName: string | null;
  toolInput: string | null;
  toolResult: string | null;
  toolCallId?: string | null;
}

export interface ResetResult {
  sessionKey: string;
  reset: boolean;
}

export interface ReadStateResult {
  sessionKey: string;
  readAtMs: number;
  unread: boolean;
}

export interface InboxPage { pinnedItems?: InboxEntry[]; items: InboxEntry[]; nextCursor: string | null; hasMore: boolean }
export interface MessagePage { meta?: SessionMeta; items: TurnEntry[]; nextBefore: number | null; hasMore: boolean }

export async function inbox(agentId: string, opts: InboxOptions = {}): Promise<InboxEntry[]> {
  const page = await inboxPage(agentId, opts);
  return [...(page.pinnedItems ?? []), ...page.items];
}

export async function inboxPage(agentId: string, opts: InboxOptions = {}): Promise<InboxPage> {
  const params = new URLSearchParams();
  if (opts.limit != null) params.set('limit', String(opts.limit));
  if (opts.unreadOnly) params.set('unreadOnly', 'true');
  if (opts.q) params.set('q', opts.q);
  if (opts.cursor) params.set('cursor', opts.cursor);
  const qs = params.toString();
  const url = `/api/agents/${encodeURIComponent(agentId)}/sessions/inbox-page${qs ? `?${qs}` : ''}`;
  const res = await apiFetch(url, { headers: authHeaders(), signal: opts.signal });
  if (!res.ok) throw new Error('Failed to load inbox');
  return res.json();
}

export async function messagePage(agentId: string, sessionKey: string, before?: number, signal?: AbortSignal): Promise<MessagePage> {
  const query = new URLSearchParams({ limit: '50' });
  if (before != null) query.set('before', String(before));
  const res = await apiFetch(`/api/agents/${encodeURIComponent(agentId)}/sessions/${encodeURIComponent(sessionKey)}/messages?${query}`,
    { headers: authHeaders(), signal });
  if (!res.ok) throw new Error('加载历史消息失败');
  return res.json();
}

export async function turns(agentId: string, sessionKey: string): Promise<TurnEntry[]> {
  const res = await apiFetch(
    `/api/agents/${encodeURIComponent(agentId)}/sessions/${encodeURIComponent(sessionKey)}`,
    { headers: authHeaders() },
  );
  if (!res.ok) throw new Error('Failed to fetch session turns');
  return res.json();
}

export async function resetSession(agentId: string, sessionKey: string): Promise<ResetResult> {
  const res = await apiFetch(
    `/api/agents/${encodeURIComponent(agentId)}/sessions/${encodeURIComponent(sessionKey)}/reset`,
    { method: 'POST', headers: authHeaders() },
  );
  if (!res.ok) throw new Error('Failed to reset session');
  return res.json();
}

export async function markRead(agentId: string, sessionKey: string): Promise<ReadStateResult> {
  const res = await apiFetch(
    `/api/agents/${encodeURIComponent(agentId)}/sessions/${encodeURIComponent(sessionKey)}/read`,
    { method: 'PATCH', headers: authHeaders() },
  );
  if (!res.ok) throw new Error('Failed to mark session as read');
  return res.json();
}

export async function deleteSession(agentId: string, sessionKey: string): Promise<void> {
  const res = await apiFetch(
    `/api/agents/${encodeURIComponent(agentId)}/sessions/${encodeURIComponent(sessionKey)}`,
    { method: 'DELETE', headers: authHeaders() },
  );
  if (!res.ok && res.status !== 204) throw new Error('Failed to delete session');
}

// ── Legacy admin-side session listing (used by admin/AgentSidebar) ───

export interface SessionView {
  sessionKey: string;
  agentId: string;
  sessionId: string;
  label: string | null;
  kind: string;
  lastActivityMs: number;
  createdAtMs: number;
  userId: string | null;
}

export async function listSessions(limit = 50): Promise<SessionView[]> {
  const res = await apiFetch(`/api/sessions?limit=${limit}`, { headers: authHeaders() });
  if (!res.ok) throw new Error('Failed to list sessions');
  return res.json();
}

export type SessionMeta = Pick<InboxEntry, 'title' | 'pinned' | 'customTitled'>;
export type BatchResult = { deleted: string[]; failed: { key: string; reason: string }[] };

export async function sessionRequest<T>(url: string, method: string, body?: unknown, signal?: AbortSignal): Promise<T> {
  const res = await apiFetch(url, { method, signal, keepalive: method === 'DELETE', headers: { ...authHeaders(), 'Content-Type': 'application/json' },
    body: body == null ? undefined : JSON.stringify(body) });
  if (!res.ok) {
    const data = await res.json().catch(() => null);
    throw new Error(data?.detail || data?.message || data?.error || '操作失败，请重试');
  }
  return res.status === 204 ? undefined as T : res.json();
}

export const updateSession = (agent: string, key: string, patch: { title?: string; pinned?: boolean }) =>
  sessionRequest<InboxEntry>(`/api/agents/${encodeURIComponent(agent)}/sessions/${encodeURIComponent(key)}`, 'PATCH', patch);
export const batchDeleteSessions = (agent: string, keys: string[]) =>
  sessionRequest<BatchResult>(`/api/agents/${encodeURIComponent(agent)}/sessions/batch-delete`, 'POST', { keys });
