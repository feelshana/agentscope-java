import { apiFetch, getToken } from './auth';

export const DATAEASE_AGENT_ID = 'dataease-dashboard-agent';

export interface DataEaseStatus { enabled: boolean; allowed: boolean; editorRoot: string; selfReport?: boolean; user?: string; projectId?: string; reason?: string }
export interface DataEaseDataset { id: string; name: string; path: string }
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

/** A refused request; 409 means someone changed the same thing first. */
export class DataEaseError extends Error {
  constructor(message: string, readonly status: number) { super(message); }
}

async function read<T>(res: Response, fallback: string): Promise<T> {
  if (!res.ok) {
    let detail = fallback;
    try { detail = ((await res.json()) as { message?: string }).message || detail; } catch { /* keep fallback */ }
    throw new DataEaseError(detail, res.status);
  }
  return res.json() as Promise<T>;
}

export async function dataEaseStatus(signal?: AbortSignal): Promise<DataEaseStatus> {
  return read(await apiFetch('/api/dataease/status', { headers: headers(), signal }), '无法读取 DataEase 状态');
}

export async function dataEaseDatasets(signal?: AbortSignal): Promise<DataEaseDataset[]> {
  return read(await apiFetch('/api/dataease/datasets', { headers: headers(), signal }), '无法读取 DataEase 数据集');
}

export type DateState = 'LINKABLE' | 'CREATED_ONLY' | 'MONTHLY' | 'NO_DATE_FIELD';
export interface ProfileDate { field: string; monthly: boolean }
export interface ProfileField { name: string; type: string; example?: string }
/** What the fields and a sample of 100 rows tell about a dataset; nobody counts its rows. */
export interface DatasetProfile {
  id: string; name: string; complete: boolean;
  dates: ProfileDate[]; dateState: DateState; dateField: string | null; reason: string | null;
  /** Only when one dataset is looked at. */
  fields?: ProfileField[];
}

/** The first call starts the check; ask again until it is complete. */
export async function dataEaseProfile(datasetId: string, signal?: AbortSignal): Promise<DatasetProfile> {
  return read(await apiFetch(`/api/dataease/datasets/${encodeURIComponent(datasetId)}/profile`, { headers: headers(), signal }), '无法读取数据集');
}

export interface FieldValues { values: string[] }
/** What a text field held in the last 30 days and in the sample; there may be others. */
export async function dataEaseFieldValues(datasetId: string, field: string, signal?: AbortSignal): Promise<FieldValues> {
  return read(await apiFetch(`/api/dataease/datasets/${encodeURIComponent(datasetId)}/values?field=${encodeURIComponent(field)}`, { headers: headers(), signal }), '无法读取取值');
}

/** Read-only view of a saved dashboard in the DataEase editor app. */
export function dataEaseViewUrl(editorRoot: string, dashboardId: string): string {
  return `${editorRoot}/#/preview?dvId=${encodeURIComponent(dashboardId)}&dvType=dashboard`;
}

/** The dashboard in the self-report editor. */
export function dataEaseEditUrl(editorRoot: string, dashboardId: string): string {
  return `${editorRoot}/#/dashboard?resourceId=${encodeURIComponent(dashboardId)}`;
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
  /** Title of the outline while there is no dashboard yet. */
  draftName?: string | null;
  /** The kinds of its first charts and its look, for a small picture of it. */
  types?: string[] | null; theme?: PageTheme | null;
  directoryName?: string | null;
  updatedAt: number;
}

/** What a conversation goes by in lists: its dashboard, or the outline it is still working on. */
export function dataEaseConversationName(c: DataEaseConversation): string {
  return c.dashboardName || c.draftName || '还没有大纲';
}

export async function dataEaseConversations(signal?: AbortSignal): Promise<DataEaseConversation[]> {
  return read(await apiFetch('/api/dataease/sessions', { headers: headers(), signal }), '无法读取历史对话');
}

