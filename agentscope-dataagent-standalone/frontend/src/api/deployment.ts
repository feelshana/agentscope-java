import { useEffect, useState } from 'react';
import { apiFetch, getToken } from './auth';

export type Operation = 'DEPLOY' | 'ROLLBACK' | 'RESTART';
export interface Task {
  ID: string;
  User: string;
  Action: Operation;
  Start: string;
  End: string;
  Branch: string;
  Revision: string;
  Before: string;
  After: string;
  Actual: string;
  Phase: string;
  Result: string;
  HasStartupLog?: boolean;
}
export interface Status {
  app: {
    Image: string;
    Health: string;
    Revision: string;
    Previous: string;
    PreviousRevision: string;
    Started: string;
  };
  latest: Task | null;
  current: Task | null;
  busy: boolean;
  write: boolean;
}
export interface Preview {
  ID: string;
  Branch: string;
  Image: string;
  Target: string;
  Added: string[];
  Removed: string[];
  Files: string[];
  SQL: Record<string, string>;
  Expires: string;
  Error: string;
  Ready: boolean;
  Approved: boolean;
  Risk: boolean;
}
export interface Journal {
  items: Task[];
  more: boolean;
}
export interface LogWindow {
  container: string;
  since?: string;
  until: string;
  skip: number;
  size: number;
  anchor: string;
}
export interface Logs {
  text: string;
  before?: number;
  fileKey?: string;
  window?: LogWindow;
  older?: LogWindow;
  lineCount?: number;
  available: boolean;
}

export class ReleaseError extends Error {
  constructor(
    message: string,
    public status: number,
  ) {
    super(message);
  }
}
export async function release<T>(
  action: 'access' | 'branches' | 'status' | 'preview' | 'tasks' | 'history' | 'logs',
  data: object = {},
  signal?: AbortSignal,
): Promise<T> {
  const res = await apiFetch('/api/admin/deployment/' + action, {
    headers: { Authorization: 'Bearer ' + getToken(), 'Content-Type': 'application/json' },
    method: action === 'access' ? 'GET' : 'POST',
    cache: 'no-store',
    signal,
    body: action === 'access' ? undefined : JSON.stringify(data),
  });
  const json = await res.json().catch(() => null);
  if (!res.ok || !json) throw new ReleaseError(json?.message || '发布服务暂不可用', res.status);
  return json;
}
export function useReleaseAccess() {
  const [enabled, set] = useState<boolean>();
  useEffect(() => {
    const c = new AbortController();
    release<{ enabled: boolean }>('access', {}, c.signal)
      .then((r) => {
        if (!c.signal.aborted) set(r.enabled);
      })
      .catch(() => {
        if (!c.signal.aborted) set(false);
      });
    return () => c.abort();
  }, []);
  return enabled;
}
