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
