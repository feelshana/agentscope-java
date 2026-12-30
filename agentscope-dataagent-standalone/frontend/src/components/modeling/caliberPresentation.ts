import type { CaliberColumn, CaliberKey, CaliberLookup, CaliberMeasure, CaliberRoute, CaliberRow, CaliberRowChange, CaliberRowEdit, CaliberScope, CaliberTable, CaliberValueIssue, DimensionChain, DimensionColumn, DimensionColumnSetting } from '../../api/calibers';

const SOURCE: Record<string, string> = { document: '文档', chat: '对话', edit: '手工编辑' };
const VALUE_SCOPES: Record<CaliberValueIssue['kind'], string> = {
  missing: '表中未见', recent: '最新一期中未见', sample: '样本中未见',
};

export function valueIssueLabel(kind: CaliberValueIssue['kind']): string {
  return VALUE_SCOPES[kind];
}

/** The caliber turn copies a document's caliber table; only this purpose opens calibers/ (spec149). */
export function caliberRequest(table: CaliberTable): string {
  const names = table.status === 'OUTDATED' && table.changedDocuments.length ? table.changedDocuments : table.documents;
  const documents = names.map(d => `《${d}》`).join('、');
  // spec160: a table its document declares a detail table gets a detail declaration instead.
  if (table.kind === 'DETAIL') return table.listPath
    ? `请按业务文档${documents}更新模型 ${table.model} 的明细声明 ${table.listPath}：只改与文档有差异的内容，其余保持原样。`
    : `请按业务文档${documents}为模型 ${table.model} 起草明细声明（文档声明它是对象统计表）。`;
  return table.listPath
    ? `请按业务文档${documents}更新模型 ${table.model} 的口径清单 ${table.listPath}：只改与文档有差异的口径，其余保持原样。`
    : `请按业务文档${documents}为模型 ${table.model} 起草口径清单。`;
}

/** spec180: the columns that make a table mixed, e.g. "lvl2_pay_freq 列既有“全部”又有明细". */
export function mixText(table: Pick<CaliberTable, 'mix'>): string {
  return (table.mix?.columns ?? []).map(c => `${c.column} 列既有“${c.totals.join('”“')}”又有明细`).join('；');
}

/** spec180: tables whose type the platform has not read, e.g. those added before it was detected. */
export function unreadMix(tables: Pick<CaliberTable, 'mix' | 'model'>[]): string[] {
  return tables.filter(t => t.mix?.status === 'UNKNOWN').map(t => t.model);
}

/** Short source label; the document name goes into the cell's title. */
export function caliberSource(row: Pick<CaliberRow, 'source'>): string {
  if (!row.source) return '—';
  return SOURCE[row.source.kind] ?? row.source.kind;
}

/** "咪咕视频（视频、咪咕视频APP）", or a prompt to fill it in: tables are chosen by it (spec149 P5). */
export function keyText(key: CaliberKey | null): string {
  if (!key) return '未写（多张表时问数靠它选表）';
  return key.synonyms.length ? `${key.name}（${key.synonyms.join('、')}）` : key.name;
}

/** "省份 province_name：汇总 全国，未指定时取 全国，取值 浙江、广东". */
export function scopeText(scope: CaliberScope): string {
  const parts = [`汇总 ${scope.total ?? '未写'}`, `未指定时取 ${scope.defaultValue ?? '未写'}`];
  if (scope.values.length) parts.push(`取值 ${scope.values.join('、')}`);
  return `${scope.label ?? scope.name} ${scope.column}（维度 ${scope.name}）：${parts.join('，')}`;
}

const UNRESTRICTED = '不限';

/**
 * One line per distinct condition: columns with the same value share a line ("a、b = 全部"), so
 * the conditions that tell calibers apart are not buried under repeated summary values.
 */
export function conditionLines(row: Pick<CaliberRow, 'where'>): { column: string; text: string; unrestricted: boolean }[] {
  const lines: { columns: string[]; text: string; unrestricted: boolean }[] = [];
  for (const [column, values] of Object.entries(row.where)) {
    const unrestricted = values.length === 1 && values[0] === UNRESTRICTED;
    const text = unrestricted ? '不限' : `= ${values.join(' 或 ')}`;
    const same = lines.find(l => l.text === text);
    if (same) same.columns.push(column); else lines.push({ columns: [column], text, unrestricted });
  }
  return lines.map(l => ({ column: l.columns.join('、'), text: l.text, unrestricted: l.unrestricted }));
}

