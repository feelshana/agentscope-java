import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { ACTIVE_AGENT_ID as agent } from '../api/activeAgent';
import { deleteSession, updateSession, type InboxEntry, type SessionMeta } from '../api/sessions';
import { editSaved, listSaved, removeSaved, saveQuestion, touchSaved, type SavedQuery, type SavedQuestion } from '../api/savedQueries';
import { toast, toastDuration } from './Toast';

export const navKey = (e: InboxEntry) => e.conversationId || e.sessionKey;
export function reportError(error: unknown) { toast(error instanceof Error ? error.message : '操作失败，请重试', 'error'); }

export function useSessionState() {
  const [meta, setMeta] = useState<Record<string, SessionMeta>>({});
  const [batch, setBatch] = useState<{ key: string; selected: boolean } | null>(null);
  const [records, setSaved] = useState<SavedQuery[]>([]);
  const [hidden, setHidden] = useState<Set<string>>(new Set());
  const saved = useMemo(() => records.filter(row => !hidden.has(row.id)), [records, hidden]);
  const [loading, setLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [retry, setRetry] = useState(0);
  const [pending, setPending] = useState<Set<string>>(new Set());
  const [saving, setSaving] = useState<Set<string>>(new Set());
  const inFlight = useRef(new Set<string>());
  const changes = useRef<((key: string, row?: InboxEntry) => void) | null>(null);
  const removals = useRef(new Map<string, { undo: () => void; commit: () => void }>());
  useEffect(() => {
    const queue = removals.current;
    const flush = () => { for (const removal of queue.values()) removal.commit(); };
    window.addEventListener('pagehide', flush);
    window.addEventListener('beforeunload', flush);
    return () => {
      window.removeEventListener('pagehide', flush);
      window.removeEventListener('beforeunload', flush);
      flush();
    };
  }, []);
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const active = params.get('session');
  const stars = useMemo(() => new Map(saved.map(item => [item.sourceAnswerId, item])), [saved]);
  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    listSaved(controller.signal).then(rows => {
      if (!controller.signal.aborted) { setSaved(rows); setLoadFailed(false); }
    }).catch(() => { if (!controller.signal.aborted) setLoadFailed(true); })
      .finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [retry]);

  const register = useCallback((entries: [string, SessionMeta][], overwrite = true) => {
    setMeta(prev => {
      const next = { ...prev };
      for (const [key, value] of entries) {
        if (overwrite || !prev[key]) next[key] = { title: value.title, pinned: value.pinned, customTitled: value.customTitled };
      }
      return next;
    });
  }, []);
  async function patch(key: string, data: { title?: string; pinned?: boolean }) {
    try {
      const row = await updateSession(agent, key, data);
      register([[key, row], [navKey(row), row]]);
      changes.current?.(key, row);
      toast(data.title ? '会话已重命名' : data.pinned ? '已置顶会话' : '已取消置顶', 'success');
    } catch (e) { reportError(e); }
  }
  async function remove(key: string) {
    try {
      await deleteSession(agent, key);
      if (key === active) navigate('/chat', { replace: true });
      changes.current?.(key);
      setMeta(old => { const next = { ...old }; delete next[key]; return next; });
      toast('会话已删除', 'success');
    } catch (e) { reportError(e); }
  }

  function deferRemoval(item: SavedQuery) {
    const answer = item.sourceAnswerId;
    const queue = removals.current;
    // Keep the original row and ordering even when several removals overlap.
    setHidden(old => new Set(old).add(item.id));
    const reveal = () => setHidden(old => { const next = new Set(old); next.delete(item.id); return next; });
    function take() {
      if (queue.get(answer) !== removal) return false;
      queue.delete(answer);
      clearTimeout(timer);
      return true;
    }
    const removal = {
      undo() {
        if (!take()) return;
        reveal();
        toast('已恢复收藏', 'success');
      },
      commit() {
        if (!take()) return;
        inFlight.current.add(answer);
        setPending(new Set(inFlight.current));
        void removeSaved(item.id).then(() => {
          setSaved(old => old.filter(x => x.id !== item.id));
        }).catch(reportError).finally(() => {
          reveal();
          inFlight.current.delete(answer);
          setPending(new Set(inFlight.current));
        });
      },
    };
    queue.set(answer, removal);
    const timer = window.setTimeout(removal.commit, toastDuration);
    toast('已取消收藏', 'info', removal.undo);
  }

  async function toggle(item: SavedQuestion) {
    const answer = item.sourceAnswerId;
    if (loading || loadFailed || inFlight.current.has(answer)) return;
    const removal = removals.current.get(answer);
    if (removal) return removal.undo();
    const current = stars.get(answer);
    if (current) return deferRemoval(current);
    inFlight.current.add(answer);
    setPending(new Set(inFlight.current));
    setSaving(old => new Set(old).add(answer));
    try {
      const row = await saveQuestion(item);
      setSaved(old => [row, ...old.filter(x => x.sourceAnswerId !== answer)]);
      toast('已收藏，可在「新建对话 → 我的收藏」复用', 'success');
    } catch (e) { reportError(e); }
    finally {
      inFlight.current.delete(answer);
      setPending(new Set(inFlight.current));
      setSaving(old => { const next = new Set(old); next.delete(answer); return next; });
    }
  }
  async function edit(item: SavedQuery) {
    const row = await editSaved(item.id, item);
    setSaved(old => old.map(x => x.id === row.id ? row : x));
  }
  async function used(item: SavedQuery) {
    try {
      await touchSaved(item.id);
      setSaved(old => [...old.filter(x => x.id === item.id), ...old.filter(x => x.id !== item.id)]);
    } catch { toast('最近使用顺序未同步，请稍后重试', 'error'); }
  }
  return { meta, register, patch, remove, batch, setBatch, saved, stars, loading, loadFailed,
    reload: () => setRetry(n => n + 1), toggle, edit, used, pending, saving, changes };
}
export const SessionContext = createContext<ReturnType<typeof useSessionState> | null>(null);
export const useHistoryState = () => useContext(SessionContext)!;
