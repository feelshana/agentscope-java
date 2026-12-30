import { apiFetch, getToken } from './auth';

/** spec149: where a caliber row last came from. */
export interface CaliberSource { kind: 'document' | 'chat' | 'edit'; document: string | null; user: string | null; at: string; hash: string }

/** A value written in a caliber the table is not known to contain (sample: not seen in a sample). */
export interface CaliberValueIssue { column: string; value: string; kind: 'missing' | 'recent' | 'sample' }

export interface CaliberRow {
  name: string;
  group: string | null;
  condition: string;
  where: Record<string, string[]>;
  synonyms: string[];
  note: string | null;
  pending: string | null;
  combine: string | null;
  source: CaliberSource | null;
  valueIssues: CaliberValueIssue[];
  review: CaliberReviewState;
  reviewedBy: string | null;
  verifiedBy: string | null;
  unit: string | null;
  /** The measure column this caliber reports; null: the list's default measure. */
  measure: string | null;
}

/** spec153 P1.5: a column the list uses, with its display name and counted values (null: not counted). */
export interface CaliberColumn { name: string; label: string | null; values: string[] | null }

/** A person's edit of one caliber; blank texts are removed, the name cannot change. */
export interface CaliberRowEdit {
  group: string; synonyms: string[]; where: Record<string, string[]>;
  unit: string; note: string; pending: string;
  /** Rows of several values add up (combine: sum), confirmed by the person. */
  combine: boolean;
  /** The measure column this caliber reports; blank keeps the default measure. */
  measure?: string;
}

/** A document's version of a caliber kept back because a person had changed it. */
export interface CaliberConflict { list: string; caliber: string; keptKind: string; document: string | null; proposed: Record<string, unknown> | null; at: string }

/** spec149 P5: a table selection key (business or audience) and its wordings. */
export interface CaliberKey { name: string; synonyms: string[] }
export interface CaliberMeasure { column: string; name: string; label: string | null; description: string | null; synonyms: string[]; isDefault: boolean }
/** A scope dimension: summary value, default when the user names none, and allowed values. */
export interface CaliberScope { column: string; name: string; label: string | null; total: string | null; defaultValue: string | null; values: string[] }
export interface CaliberScenario {
  subject: string;
  description: string | null;
  time: { column: string; grain: string; format: string } | null;
  measures: CaliberMeasure[];
  fixedScope: Record<string, string>;
  useFor: string[];
  notFor: string[];
  business: CaliberKey | null;
  audience: CaliberKey | null;
  scope: CaliberScope[];
  /** spec156: question routes, shown first in the selection rules. */
  routes?: CaliberRoute[];
}

/** spec156: "when the user asks …, read these measures of this table". */
export interface CaliberRoute {
  ask: string[];
  measures: string[];
  calibers: string[];
  note: string | null;
}

export type CaliberPublishedState = 'NONE' | 'CURRENT' | 'OLDER';

/** NO_DOCUMENT: a caliber knowledge base's table with neither a list nor a declaring document (spec153). */
export type CaliberTableStatus = 'DRAFTABLE' | 'OUTDATED' | 'CURRENT' | 'MANUAL' | 'NO_DOCUMENT';

export interface CaliberTable {
  model: string;
  listPath: string | null;
  subject: string | null;
  status: CaliberTableStatus;
  documents: string[];
  changedDocuments: string[];
  viewName: string | null;
  cubeName: string | null;
  errors: string[];
  rows: CaliberRow[];
  conflicts: CaliberConflict[];
  scenarioReviewed: boolean;
  /** Whether the draft list ships on the next publish; otherwise the published one keeps serving. */
  publishable: boolean;
  /** NONE: never published (query uses the base model); CURRENT: published as drafted; OLDER: query uses an earlier version. */
  published: CaliberPublishedState;
  viewYaml: string | null;
  cubeYaml: string | null;
  ruleWarnings: string[];
  /** Reviewed together as the table description ("表说明已核对"). */
  scenario: CaliberScenario | null;
  /** Scope totals, defaults and listed values the table is not known to contain. */
  scopeIssues: CaliberValueIssue[];
  /** spec153 P1.5: columns the list uses, for the row edit form. */
  columns: CaliberColumn[];
  /** spec156: question-route conflicts; they block publishing. */
  routeIssues?: string[];
  /** spec157: rule lines spelling out row conditions (blocking) and unknown quoted names (hint); knowledge-base wide. */
  ruleConditions?: string[];
  ruleReferences?: string[];
  /** spec160: DETAIL tables carry a detail declaration (listPath details/…) reviewed as one item. */
  kind?: 'CALIBER' | 'DETAIL';
  /** spec165: set when the table is answered by the user's own words; null: by its calibers. */
  lookup?: CaliberLookup | null;
  /** spec180: what the data says about the table's type; UNKNOWN: not read yet. */
  mix?: CaliberMix | null;
}