const BLOCKING: Record<string, string> = { REVIEW_PENDING: '待核查', VERIFY_PENDING: '待验证', PROBLEM: '有问题' };

/**
 * Why the draft list cannot ship: a list publishes only as a whole, and an unfinished list blocks
 * the knowledge base's release, since a table with a list is queried only through its calibers.
 */
export function publishBlockers(table: Pick<CaliberTable, 'rows' | 'conflicts' | 'scenarioReviewed' | 'errors'>): string[] {
  const out: string[] = [];
  if (table.errors.length) out.push('清单有错误');
  if (!table.scenarioReviewed) out.push('表说明待核查');
  const conflicted = new Set(table.conflicts.map(c => c.caliber));
  for (const r of table.rows)
    if (conflicted.has(r.name)) out.push(`${r.name}（冲突）`);
    else if (BLOCKING[r.review]) out.push(`${r.name}（${BLOCKING[r.review]}）`);
  return out;
}

/** What query uses for this table now, in the person's words. */
export function publishedText(table: Pick<CaliberTable, 'published' | 'publishable'>): string {
  if (table.published === 'CURRENT') return '已发布 · 问数严格按口径清单精准取数';
  if (table.published === 'OLDER') return table.publishable ? '有改动待发布 · 线上暂用已发布的上一版口径' : '有改动未完成核查验证，补完前分析主题不能发布，问数继续用已发布的上一版口径';
  return table.publishable ? '尚未发布，下次发布后问数按口径取数' : '尚未发布，补完核查验证前分析主题不能发布';
}