/** Deletes the conversation and its dashboard, in self-report too. */
export async function deleteDataEaseConversation(conversationId: string): Promise<void> {
  const res = await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}`, { method: 'DELETE', headers: headers() });
  if (!res.ok) await read(res, '删除失败');
}

export interface OutlineMeasure {
  field: string; agg?: string | null; label?: string | null;
  /** Shown as its change: mom against the period before, yoy against a year ago. */
  compare?: 'mom' | 'yoy' | null;
}
/** One condition of a chart; op is "in" when left out. */
export interface OutlineFilter { field: string; op?: string | null; values: string[] }
/** order: desc, asc or sequence, the groups one after the other; values only for an order somebody wrote. */
export interface OutlineSort { field: string; order: string; values?: string[] }
/** The big numbers of an indicator trend: the last day's, or the total of the days shown. */
export type TrendValue = 'latest' | 'total';
/** What helps people to read a chart; axisRight and a target's axis only matter with two value axes. */
export interface OutlineAxis { min?: number | null; max?: number | null }
export interface OutlineTarget { value: number; name?: string | null; axis?: 'left' | 'right' | null }
export interface OutlineReading { axis?: OutlineAxis | null; axisRight?: OutlineAxis | null; extremes: boolean; average: string[]; targets: OutlineTarget[] }
export interface OutlineItem {
  id: string; dataset: string; type: string; title: string; question?: string | null;
  dimensions: string[]; measures: OutlineMeasure[]; sort?: OutlineSort | null; limit?: number | null;
  granularity?: string | null; dateFilter: boolean;
  /** Category that splits every bar or line. */
  series?: string | null;
  filter?: OutlineFilter[];
  reading?: OutlineReading;
  /** Only an indicator trend has them. */
  trend?: { value: TrendValue; compares: string[] } | null;
  /** Why its conditions cannot be changed here: someone set others in the editor. */
  note?: string;
}
export interface OutlinePeriod {
  enabled: boolean; recent: number | null; includeToday: boolean | null; unit: string | null;
  preset: string | null; from: string | null; to: string | null;
}
export interface OutlinePart { id: string; name: string; section: string; dateField: string | null; dateState: DateState }
/** Looks and arrangements of a whole page; the platform knows no others. */
export type PageTheme = 'light' | 'blue' | 'dark';
export type PageLayout = 'overview' | 'trend' | 'ranking';
export interface Outline {
  version: number; undoTo: number | null; status: 'DRAFT' | 'CONFIRMED' | 'BUILT'; origin: 'MANUAL' | 'MODEL' | 'RULES';
  title: string; audience: string | null; dateFilter: OutlinePeriod; theme: PageTheme; layout: PageLayout; datasets: OutlinePart[]; charts: OutlineItem[]; notes: string[];
}
/** An empty axis goes back to its own scale; an empty list takes the lines away. */
export type ReadingChange = Partial<OutlineReading>;
/** What an indicator trend shows besides its measures; the server drops comparisons where they would mislead. */
export interface TrendChange { value?: TrendValue; compares?: string[] }
export type NewChart = Partial<Omit<OutlineItem, 'id' | 'reading' | 'trend'>> & ReadingChange & TrendChange;
/** values: how many different ones the sample shows; sparse: empty in more than half of it. */
export interface OutlineDimension {
  name: string; date: boolean; values: number | null; sparse?: boolean;
  /** Its groups follow one another: those seen so far, in their order; empty when the text itself sorts. */
  steps?: string[];
}
export interface OutlineField { name: string; agg: string; number: boolean; id: boolean; ratio: boolean; fixed: boolean }
/** A dataset with what can be chosen from it. */
export interface OutlineBlock extends DatasetProfile {
  dimensions: OutlineDimension[]; measures: OutlineField[]; suggestions: { title: string; add: NewChart }[];
}
export interface OutlineView {
  outline: Outline | null;
  /** The dashboard exists and is what counts now. */
  built: boolean;
  blocks: OutlineBlock[]; changed: string[]; refused: string[];
}

/** A change to named charts: the same words before and after the dashboard is made. */
export type ChartUpdate = { id: string } & Partial<Omit<OutlineItem, 'id' | 'dataset' | 'reading' | 'trend'>> & ReadingChange & TrendChange;
export interface OutlineEdit {
  title?: string; audience?: string;
  dateFilter?: { recent?: number; unit?: string; preset?: string }; dateFilterOn?: boolean;
  datasets?: { dataset: string; section?: string; dateField?: string; linked?: boolean }[];
  update?: ChartUpdate[]; add?: NewChart[]; remove?: string[]; swap?: [string, string][];
  theme?: PageTheme; layout?: PageLayout;
}
export type DashboardEdit = Pick<OutlineEdit, 'title' | 'dateFilter' | 'update' | 'add' | 'remove' | 'swap' | 'theme' | 'layout'>;

const at = (conversationId: string, rest: string) => `/api/dataease/sessions/${encodeURIComponent(conversationId)}/${rest}`;

async function post<T>(path: string, body: unknown, fallback: string, method = 'POST'): Promise<T> {
  return read(await apiFetch(path, { method, headers: headers(true), body: JSON.stringify(body) }), fallback);
}

export async function dataEaseOutline(conversationId: string, signal?: AbortSignal): Promise<OutlineView> {
  return read(await apiFetch(at(conversationId, 'outline'), { headers: headers(), signal }), '无法读取大纲');
}

/** empty: one empty block per dataset; rules: fill the empty ones from field types, without the model. */
export function startDataEaseOutline(conversationId: string, mode: 'empty' | 'rules', datasetId?: string): Promise<OutlineView> {
  return post(at(conversationId, 'outline'), { mode, datasetId }, '无法建立大纲');
}

export function editDataEaseOutline(conversationId: string, version: number, edit: OutlineEdit): Promise<OutlineView> {
  return post(at(conversationId, 'outline'), { version, edit }, '修改失败', 'PATCH');
}

export function undoDataEaseOutline(conversationId: string, version: number): Promise<OutlineView> {
  return post(at(conversationId, 'outline'), { version, undo: true }, '撤销失败', 'PATCH');
}

/** Makes the dashboard from exactly the version on screen; asking twice makes one. */
export function buildDataEaseDashboard(conversationId: string, version: number, name?: string, directoryId?: string): Promise<{ dashboardId: string; dashboardName: string; problems: string[]; checking: boolean }> {
  return post(at(conversationId, 'build'), { version, name, directoryId }, '生成失败');
}

export type BuildStage = 'save' | 'publish' | 'check';
/** Which step the dashboard being made is at, null when none is being made; afterwards what its check in the background found. */
export async function dataEaseBuildStage(conversationId: string): Promise<{ stage: BuildStage | null; checking: boolean; problems: string[] }> {
  return read(await apiFetch(at(conversationId, 'build'), { headers: headers() }), '无法读取进度');
}

/** What a dashboard of this name would be saved as: names must differ. */
export async function dataEaseNaming(conversationId: string, name: string, signal?: AbortSignal): Promise<{ name: string; savedAs: string }> {
  return read(await apiFetch(at(conversationId, `naming?name=${encodeURIComponent(name)}`), { headers: headers(), signal }), '无法核对名称');
}

export interface DashboardEdited {
  dashboardName: string; changed: string[]; added: string[]; removed: string[]; notes: string[];
  /** Asked for and left out, with the reason. */
  refused?: string[];
}

/** Changes the finished dashboard, saved and published at once. */
export function editDataEaseDashboard(conversationId: string, edit: DashboardEdit): Promise<DashboardEdited> {
  return post(at(conversationId, 'edits'), edit, '修改失败');
}

/** One sentence people can say. */
export interface DataEaseAsk {
  ability: string; kind: string;
  /** "___" is what people have to fill in. */
  say: string;
  /** The change it stands for, tried by the server before it was offered; none when something is to be filled in. */
  edit?: OutlineEdit;
  /** Why it does not fit now. */
  why?: string;
}
export type AidName = 'axis' | 'extremes' | 'average' | 'target' | 'dual';
/** Comparisons an indicator trend can have by its dates, with the reason against each it cannot have. */
export interface TrendCells { compares: { kind: string; label: string; why?: string }[]; most: number }
export interface DataEaseAsks {
  recommended: DataEaseAsk[]; all: DataEaseAsk[];
  /** For a chart: why it cannot have each of the reading aids, null for those it can have. */
  aids?: Record<AidName, string | null>;
  /** For an indicator trend. */
  cells?: TrendCells;
}

/** What can be said about the page, one dataset or one chart as it is now. */
export async function dataEaseAsks(conversationId: string, scope?: { chartId?: string; datasetId?: string }, signal?: AbortSignal): Promise<DataEaseAsks> {
  const q = new URLSearchParams(scope as Record<string, string> | undefined).toString();
  return read(await apiFetch(at(conversationId, `asks${q ? `?${q}` : ''}`), { headers: headers(), signal }), '无法读取可以怎么说');
}

export interface DataEaseChart {
  id: string; type: string; title: string; dataset: string; datasetId: string; dimensions: string[]; measures: OutlineMeasure[];
  sort?: OutlineSort; /** The same with the groups of an order written out. */ sorted?: OutlineSort;
  limit?: number; granularity?: string; dateFilter?: boolean; series?: string; filter?: OutlineFilter[]; reading?: OutlineReading; trend?: OutlineItem['trend']; note?: string;
  position: { x: number; y: number; width: number; height: number };
}

export async function undoDataEaseDashboard(conversationId: string): Promise<DataEaseSession> {
  return read(await apiFetch(`/api/dataease/sessions/${encodeURIComponent(conversationId)}/undo`, {
    method: 'POST', headers: headers(true), body: '{}',
  }), '撤销失败');
}


/** series: the parts a chart is split into; percent: decimals of a share, for a number shown as one. */
export interface DeColumn { label: string; role: 'dimension' | 'series' | 'measure'; percent?: number }
export interface DeChartData {
  viewId: string; type: string; title: string; colors?: string[];
  columns?: DeColumn[]; rows?: (string | number | null)[][]; /** There may be more rows than these. */ cut?: boolean; error?: string; pending?: boolean;
  /** Same key, same data: only its looks or its place can differ. */
  key?: string;
  /** A table with set column widths: the share of each column in percent. */
  widths?: number[];
  /** Every bar carries its number. */
  labels?: boolean;
  /** Share of its place a bar fills, in percent. */
  barWidth?: number;
  /** Outer radius of a pie in percent of the room it has, and the hole in percent of that. */
  ring?: number[];
  /** Whether bars lying down have numbers along their axis. */
  scale?: boolean;
  /** With an error: the dataset did not answer in time. */
  late?: boolean;
  /** Second colour, bounds, marks and lines as the dashboard has them. */
  rightColor?: string; axis?: OutlineAxis; axisRight?: OutlineAxis; extremes?: boolean;
  lines?: { name: string; value?: number; key?: string; right?: boolean; color?: string; type?: string }[];
  lineValues?: Record<string, number | null>; decimals?: number; decimalsRight?: number;
  /** An indicator trend: how its cells look, and per cell what the rows do not say. */
  trend?: { value: TrendValue; perRow: number; stacked: boolean; separator: string; notes: string[]; percent: (number | null)[] };
  cells?: { compares: { kind: string; label: string; points: (number | null)[] }[]; total?: number | null; late?: boolean }[];
}
/** Colours of the page's look, for what is drawn here instead of by DataEase. */
export interface DeLook {
  page: string; card: string; header: string; title: string; subtitle: string; text: string; label: string; muted: string; accent: string;
  line: string; edge: string; head: string; stripe: string; tooltip: string; input: string; inputText: string; inputBorder: string; button: string; scroll: string;
}
export interface DeBlock {
  id: string; kind: 'text' | 'query' | 'chart' | 'other'; x: number; y: number; w: number; h: number;
  text?: string; fontSize?: number; bold?: boolean; align?: 'left' | 'center'; title?: string; chart?: DeChartData;
  /** Colour of the box of a text or filter; a text without one stands on the page itself. */
  background?: string;
}
export interface DeRange { from: string; to: string; unit: 'date' | 'month'; label: string }
export interface DeRender {
  id: string; name: string; columns: number; background: string; range: DeRange | null;
  blocks: DeBlock[]; undoable?: number;
  /** Which version of the outline this is the page of. */
  version?: number;
  /** Null: coloured or arranged by hand in the editor. */
  theme?: PageTheme | null; layout?: PageLayout | null; dark?: boolean; look?: DeLook;
  /** What undoing would take back. */
  undoLabel?: string;
  /** The finished dashboard's charts with their settings, read together with the layout. */
  charts?: DataEaseChart[];
}

const days = (range?: { from: string; to: string } | null) => (range ? `?from=${encodeURIComponent(range.from)}&to=${encodeURIComponent(range.to)}` : '');

/** The page an outline would become; charts already read come with their data. */
export async function renderDataEaseOutline(conversationId: string, range?: { from: string; to: string } | null, signal?: AbortSignal): Promise<DeRender & { version: number }> {
  return read(await apiFetch(at(conversationId, `outline/render${days(range)}`), { headers: headers(), signal }), '无法读取预览');
}

export async function outlineChartData(conversationId: string, chartId: string, range?: { from: string; to: string } | null, signal?: AbortSignal): Promise<DeChartData> {
  return read(await apiFetch(at(conversationId, `outline/charts/${encodeURIComponent(chartId)}/data${days(range)}`), { headers: headers(), signal }), '图表数据读取失败');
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
