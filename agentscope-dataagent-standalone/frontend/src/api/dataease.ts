import { apiFetch, getToken } from './auth';

export const DATAEASE_AGENT_ID = 'dataease-dashboard-agent';

export interface DataEaseStatus { enabled: boolean; allowed: boolean; editorRoot: string; selfReport?: boolean; user?: string; projectId?: string; reason?: string }
export interface DataEaseDataset { id: string; name: string; path: string }
export const DATAEASE_MAX_DATASETS = 3;
export interface DataEaseDatasetRef { id: string; name: string }
export interface DataEaseSession {
  conversationId: string;
  datasets: DataEaseDatasetRef[];
  dashboardId: string | null;
  dashboardName: string | null;
  /** Self-report project and the directory a new dashboard is filed into. */
  orgId?: string | null;
  directoryId?: string | null;
  directoryName?: string | null;
}

/** A dashboard directory of the current self-report project; path joins names from the top. */
export interface DataEaseDirectory { id: string; name: string; path: string }
export interface DataEaseDirectories { required: boolean; directories: DataEaseDirectory[]; last: string | null }

/**
 * DataEase token the self-report page keeps in localStorage `user.token` ({c,e,v} with v a JSON
 * string). Only readable when this page is served from the self-report domain; elsewhere the
 * server falls back to its development settings.
 */
export function selfReportDeToken(): string {
  try {
    const raw = localStorage.getItem('user.token');
    if (!raw) return '';
    const wrapped = JSON.parse(raw) as { v?: unknown };
    let value = wrapped.v;
    if (typeof value === 'string') { try { value = JSON.parse(value); } catch { /* plain string */ } }
    return typeof value === 'string' ? value : '';
  } catch {
    return '';
  }
}

function headers(json = false): Record<string, string> {
  const token = getToken();
  const deToken = selfReportDeToken();
  return {
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...(deToken ? { 'X-DE-TOKEN': deToken } : {}),
    ...(json ? { 'Content-Type': 'application/json' } : {}),
  };
}

async function read<T>(res: Response, fallback: string): Promise<T> {
  if (!res.ok) {
    let detail = fallback;
    try { detail = ((await res.json()) as { message?: string }).message || detail; } catch { /* keep fallback */ }
    throw new Error(detail);
  }
  return res.json() as Promise<T>;
}

export async function dataEaseStatus(signal?: AbortSignal): Promise<DataEaseStatus> {
  return read(await apiFetch('/api/dataease/status', { headers: headers(), signal }), '无法读取 DataEase 状态');
}

export async function dataEaseDatasets(signal?: AbortSignal): Promise<DataEaseDataset[]> {
  return read(await apiFetch('/api/dataease/datasets', { headers: headers(), signal }), '无法读取 DataEase 数据集');
}

export interface DataEaseDatasetSummary {
  id: string; name: string; dimensions: string[]; measures: string[]; dateFields: string[]; dashboards: number | null;
}

export async function dataEaseDatasetSummary(datasetId: string, signal?: AbortSignal): Promise<DataEaseDatasetSummary> {
  return read(await apiFetch(`/api/dataease/datasets/${encodeURIComponent(datasetId)}/summary`, { headers: headers(), signal }), '无法读取数据集字段');
}

/** Read-only view of a saved dashboard in the DataEase editor app. */
export function dataEaseViewUrl(editorRoot: string, dashboardId: string): string {
  return `${editorRoot}/#/preview?dvId=${encodeURIComponent(dashboardId)}&dvType=dashboard`;
}

export async function dataEaseDirectories(signal?: AbortSignal): Promise<DataEaseDirectories> {
  return read(await apiFetch('/api/dataease/directories', { headers: headers(), signal }), '无法读取自助报表目录');
}

export async function bindDataEaseSession(conversationId: string, datasetIds: string[], directoryId?: string): Promise<DataEaseSession> {
  return read(await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}`, {
    method: 'POST', headers: headers(true), body: JSON.stringify({ datasetIds, directoryId: directoryId || undefined }),
  }), '无法绑定数据集');
}

export async function dataEaseSession(conversationId: string, signal?: AbortSignal): Promise<DataEaseSession | null> {
  const res = await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}`, { headers: headers(), signal });
  if (res.status === 204) return null;
  return read(res, '无法读取对话状态');
}

export interface DataEaseConversation {
  conversationId: string;
  datasets: DataEaseDatasetRef[];
  dashboardId: string | null;
  dashboardName: string | null;
  directoryName?: string | null;
  updatedAt: number;
}

export async function dataEaseConversations(signal?: AbortSignal): Promise<DataEaseConversation[]> {
  return read(await apiFetch('/api/dataease/sessions', { headers: headers(), signal }), '无法读取历史对话');
}

/** Deletes the conversation and its dashboard, in self-report too. */
export async function deleteDataEaseConversation(conversationId: string): Promise<void> {
  const res = await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}`, { method: 'DELETE', headers: headers() });
  if (!res.ok) await read(res, '删除失败');
}

export interface DataEaseChart { id: string; type: string; title: string }

export async function dataEaseCharts(conversationId: string, signal?: AbortSignal): Promise<{ charts: DataEaseChart[]; undoable: number }> {
  return read(await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}/charts`, { headers: headers(), signal }), '无法读取仪表盘图表');
}

export async function undoDataEaseDashboard(conversationId: string): Promise<DataEaseSession> {
  return read(await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}/undo`, {
    method: 'POST', headers: headers(true), body: '{}',
  }), '撤销失败');
}


export interface DeColumn { label: string; role: 'dimension' | 'measure' }
export interface DeChartData {
  viewId: string; type: string; title: string; colors?: string[];
  columns?: DeColumn[]; rows?: (string | number | null)[][]; total?: number; error?: string; pending?: boolean;
}
export interface DeBlock {
  id: string; kind: 'text' | 'query' | 'chart' | 'other'; x: number; y: number; w: number; h: number;
  text?: string; fontSize?: number; bold?: boolean; align?: 'left' | 'center'; title?: string; chart?: DeChartData;
}
export interface DeRange { from: string; to: string; unit: 'date' | 'month'; label: string }
export interface DeRender {
  id: string; name: string; columns: number; background: string; range: DeRange | null;
  blocks: DeBlock[]; undoable: number;
}

/** The conversation's dashboard as its view page shows it; with layoutOnly each chart comes back pending. */
export async function renderDataEaseDashboard(conversationId: string, range?: { from: string; to: string }, layoutOnly = false, signal?: AbortSignal): Promise<DeRender> {
  const q = new URLSearchParams();
  if (range) { q.set('from', range.from); q.set('to', range.to); }
  if (layoutOnly) q.set('data', 'false');
  const qs = q.toString() ? `?${q}` : '';
  return read(await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}/render${qs}`, { headers: headers(), signal }), '无法读取仪表盘');
}

/** One chart's data, read with the dashboard's date filter (or the picked range). */
export async function dataEaseChartData(conversationId: string, viewId: string, range?: { from: string; to: string } | null, signal?: AbortSignal): Promise<DeChartData> {
  const q = range ? `?from=${encodeURIComponent(range.from)}&to=${encodeURIComponent(range.to)}` : '';
  return read(await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}/charts/${encodeURIComponent(viewId)}/data${q}`, { headers: headers(), signal }), '图表数据读取失败');
}
