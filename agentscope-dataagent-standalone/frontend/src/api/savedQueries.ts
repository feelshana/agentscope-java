import { sessionRequest } from './sessions';
import { ACTIVE_AGENT_ID } from './activeAgent';

export interface SavedQuestion {
  question: string; needsSelection?: boolean; title?: string; groupId?: string | null; groupName?: string | null;
  sourceSessionKey: string; sourceAnswerId: string;
}
export interface SavedQuery extends SavedQuestion {
  id: string; title: string; lastUsedAtMs: number;
}
export interface Topic { id: string; name: string; shared: boolean; mode: import('./datasets').KnowledgeMode }
const base = '/api/saved-queries';
export const listSaved = (signal: AbortSignal) => sessionRequest<SavedQuery[]>(base + '?agentId=' + encodeURIComponent(ACTIVE_AGENT_ID), 'GET', undefined, signal);
export const saveQuestion = (data: SavedQuestion) => sessionRequest<SavedQuery>(base, 'POST', { ...data, agentId: ACTIVE_AGENT_ID });
export const editSaved = (id: string, data: Pick<SavedQuery, 'title' | 'question' | 'groupId' | 'needsSelection'>) =>
  sessionRequest<SavedQuery>(base + '/' + encodeURIComponent(id), 'PATCH', data);
export const removeSaved = (id: string) => sessionRequest<void>(base + '/' + encodeURIComponent(id), 'DELETE');
export const touchSaved = (id: string) => sessionRequest<void>(base + '/' + encodeURIComponent(id) + '/use', 'POST');
export const checkTopics = (ids: string[], signal?: AbortSignal) => sessionRequest<Topic[]>(base + '/topics', 'POST', ids, signal);
