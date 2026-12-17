import type { InboxEntry } from '../api/sessions';
import type { SavedQuery } from '../api/savedQueries';

export const savedPageSize = 9;
export const maxBatchSize = 100;

export function pendingTopics(rows: Pick<SavedQuery, 'groupId'>[], known: Record<string, unknown>) {
  const needed = new Set<string>();
  for (const { groupId } of rows) {
    if (groupId && !Object.prototype.hasOwnProperty.call(known, groupId)) needed.add(groupId);
    if (needed.size === savedPageSize) break;
  }
  return [...needed];
}

export function selectLoaded(selected: Set<string>, unpinned: string[], checked: boolean) {
  const next = new Set(selected);
  let limited = false;
  for (const id of unpinned) {
    if (!checked) next.delete(id);
    else if (next.size < maxBatchSize) next.add(id);
    else if (!next.has(id)) limited = true;
  }
  return { next, limited };
}

export function updateHistory(rows: InboxEntry[], key: string, row: InboxEntry | undefined, query: string) {
  const rest = rows.filter(e => e.sessionKey !== key && e.conversationId !== key && e.sessionKey !== row?.sessionKey);
  if (!row || !(row.title || row.label || '').toLowerCase().includes(query.trim().toLowerCase())) return rest;
  return [...rest, row].sort((a, b) => Number(b.pinned) - Number(a.pinned)
    || (a.pinned ? (b.pinnedAtMs ?? 0) - (a.pinnedAtMs ?? 0) : b.lastActivityMs - a.lastActivityMs)
    || b.sessionKey.localeCompare(a.sessionKey));
}

export function mergeHistory(rows: InboxEntry[], first: InboxEntry[]) {
  const seen = new Set(first.map(r => r.sessionKey));
  return [...first, ...rows.filter(r => !r.pinned && !seen.has(r.sessionKey))];
}