/** spec180: columns holding both a summary value (全部) and other values. {@code suggest}: a person should decide. */
export interface CaliberMix {
  status: 'MIXED' | 'PLAIN' | 'UNKNOWN';
  period: string | null;
  columns: { column: string; totals: string[] }[];
  kept: boolean;
  suggest: boolean;
}

/** spec165: how the user's own words find a row. {@code read} full: the whole table gives the names, otherwise one period. */
export interface CaliberLookup {
  totals: string[];
  defaults: Record<string, string>;
  words: { say: string[]; where: Record<string, string> }[];
  read: 'full' | null;
}

const inFlightCalibers = new Map<string, Promise<CaliberTable[]>>();

async function fetchCalibers(groupId: string): Promise<CaliberTable[]> {
  const token = getToken();
  const response = await apiFetch(`/api/dataset-groups/${encodeURIComponent(groupId)}/calibers`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!response.ok) {
    const detail = await response.json().catch(() => ({})) as { message?: string; detail?: string };
    throw new Error(detail.message || detail.detail || `读取口径清单失败（${response.status}）`);
  }
  return response.json() as Promise<CaliberTable[]>;
}

export function getCalibers(groupId: string): Promise<CaliberTable[]> {
  const existing = inFlightCalibers.get(groupId);
  if (existing) return existing;
  const request = fetchCalibers(groupId);
  inFlightCalibers.set(groupId, request);
  void request.finally(() => {
    if (inFlightCalibers.get(groupId) === request) inFlightCalibers.delete(groupId);
  }).catch(() => {});
  return request;
}

async function read<T>(groupId: string, suffix: string, what: string): Promise<T> {
  const token = getToken();
  const response = await apiFetch(`/api/dataset-groups/${encodeURIComponent(groupId)}/calibers${suffix}`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!response.ok) {
    const detail = await response.json().catch(() => ({})) as { message?: string; detail?: string };
    throw new Error(detail.message || detail.detail || `读取${what}失败（${response.status}）`);
  }
  return response.json() as Promise<T>;
}

/** The published table catalog exactly as the model reads it; {@code text} is empty before the first release. */
export const getQueryCatalog = (groupId: string) =>
  read<{ version: number; text: string }>(groupId, '/catalog', '选表目录');
/** What {@code open_table} tells the model about one table of the catalog. */
export const getCatalogTable = (groupId: string, name: string) =>
  read<{ text: string }>(groupId, `/catalog/table?name=${encodeURIComponent(name)}`, '表说明');

/** spec149 P2: a row's review state. */
export type CaliberReviewState = 'REVIEW_PENDING' | 'VERIFY_PENDING' | 'PROBLEM' | 'PASSED';

/** A generated verification question and how the draft expands it (never executed). */
/** {@code segment}: this caliber's SELECT in the generated View (all conditions on the table); {@code expanded}: the Cube query over the View. */
export interface CaliberCheck { caliber: string; question: string; query: string; segment: string; expanded: string | null; error: string | null }

async function post<T>(groupId: string, suffix: string, body: unknown, method = 'POST'): Promise<T> {
  const token = getToken();
  const response = await apiFetch(`/api/dataset-groups/${encodeURIComponent(groupId)}/calibers${suffix}`, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    const detail = await response.json().catch(() => ({})) as { message?: string; detail?: string };
    throw new Error(detail.message || detail.detail || `口径操作失败（${response.status}）`);
  }
  return response.json() as Promise<T>;
}

/** A person's review of the scenario and/or rows as currently shown. */
export const reviewCalibers = (groupId: string, listPath: string, scenario: boolean, calibers: string[]) =>
  post<CaliberTable>(groupId, '/review', { listPath, scenario, calibers });
export const verifyCalibers = (groupId: string, listPath: string, calibers?: string[]) =>
  post<CaliberCheck[]>(groupId, '/verify', { listPath, calibers: calibers ?? null });
export const editCaliber = (groupId: string, listPath: string, name: string, row: CaliberRowEdit) =>
  post<CaliberTable>(groupId, '/row', { listPath, name, row });
/** spec163 A4: create ({@code original} null), change or rename, or delete one caliber on the page. */
export interface CaliberRowChange { original: string | null; name: string | null; row: CaliberRowEdit | null; delete: boolean }
/** Saves page changes; the rows saved count as reviewed by this person and still need verification. */
export const saveCaliberRows = (groupId: string, listPath: string, changes: CaliberRowChange[]) =>
  post<CaliberTable>(groupId, '/rows', { listPath, changes });
