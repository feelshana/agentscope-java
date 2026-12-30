import { saveBlob } from './artifacts';
import { apiFetch, getToken } from './auth';
import { sessionRequest } from './sessions';

/** The user's own token for external AI clients (spec184); `token` is present only right after creating it. */
export interface AccessToken {
  exists: boolean;
  token: string | null;
  createdAt: string | null;
  expiresAt: string | null;
  lastUsedAt: string | null;
  expired: boolean;
}

const PATH = '/api/access-token';
export const getAccessToken = (signal?: AbortSignal) => sessionRequest<AccessToken>(PATH, 'GET', undefined, signal);
export const issueAccessToken = () => sessionRequest<AccessToken>(PATH, 'POST');
export const renewAccessToken = () => sessionRequest<AccessToken>(`${PATH}/renew`, 'POST');
export const revokeAccessToken = () => sessionRequest<AccessToken>(PATH, 'DELETE');

/** Saves the skill package of one topic; it is uploaded to MobileWork as it is, without unpacking. */
export async function downloadSkill(topicId: string, name: string): Promise<void> {
  const signedIn = getToken();
  const res = await apiFetch(`/api/mcp-skill/${encodeURIComponent(topicId)}`, {
    headers: signedIn ? { Authorization: `Bearer ${signedIn}` } : {},
  });
  if (!res.ok) {
    const data = await res.json().catch(() => null);
    throw new Error(data?.detail || data?.message || data?.error || '技能包下载失败，请重试');
  }
  saveBlob(await res.blob(), `${name}.zip`);
}