/** Detects when a row's free-text condition merely repeats its structured `where` conditionLines. */
export function isRedundantConditionText(
  condition: string | null | undefined,
  lines: { column: string; text: string; unrestricted: boolean }[],
): boolean {
  const raw = (condition ?? '').trim();
  if (!raw || !lines.length) return false;
  const norm = (s: string) => s.replace(/[\s'"`‘’“”]/g, '').replace(/[，,、；;]/g, '&').toLocaleLowerCase();
  const rendered = lines
    .filter(l => !l.unrestricted)
    .map(l => `${l.column}${l.text}`)
    .join('&');
  if (rendered && norm(raw) === norm(rendered)) return true;
  const allRendered = lines.map(l => `${l.column}${l.unrestricted ? '=不限' : l.text}`).join('&');
  return norm(raw) === norm(allRendered);
}

/** Verification cases that can be judged but have no verdict yet. */
export function undecided(checks: { caliber: string; error: string | null }[] | null, verdicts: Record<string, string>): string[] {
  return (checks ?? []).filter(c => !c.error && !verdicts[c.caliber]).map(c => c.caliber);
}

/** The label the conversation shows for a caliber turn the platform requested. */
export function caliberLabel(table: Pick<CaliberTable, 'model' | 'listPath' | 'kind'>): string {
  if (table.kind === 'DETAIL') return table.listPath ? `按文档更新 ${table.model} 的明细声明` : `为 ${table.model} 起草明细声明`;
  return table.listPath ? `按文档更新 ${table.model} 的口径清单` : `为 ${table.model} 起草口径清单`;
}

/**
 * spec149 P6: tables a finished document or modeling turn leaves for a caliber turn: declared by
 * a document, and with no list yet or a document changed since the last draft.
 */
export function autoDraftable(tables: CaliberTable[]): CaliberTable[] {
  return tables.filter(t => t.documents.length > 0 && (t.status === 'DRAFTABLE' || t.status === 'OUTDATED'));
}

/** Tables whose draft list blocks the next release. */
export function unfinishedLists(tables: CaliberTable[]): CaliberTable[] {
  return tables.filter(t => t.listPath && !t.publishable);
}

/** How many calibers of a table passed review and verification. */
export function reviewProgress(table: Pick<CaliberTable, 'rows'>): { passed: number; total: number } {
  return { passed: table.rows.filter(r => r.review === 'PASSED').length, total: table.rows.length };
}

// spec153: the caliber page in steps (draft → review → verify → publish).

export type CaliberStage = 'draft' | 'review' | 'verify' | 'ready';
export type CaliberStep = 'review' | 'verify' | 'dimensions' | 'calibers';
/** Where a next-step button leads: a step of this page, a caliber turn, the documents page or the release. */
export type CaliberAction = CaliberStep | 'draft' | 'document' | 'publish';
type StageTable = Pick<CaliberTable, 'listPath' | 'status' | 'errors' | 'rows' | 'conflicts' | 'scenarioReviewed'>;

/** The one stage a table is in; a caliber judged wrong goes back to review to be changed. */
export function caliberStage(table: StageTable): CaliberStage {
  if (!table.listPath || table.status === 'OUTDATED' || table.errors.length) return 'draft';
  if (!table.scenarioReviewed || table.conflicts.length || table.rows.some(r => r.review === 'REVIEW_PENDING' || r.review === 'PROBLEM')) return 'review';
  if (table.rows.some(r => r.review === 'VERIFY_PENDING')) return 'verify';
  return 'ready';
}

/** Review counts the table description as one item; verification counts calibers judged as expected. */
export function stepProgress(table: Pick<CaliberTable, 'rows' | 'scenarioReviewed' | 'scenario'>) {
  const hasScenario = table.scenario !== null;
  const reviewed = table.rows.filter(r => r.review !== 'REVIEW_PENDING').length + (hasScenario && table.scenarioReviewed ? 1 : 0);
  return {
    reviewed, reviewTotal: table.rows.length + (hasScenario ? 1 : 0),
    passed: table.rows.filter(r => r.review === 'PASSED').length,
    problems: table.rows.filter(r => r.review === 'PROBLEM').length,
    verifyTotal: table.rows.length,
  };
}

/** The single next button of a table card. */
export function nextStep(table: StageTable & Partial<Pick<CaliberTable, 'published' | 'kind'>>): { label: string; step: CaliberAction } {
  if (table.status === 'NO_DOCUMENT') return { label: '上传业务文档', step: 'document' };
  const stage = caliberStage(table);
  if (stage === 'draft') return table.errors.length && table.status !== 'OUTDATED' && table.listPath
    ? { label: '查看清单问题', step: 'review' }
    : { label: table.listPath ? '按文档更新' : table.kind === 'DETAIL' ? '起草明细声明' : '起草口径清单', step: 'draft' };
  if (stage === 'review') {
    const started = table.scenarioReviewed || table.rows.some(r => r.review !== 'REVIEW_PENDING');
    return { label: table.rows.some(r => r.review === 'PROBLEM') ? '修改有问题的口径' : started ? '继续核对' : '开始核对', step: 'review' };
  }
  if (stage === 'verify') return { label: '开始验证', step: 'verify' };
  // Finished but not yet what query uses: the next step is the knowledge base's release.
  return table.published === 'CURRENT' ? { label: '查看口径', step: 'review' } : { label: '去发布', step: 'publish' };
}

export type StatusTone = 'ok' | 'todo' | 'warn' | 'problem';

/** spec163 A4: one status word per table for the overview row and the table header. */
export function tableStatus(table: StageTable & Pick<CaliberTable, 'scenario'> & Partial<Pick<CaliberTable, 'published' | 'kind'>>): { label: string; tone: StatusTone } {
  if (table.status === 'NO_DOCUMENT') return { label: '缺业务文档', tone: 'warn' };
  if (!table.listPath) return { label: '待起草', tone: 'todo' };
  if (table.errors.length) return { label: table.kind === 'DETAIL' ? '声明有错误' : '清单有错误', tone: 'problem' };
  const p = stepProgress(table);
  if (p.problems) return { label: `${p.problems} 个验证不符合`, tone: 'problem' };
  if (table.conflicts.length) return { label: `${table.conflicts.length} 个冲突`, tone: 'problem' };
  if (table.status === 'OUTDATED') return { label: '文档有更新', tone: 'warn' };
  const stage = caliberStage(table);
  if (stage === 'review') return { label: `待核对 ${p.reviewed}/${p.reviewTotal}`, tone: 'todo' };
  if (stage === 'verify') return { label: `待验证 ${p.passed}/${p.verifyTotal}`, tone: 'todo' };
  return table.published === 'CURRENT' ? { label: '已发布', tone: 'ok' } : { label: '就绪，待发布', tone: 'ok' };
}

/** Tables grouped by business (from the table description), groups and tables in a stable order. */
export function businessGroups<T extends Pick<CaliberTable, 'model' | 'subject' | 'scenario'>>(tables: T[]): { business: string; tables: T[] }[] {
  const groups = new Map<string, T[]>();
  for (const t of tables) {
    const name = t.scenario?.business?.name?.trim() || '未写业务';
    groups.set(name, [...(groups.get(name) ?? []), t]);
  }
  return [...groups.entries()]
    .sort(([a], [b]) => (a === '未写业务' ? 1 : 0) - (b === '未写业务' ? 1 : 0) || a.localeCompare(b, 'zh-CN'))
    .map(([business, list]) => ({ business, tables: [...list].sort((a, b) => (a.subject ?? a.model).localeCompare(b.subject ?? b.model, 'zh-CN')) }));
}

/** How many tables wait in each stage, for the overview counters. */
export function stageCounts(tables: StageTable[]): Record<CaliberStage, number> {
  const out: Record<CaliberStage, number> = { draft: 0, review: 0, verify: 0, ready: 0 };
  for (const t of tables) out[caliberStage(t)]++;
  return out;
}

export const SCENARIO_ITEM = '__scenario';
export type QueueFilter = 'todo' | 'problem' | 'done' | 'all';
export type QueueState = 'todo' | 'problem' | 'conflict' | 'done';

/** A caliber's place in the review queue: conflicts and wrong verdicts need a change first. */
export function queueState(row: Pick<CaliberRow, 'name' | 'review'>, conflicted: ReadonlySet<string>): QueueState {
  if (conflicted.has(row.name)) return 'conflict';
  if (row.review === 'PROBLEM') return 'problem';
  return row.review === 'REVIEW_PENDING' ? 'todo' : 'done';
}

const FILTERS: Record<QueueFilter, (state: QueueState) => boolean> = {
  todo: s => s !== 'done', problem: s => s === 'problem' || s === 'conflict', done: s => s === 'done', all: () => true,
};

type QueueTable = Pick<CaliberTable, 'rows' | 'conflicts' | 'scenario' | 'scenarioReviewed'>;

/** Queue items in list order, the table description first; group headings follow the rows' groups. */
export function reviewQueue(table: QueueTable, filter: QueueFilter) {
  const conflicted = new Set(table.conflicts.map(c => c.caliber));
  const items: { id: string; name: string; group: string | null; state: QueueState }[] = [];
  if (table.scenario) items.push({ id: SCENARIO_ITEM, name: '表说明', group: null, state: table.scenarioReviewed ? 'done' : 'todo' });
  for (const r of table.rows) items.push({ id: r.name, name: r.name, group: r.group ?? '未分组', state: queueState(r, conflicted) });
  return items.filter(i => FILTERS[filter](i.state));
}

/** The item after {@code current} that is still to review, wrapping around; null when none is left. */
export function nextTodo(table: QueueTable, current: string | null): string | null {
  const all = reviewQueue(table, 'all');
  const start = Math.max(0, all.findIndex(i => i.id === current));
  for (let k = 1; k <= all.length; k++) {
    const item = all[(start + k) % all.length];
    if (item.state === 'todo') return item.id;
  }
  return null;
}

/** One row of the table selection directory (business × audience → table). */
export function selectionDirectory(tables: CaliberTable[]) {
  return tables.filter(t => t.scenario).map(t => {
    const s = t.scenario!;
    const measure = s.measures.find(m => m.isDefault);
    return {
      model: t.model, business: s.business?.name ?? '未写', audience: s.audience?.name ?? '未写',
      metric: measure ? measure.label ?? measure.column : '无，先问', hasDefault: !!measure,
      grain: s.time ? (s.time.grain === 'month' ? '按月' : '按日') : '—',
    };
  });
}

export interface CheckItem { title: string; detail: string; model?: string; step?: Exclude<CaliberAction, 'publish'> }

/**
 * spec153 publish check: blocking items stop the release; hints never do (a value missing from test
 * data is only a hint, the document wins).
 */
export function publishCheck(tables: CaliberTable[]): { blocking: CheckItem[]; hints: CheckItem[]; ready: CheckItem[] } {
  const blocking: CheckItem[] = []; const hints: CheckItem[] = []; const ready: CheckItem[] = [];
  for (const t of tables) {
    const name = t.subject ?? t.model;
    const p = stepProgress(t);
    if (t.status === 'NO_DOCUMENT') {
      blocking.push({ title: `${name}：还没有业务文档`, detail: '口径问数分析主题的每张表都要有口径清单；上传写明“适用模型”的业务文档后由助手起草。', model: t.model, step: 'document' });
      continue;
    }
    if (!t.listPath) {
      blocking.push(t.kind === 'DETAIL'
        ? { title: `${name}：还没有明细声明`, detail: '文档声明它是对象统计表，由助手照抄文档的固定条件、范围和粒度起草。', model: t.model, step: 'draft' }
        : { title: `${name}：还没有口径清单`, detail: '由助手照抄业务文档中的表说明和口径起草。', model: t.model, step: 'draft' });
      continue;
    }
    if (t.kind === 'DETAIL' && t.mix?.suggest) blocking.push({ title: `${name}：汇总与明细混在一起`,
      detail: `${mixText(t)}，不能按对象统计表查询。在总览里点“改为组合表”，或点“保持现状”。` });
    if (t.status === 'OUTDATED') blocking.push({ title: `${name}：文档有更新`,
      detail: `文档${t.changedDocuments.map(d => `《${d}》`).join('、')}在上次起草后有变化，需按文档更新。`, model: t.model, step: 'draft' });
    for (const issue of t.routeIssues ?? []) blocking.push({ title: `${name}：问题路由冲突`, detail: issue, model: t.model, step: 'review' });
    if (t.errors.length) blocking.push({ title: `${name}：清单有错误`, detail: t.errors.join('；'), model: t.model, step: 'review' });
    if (t.conflicts.length) blocking.push({ title: `${name}：${t.conflicts.length} 个口径有冲突`,
      detail: `文档版本与人改过的版本不同：${t.conflicts.map(c => c.caliber).join('、')}。`, model: t.model, step: 'review' });
    const unreviewed = p.reviewTotal - p.reviewed;
    if (unreviewed > 0) blocking.push({ title: `${name}：${unreviewed} 项未核对`,
      detail: t.scenario && !t.scenarioReviewed ? '包括表说明。' : '核对后才能验证。', model: t.model, step: 'review' });
    if (p.problems) blocking.push({ title: `${name}：${p.problems} 个口径验证不符合`, detail: '已退回核对，修改后重新核对和验证。', model: t.model, step: 'review' });
    const unjudged = t.rows.filter(r => r.review === 'VERIFY_PENDING').length;
    if (unjudged) blocking.push({ title: `${name}：${unjudged} 个口径待验证`, detail: '每个口径一道验证问题，由你判定是否符合。', model: t.model, step: 'verify' });
    const issues = [...t.rows.flatMap(r => r.valueIssues), ...t.scopeIssues];
    if (issues.length) {
      const counts = new Map<CaliberValueIssue['kind'], number>();
      for (const issue of issues) counts.set(issue.kind, (counts.get(issue.kind) ?? 0) + 1);
      const detail = [...counts].map(([kind, count]) => `${valueIssueLabel(kind)} ${count} 项`).join(' · ');
      hints.push({ title: `${name}：${issues.length} 项取值提示`, detail: `${detail}。以业务文档为准。`, model: t.model, step: 'review' });
    }
    if (t.scenario && !t.scenario.measures.some(m => m.isDefault)) hints.push({ title: `${name}：没有默认指标`,
      detail: '问数时没说指标，助手会先问用哪个。', model: t.model, step: 'review' });
    for (const w of t.ruleWarnings) hints.push({ title: `${name}：规则提示`, detail: w, model: t.model, step: 'review' });
    if (caliberStage(t) === 'ready') ready.push({ title: `${name}：口径已完成`, detail: `${t.rows.length} 个口径已核对并验证。` });
  }
  // spec157: knowledge-base wide rule checks, shown once.
  const conditions = new Set(tables.flatMap(t => t.ruleConditions ?? []));
  const references = new Set(tables.flatMap(t => t.ruleReferences ?? []));
  for (const c of conditions) blocking.push({ title: '业务规则写了取数条件', detail: c });
  for (const r of references) hints.push({ title: '业务规则引用的名称不存在', detail: r });
  const seen = new Map<string, string>();
  let overlap = false;
  for (const d of selectionDirectory(tables)) {
    const key = `${d.business} × ${d.audience}`;
    const other = seen.get(key);
    if (other) {
      overlap = true;
      hints.push({ title: `选表目录重叠：${key}`, detail: `${other} 与 ${d.model} 的业务和统计对象相同，问数时无法区分。`, model: d.model, step: 'review' });
    } else seen.set(key, d.model);
  }
  if (seen.size && !overlap) ready.push({ title: '选表目录无重叠', detail: '每个“业务 × 统计对象”只对应一张表。' });
  return { blocking, hints, ready };
}

/** spec156: one route in business words, e.g. "问“会员活跃”时：订购数（cnt_zd）、全场景… · 并列展示". */
export function routeText(route: CaliberRoute, measures: CaliberMeasure[]): string {
  const named = route.measures.map(n => {
    const m = measures.find(x => x.name === n);
    return m ? `${m.label ?? m.column}（${m.name}${m.isDefault ? '，默认' : ''}）` : n;
  });
  const what = named.length ? named.join('、') : '按问题选指标';
  const calibers = route.calibers.length ? `；口径 ${route.calibers.join('、')}` : '';
  return `问“${route.ask.join('”“')}”时：${what}${calibers}${route.note ? ` · ${route.note}` : ''}`;
}

/** Prefer a table that can already be verified, then one that is ready for review. */
export function nextCaliberTable(tables: CaliberTable[], currentModel: string) {
  const blocking = publishCheck(tables).blocking;
  const blockedModels = new Set(blocking.map(item => item.model));
  const remaining = tables.filter(table => table.model !== currentModel && blockedModels.has(table.model));
  const verify = remaining.find(table => caliberStage(table) === 'verify');
  const review = remaining.find(table => caliberStage(table) === 'review');
  const next = verify ? { table: verify, step: 'verify' as const }
    : review ? { table: review, step: 'review' as const } : null;
  return { next, remaining: remaining.length, blocked: blocking.length > 0 };
}

// spec153 P1.5: editing one caliber on the review page.

/** The form's starting values: the row as shown, condition order kept. */
export function rowEditOf(row: CaliberRow): CaliberRowEdit {
  return {
    group: row.group ?? '', synonyms: row.synonyms.filter(s => s !== row.name),
    where: Object.fromEntries(Object.entries(row.where).map(([k, v]) => [k, [...v]])),
    unit: row.unit ?? '', note: row.note ?? '', pending: row.pending ?? '', combine: row.combine === 'sum',
    measure: row.measure ?? '',
  };
}

/** "产品（client_type）", or the column name when the model has no display name. */
export function columnText(columns: CaliberColumn[], name: string): string {
  const label = columns.find(c => c.name.toLowerCase() === name.toLowerCase())?.label;
  return label ? `${label}（${name}）` : name;
}

/** Words typed as "a、b，c" or one per line. */
export function splitWords(text: string): string[] {
  return [...new Set(text.split(/[、，,;；\n]/).map(s => s.trim()).filter(Boolean))];
}

/** What keeps the form from saving, in the order a person would fix it. */
export function editProblems(edit: CaliberRowEdit): string[] {
  const out: string[] = [];
  const entries = Object.entries(edit.where);
  if (!entries.length) out.push('至少要有一个取数条件');
  for (const [column, values] of entries) if (!values.some(v => v.trim())) out.push(`条件 ${column} 至少要有一个取值`);
  if (entries.some(([, v]) => v.length > 1) && !edit.combine)
    out.push('有条件选了多个取值：统计结果表的行不能随意相加，业务确认这些取值可以相加时勾选“合并统计”，否则拆成多个口径');
  return out;
}

/** Whether the form differs from the row as saved. */
export function rowEditChanged(row: CaliberRow, edit: CaliberRowEdit): boolean {
  return JSON.stringify(rowEditOf(row)) !== JSON.stringify(edit);
}

/**
 * The WHERE clause of a caliber's segment in the generated View, or null when it has none: the
 * segment starts with label columns (caliber_name, caliber_condition…) that read like filters but
 * only tag the rows. Quoted text is skipped, so a value containing "where" is not taken for it.
 */
export function whereClause(segment: string): string | null {
  let at = -1;
  let quoted = false;
  for (let i = 0; i < segment.length; i++) {
    const c = segment[i];
    if (c === "'") { quoted = !quoted; continue; }
    if (!quoted && /^where\b/i.test(segment.slice(i, i + 6)) && (i === 0 || /\s/.test(segment[i - 1]))) at = i;
  }
  return at < 0 ? null : segment.slice(at).trim();
}

/** The release blocker shown on the draft bar, or null when every list is finished. */
export function caliberReleaseBlocker(tables: CaliberTable[] | null | undefined): string | null {
  if (!tables?.length) return null;
  const { blocking } = publishCheck(tables);
  if (!blocking.length) return null;
  return blocking.length === 1 ? `口径未完成：${blocking[0].title}` : `口径未完成：${blocking[0].title} 等 ${blocking.length} 项`;
}

/**
 * Ensures a caliber business document declares its target table when the user picked one
 * visually during upload, without duplicating an existing declaration.
 */
export function ensureCaliberModelHeader(content: string, tableName: string): string {
  const target = tableName.trim();
  if (!target) return content;
  const stripped = content.replace(/^\uFEFF/, '');
  if (/^\s*(?:[#>*\-\s]*)(?:适用模型|适用表)\s*[:：]/m.test(stripped)) return content;
  const body = stripped.replace(/^\r?\n+/, '');
  return `适用模型：\`${target}\`\n\n${body}`;
}

export interface DocumentExcerpt {
  lines: string[];
  matchIndices: number[];
  firstMatchLine: number | null;
  matchedTerm: string | null;
}

/**
 * Finds the lines in a business document that mention a caliber (or its synonyms/values) so the
 * review page can highlight and scroll directly to its source passage.
 */
export function findDocumentExcerpt(content: string, needles: (string | null | undefined)[]): DocumentExcerpt {
  const lines = content.replace(/\r\n/g, '\n').split('\n');
  const candidates = [...new Set(needles.map(n => (n ?? '').trim()).filter(n => n.length >= 2))];
  for (const term of candidates) {
    const lower = term.toLocaleLowerCase();
    const matchIndices: number[] = [];
    lines.forEach((line, index) => {
      if (line.toLocaleLowerCase().includes(lower)) matchIndices.push(index);
    });
    if (matchIndices.length > 0) {
      return { lines, matchIndices, firstMatchLine: matchIndices[0], matchedTerm: term };
    }
  }
  return { lines, matchIndices: [], firstMatchLine: null, matchedTerm: null };
}

/**
 * Splits a SQL WHERE clause into top-level AND predicates (ignoring AND inside single quotes or
 * parentheses) so the verification page can align each compiled filter next to the caliber rules.
 */
export function formatWhereConditions(whereSql: string | null | undefined): string[] {
  if (!whereSql?.trim()) return [];
  const body = whereSql.trim().replace(/^where\b\s*/i, '').trim();
  if (!body) return [];
  const parts: string[] = [];
  let start = 0;
  let depth = 0;
  let quoted = false;
  for (let i = 0; i < body.length; i++) {
    const c = body[i];
    if (c === "'") {
      if (quoted && body[i + 1] === "'") { i++; continue; }
      quoted = !quoted;
      continue;
    }
    if (quoted) continue;
    if (c === '(') depth++;
    else if (c === ')' && depth > 0) depth--;
    else if (depth === 0 && /\s/.test(c)) {
      const rest = body.slice(i);
      const match = rest.match(/^\s+AND\s+/i);
      if (match) {
        const piece = body.slice(start, i).trim();
        if (piece) parts.push(piece);
        i += match[0].length - 1;
        start = i + 1;
      }
    }
  }
  const tail = body.slice(start).trim();
  if (tail) parts.push(tail);
  return parts;
}

/** The implicit caliber of a list that writes none: the whole table is one statistic. */
export const WHOLE_TABLE = '整表';
/** The calibers people configured; the whole-table placeholder is not one. */
export const namedRows = (table: CaliberTable) => table.rows.filter(r => r.name !== WHOLE_TABLE);

/** Whether a summary table's list writes no calibers, so its only row is the implicit one. */
export function isWholeTable(table: CaliberTable): boolean {
  return table.kind !== 'DETAIL' && table.rows.length === 1 && table.rows[0].name === WHOLE_TABLE;
}

/**
 * spec160 §17: what each table can answer, shown once drafting is done. A table is a detail table
 * only when its business document declares it; every other table is a caliber table and answers
 * only the calibers its list names.
 */
export function tableTypeSummary(tables: CaliberTable[]) {
  const caliber = tables.filter(t => t.kind !== 'DETAIL' && t.listPath).map(t => {
    const whole = isWholeTable(t);
    return { model: t.model, title: t.subject ?? t.model, whole, count: whole ? 0 : t.rows.length, examples: whole ? [] : t.rows.slice(0, 3).map(r => r.name) };
  });
  const detail = tables.filter(t => t.kind === 'DETAIL' && t.listPath).map(t => ({ model: t.model, title: t.subject ?? t.model, entry: t.viewName }));
  const undrafted = tables.filter(t => !t.listPath).map(t => t.subject ?? t.model);
  return { caliber, detail, undrafted };
}

/** spec163 A4: what keeps the dimensions tab from saving. */
export function dimensionProblems(columns: DimensionColumn[]): string[] {
  const out: string[] = [];
  const words = new Map<string, string>();
  for (const c of columns) {
    if (c.role === 'scope' && !c.total) out.push(`统计范围「${c.label}」要选择汇总值`);
    if (c.role === 'off') continue;
    for (const w of c.words) {
      const other = words.get(w);
      if (other && other !== c.column) out.push(`叫法「${w}」同时用于 ${other} 和 ${c.column}`);
      words.set(w, c.column);
    }
  }
  return out;
}

/** spec163 A4: the dimensions tab as saved; values keep only what a person wrote about them. */
export function toDimensionSettings(columns: DimensionColumn[]): DimensionColumnSetting[] {
  return columns.map(c => ({
    column: c.column, role: c.role, label: c.label || null, words: c.words,
    total: c.role === 'scope' ? c.total : null, defaultValue: c.role === 'scope' || c.role === 'condition' ? c.defaultValue : null,
    parent: c.role === 'scope' ? c.parent : null, probe: c.probe,
    // spec164: upper values come from the hierarchy combinations, so none are saved per value.
    values: c.values.filter(v => v.aliases.length || v.description || v.hidden || v.keep)
      .map(v => ({ value: v.value, aliases: v.aliases, description: v.description, parent: null, hidden: v.hidden, keep: v.keep })),
  }));
}

/** spec164: one node of a hierarchy tree: a value, its marks and the values under it. */
export interface ChainNode { value: string; marks: string[]; children: ChainNode[] }

/**
 * spec164: the combinations of a hierarchy as a tree. A row's detail values form a path; the path stops at the
 * first summary value (a row whose lower levels are summary values belongs to its upper path).
 */
export function chainTree(chain: DimensionChain, totals: (string | null)[]): ChainNode[] {
  const roots: ChainNode[] = [];
  const mark = (v: string) => [
    ...(chain.crossLevel.includes(v) ? ['跨层同名，按最高一级'] : []),
    ...(chain.sameNameOnly.includes(v) ? ['只有同名下级，查数和归因到此为止'] : []),
    ...(chain.multiParent.includes(v) ? ['有多个上级，分别列出'] : []),
  ];
  for (const row of chain.rows) {
    let level = roots;
    for (let i = 0; i < row.length; i++) {
      const v = row[i];
      if (v === totals[i]) break;
      let node = level.find(n => n.value === v);
      if (!node) { node = { value: v, marks: mark(v), children: [] }; level.push(node); }
      level = node.children;
    }
  }
  return roots;
}

/** spec163 A4: the columns a caliber's conditions may use — condition columns and those already used. */
export function conditionColumns(columns: DimensionColumn[]): CaliberColumn[] {
  return columns.filter(c => c.role === 'condition' || c.usedBy.length > 0)
    .map(c => ({ name: c.column, label: c.label, values: c.profile === 'PROFILED' ? c.values.filter(v => !v.hidden).map(v => v.value) : null }));
}

/** spec165: the lookup settings to start from: the saved ones, or the summary values the scope already names. */
export function lookupDraft(table: CaliberTable): CaliberLookup {
  if (table.lookup) return { ...table.lookup, totals: table.lookup.totals ?? [], defaults: table.lookup.defaults ?? {}, words: table.lookup.words ?? [] };
  const totals = (table.scenario?.scope ?? []).map(s => s.total).filter((t): t is string => !!t);
  return { totals: [...new Set(['全部', ...totals])], defaults: {}, words: [], read: null };
}

/**
 * What a filter column of a combination table can take when the question does not say: its sampled detail values.
 * A default the sampling did not return stays selectable, so it is never hidden or dropped.
 */
export function defaultChoices(c: DimensionColumn): { total: string | null; options: string[] } {
  const sampled = c.profile === 'PROFILED' ? c.values.filter(v => !v.hidden && !v.total && v.inData !== false).map(v => v.value) : [];
  return {
    total: c.values.find(v => v.total && v.inData)?.value ?? null,
    options: c.defaultValue && !sampled.includes(c.defaultValue) ? [c.defaultValue, ...sampled] : sampled,
  };
}

/**
 * spec163 A4: one new caliber per chosen value of a column, named by a template where {取值} is the
 * value; other conditions are copied from {@code base}. Names already in the list are skipped.
 */
export function batchRows(column: string, values: string[], template: string, base: CaliberRowEdit, existing: string[]): CaliberRowChange[] {
  const taken = new Set(existing);
  const out: CaliberRowChange[] = [];
  for (const value of values) {
    const name = (template.includes('{取值}') ? template.split('{取值}').join(value) : `${template}${value}`).trim();
    if (!name || taken.has(name)) continue;
    taken.add(name);
    out.push({ original: null, name, delete: false, row: { ...base, synonyms: [], where: { ...base.where, [column]: [value] } } });
  }
  return out;
}

/** An empty caliber form. */
export function emptyRowEdit(): CaliberRowEdit {
  return { group: '', synonyms: [], where: {}, unit: '', note: '', pending: '', combine: false, measure: '' };
}