/** spec165: switches the table to the user's own words, or back to its calibers with null. */
/** Without defaults the saved ones are kept: they are set on the dimensions page. */
export const saveCaliberLookup = (groupId: string, listPath: string, lookup: (Omit<CaliberLookup, 'defaults'> & { defaults?: CaliberLookup['defaults'] }) | null) =>
  post<CaliberTable>(groupId, '/lookup', { listPath, lookup }, 'PUT');
/** spec180: answers a mixed table by value combinations, or keeps its current type. */
export const saveCaliberMix = (groupId: string, listPath: string, combine: boolean) =>
  post<CaliberTable>(groupId, '/mix', { listPath, combine }, 'PUT');
/** spec180: reads the type of every table not read before. */
export const detectCaliberMix = (groupId: string) => post<CaliberTable[]>(groupId, '/mix/detect', {});
/** A person settles a caliber conflict: take the document's version or keep the current one. */
export const resolveCaliberConflict = (groupId: string, listPath: string, caliber: string, keep: 'document' | 'current') =>
  post<CaliberTable>(groupId, '/conflict', { listPath, caliber, keep });
export const judgeCalibers =(groupId: string, listPath: string, verdicts: Record<string, 'EXPECTED' | 'PROBLEM'>) =>
  post<CaliberTable>(groupId, '/verdict', { listPath, verdicts });

/** spec163 A3/A4: one value of a column on the dimensions tab. */
export interface DimensionValue {
  value: string;
  total: boolean;
  /** Where the list or the page uses it (口径、汇总值、已登记别名…); empty for values only the data has. */
  writtenIn: string[];
  /** null: the column was not profiled or has too many values. */
  inData: boolean | null;
  aliases: string[];
  description: string | null;
  parent: string | null;
  hidden: boolean;
  keep: boolean;
}

/** scope: 统计范围（有汇总值）; condition: 筛选条件; off: 不使用; unset: 未设置. */
export type DimensionRole = 'scope' | 'condition' | 'off' | 'unset';

export interface DimensionColumn {
  column: string;
  label: string;
  role: DimensionRole;
  scopeName: string | null;
  total: string | null;
  defaultValue: string | null;
  skipReason: string | null;
  profile: 'PROFILED' | 'TOO_MANY' | 'FAILED' | 'PENDING' | 'SKIPPED';
  words: string[];
  parent: string | null;
  probe: 'auto' | 'on' | 'off';
  /** Calibers whose conditions use this column. */
  usedBy: string[];
  values: DimensionValue[];
  /** spec164: the day (or month) the values were sampled on. */
  sampledOn: string | null;
}

/** spec164: one hierarchy's value combinations on the day it was sampled, with the values the page marks. */
export interface DimensionChain {
  columns: string[]; labels: string[]; day: string | null; rows: string[][];
  crossLevel: string[]; sameNameOnly: string[]; multiParent: string[];
}

export interface DimensionView { listPath: string; dictionaryPath: string; model: string; unrestricted: string; columns: DimensionColumn[]; chains: DimensionChain[] }

/** A value's page settings as saved. */
export interface DimensionValueSetting { value: string; aliases: string[]; description: string | null; parent: string | null; hidden: boolean; keep: boolean }
/** A column's page settings as saved; total and default only for scope columns. */
export interface DimensionColumnSetting {
  column: string; role: DimensionRole; label: string | null; words: string[]; total: string | null; defaultValue: string | null;
  parent: string | null; probe: 'auto' | 'on' | 'off'; values: DimensionValueSetting[];
}

async function dimensionsRequest(groupId: string, method: string, suffix: string, body?: unknown): Promise<DimensionView> {
  const token = getToken();
  const response = await apiFetch(`/api/dataset-groups/${encodeURIComponent(groupId)}/calibers/dimensions${suffix}`, {
    method,
    headers: { ...(body ? { 'Content-Type': 'application/json' } : {}), ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) {
    const detail = await response.json().catch(() => ({})) as { message?: string; detail?: string };
    throw new Error(detail.message || detail.detail || `维度设置操作失败（${response.status}）`);
  }
  return response.json() as Promise<DimensionView>;
}

export const getDimensions = (groupId: string, listPath: string) =>
  dimensionsRequest(groupId, 'GET', `?listPath=${encodeURIComponent(listPath)}`);
/** Saves every column at once: scope columns go to the list, the rest to the dictionary. */
export const saveDimensions = (groupId: string, listPath: string, columns: DimensionColumnSetting[]) =>
  dimensionsRequest(groupId, 'PUT', '', { listPath, columns });
/** spec164: samples one column on a single day (the day before yesterday, or the latest month). */
export const sampleDimension = (groupId: string, listPath: string, column: string) =>
  dimensionsRequest(groupId, 'POST', '/sample', { listPath, column });
/** spec164: samples the saved hierarchies' value combinations again. */
export const sampleDimensionChains = (groupId: string, listPath: string) =>
  dimensionsRequest(groupId, 'POST', '/chains/sample', { listPath });
