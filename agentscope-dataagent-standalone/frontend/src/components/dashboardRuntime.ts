import type { DashboardGeneration } from '../api/dashboards';

export interface QueryProgress { active: number; queued: number; succeeded: number; failed: number; total: number }
export interface PanelReference { id: string; title: string }
export interface PanelProgress extends PanelReference { state: 'pending' | 'loading' | 'ready' | 'empty' | 'error'; error?: string; warning?: string }
export interface PreviewIssue { kind: 'query' | 'runtime' | 'panel'; message: string; panelId?: string; sql?: string }
export interface PreviewReport { revision: string; initialized: boolean; settled: boolean; queries: QueryProgress; panels: PanelProgress[]; issues: PreviewIssue[] }

export function generationActive(task: DashboardGeneration | null): boolean { return task?.status === 'QUEUED' || task?.status === 'RUNNING' || task?.status === 'CHECKING'; }

function generationUnchanged(task: DashboardGeneration) {
  return task.status === 'SUCCEEDED' && !!task.baseRevision && task.resultRevision === task.baseRevision;
}

/** Only the actual revisions establish a save. A preceding edit may still be undoable. */
export function dashboardUnchangedLabel(task: DashboardGeneration | null, revision: string) {
  if (!task || task.resultRevision !== revision || !generationUnchanged(task)) return null;
  return task.readOnly ? '检查完成，草稿未变化' : '本轮对话已结束，草稿未修改';
}

/** Restored native turns take precedence over the bounded live reply snapshot. */
export function generationMessages(history: import('./dashboardState').DashboardMessage[], task: DashboardGeneration | null): import('./dashboardState').DashboardMessage[] {
  if (!task) return history;
  const userId = `generation-user-${task.id}`;
  let index = -1;
  for (let i = history.length - 1; i >= 0; i--) {
    const message = history[i];
    if (message.id === userId || (message.role === 'user' && message.text === task.message && (message.timestampMs || 0) >= Date.parse(task.startedAt) - 1000)) { index = i; break; }
  }
  const active = generationActive(task);
  const unconfirmed = !active && task.status !== 'SUCCEEDED';
  const unchanged = generationUnchanged(task);
  const outcome = unconfirmed ? { unconfirmed } : unchanged ? { unchanged } : {};
  // A model may claim it saved a file even after an edit was rejected or rolled back.
  // Keep the full native reply available, scoped to this turn only.
  if (!active && index >= 0 && history[index].id !== userId && history[index + 1]) {
    if ((!unconfirmed && !unchanged) || history[index + 1].role !== 'assistant') return history;
    return history.map((message, i) => i === index + 1 ? { ...message, ...outcome } : message);
  }
  const prefix = index < 0 ? history : history.slice(0, index);
  return [...prefix, { id: userId, role: 'user', text: task.message }, ...(task.answer ? [{ id: `generation-answer-${task.id}`, role: 'assistant' as const, text: task.answer, ...outcome }] : [])];
}

/** FIFO backpressure; limits govern work, not the number of charts a page may show. */
export class DashboardQueryQueue {
  private waiting: { run: () => Promise<unknown>; resolve: (value: unknown) => void; reject: (error: unknown) => void }[] = [];
  private closed = false;
  private progress: QueryProgress = { active: 0, queued: 0, succeeded: 0, failed: 0, total: 0 };
  constructor(private readonly changed: (progress: QueryProgress) => void, private readonly concurrency = 6, private readonly budget = 120) {}
  enqueue(run: () => Promise<unknown>): Promise<unknown> {
    if (this.closed) return Promise.reject(new DOMException('预览已关闭', 'AbortError'));
    this.progress.total++;
    if (this.progress.total > this.budget) {
      this.progress.failed++; this.emit();
      return Promise.reject(new Error('本次预览查询次数超过120次，请刷新或减少重复查询'));
    }
    return new Promise((resolve, reject) => { this.waiting.push({ run, resolve, reject }); this.pump(); });
  }
  close() {
    this.closed = true;
    for (const job of this.waiting.splice(0)) job.reject(new DOMException('预览已关闭', 'AbortError'));
  }
  private emit() {
    this.progress.queued = this.waiting.length;
    if (!this.closed) this.changed({ ...this.progress });
  }
  private pump() {
    while (!this.closed && this.progress.active < this.concurrency && this.waiting.length) {
      const job = this.waiting.shift()!; this.progress.active++;
      Promise.resolve().then(() => { if (this.closed) throw new DOMException('预览已关闭', 'AbortError'); return job.run(); })
        .then(value => { this.progress.succeeded++; job.resolve(value); }, error => { this.progress.failed++; job.reject(error); })
        .finally(() => { this.progress.active--; this.pump(); });
    }
    this.emit();
  }
}

export function previewSummary(report: PreviewReport): string {
  if (report.issues.length || report.panels.some(panel => panel.state === 'error')) return '预览发现问题，需要调整';
  if (!report.initialized) return '正在启动预览…';
  if (report.queries.active || report.queries.queued) return `正在取数 ${report.queries.active} 项${report.queries.queued ? ` · 排队 ${report.queries.queued} 项` : ''}`;
  if (report.panels.length) {
    const done = report.panels.filter(panel => panel.state === 'ready' || panel.state === 'empty').length;
    return done === report.panels.length ? `面板自检 ${done}/${report.panels.length} · ${report.panels.filter(panel => panel.state === 'empty').length} 项暂无数据` : `面板自检 ${done}/${report.panels.length} · 正在加载`;
  }
  if (report.queries.succeeded) return `已完成 ${report.queries.succeeded} 项查询 · 图表显示待核对`;
  return report.settled ? '页面未上报面板或查询，请核对预览内容' : '等待页面取数 · 尚无面板自检';
}

const CONTEXT = '\n\n[DataAgent看板诊断v1]\n';

export function dashboardPrompt(text: string, report?: PreviewReport | null, selected?: PanelReference | null, resetContext = false): string {
  if (!report && !selected && !resetContext) return text;
  const failures = new Map<string, PreviewIssue>();
  for (const issue of report?.issues || []) {
    if (selected && issue.panelId && issue.panelId !== selected.id) continue;
    const key = issue.panelId || issue.kind + issue.message;
    if (!failures.has(key) || (!failures.get(key)?.sql && issue.sql)) failures.set(key, issue);
  }
  const panels = (report?.panels || []).filter(panel => !selected || panel.id === selected.id);
  for (const panel of panels) {
    if (panel.state === 'error' && !failures.has(panel.id)) failures.set(panel.id, { panelId: panel.id, kind: 'panel', message: panel.error || '渲染失败' });
  }
  const failedIds = [...failures.values()].flatMap(issue => issue.panelId ? [issue.panelId] : []);
  const payload = {
    revision: report?.revision, target: selected, resetContext: resetContext || undefined,
    failedIds, issues: [] as PreviewIssue[], panels: [] as PanelProgress[],
  };
  // Keep distinct failed IDs before spending the bounded context on SQL or healthy panels.
  const fits = () => JSON.stringify(payload).length <= 3650;
  const count = Math.max(1, failures.size);
  for (const issue of failures.values()) {
    const item = { ...issue, message: issue.message.slice(0, Math.min(300, Math.floor(1000 / count))), sql: issue.sql?.slice(0, Math.min(1200, Math.floor(1950 / count))) };
    payload.issues.push(item);
    if (!fits()) payload.issues.pop();
  }
  for (const panel of panels.sort((a, b) => Number(failures.has(b.id)) - Number(failures.has(a.id)))) {
    payload.panels.push({ id: panel.id, title: panel.title.slice(0, 120), state: panel.state });
    if (!fits()) { payload.panels.pop(); break; }
  }
  while (!fits() && payload.failedIds.length) payload.failedIds.pop();
  return text + CONTEXT + JSON.stringify(payload);
}
function diagnosticSuffix(text: string): { target?: PanelReference | null } | null {
  const index = text.lastIndexOf(CONTEXT);
  if (index < 0) return null;
  try {
    const data = JSON.parse(text.slice(index + CONTEXT.length));
    return data && typeof data === 'object' && ('revision' in data || 'target' in data || data.resetContext === true) ? data : null;
  } catch { return null; }
}
export function dashboardUserText(text: string): string {
  return diagnosticSuffix(text) ? text.slice(0, text.lastIndexOf(CONTEXT)) : text;
}
/** Rebuild diagnostics on the current revision, never replay a stale diagnostic payload. */
export function retryDashboardRequest(task: Pick<DashboardGeneration, 'panelId' | 'message' | 'retryMessage' | 'readOnly'>, report?: PreviewReport | null) {
  const message = task.retryMessage || task.message;
  const diagnostics = diagnosticSuffix(message);
  const legacy = diagnostics?.target;
  const id = task.panelId ?? legacy?.id;
  if (task.readOnly && !id) return null;
  if ((message.includes(CONTEXT) && !diagnostics) || (legacy != null && (!legacy.id || legacy.id !== id))
    || (id != null && (typeof id !== 'string' || !/^[a-zA-Z0-9_-]{1,80}$/.test(id)))) return null;
  const title = report?.panels.find(panel => panel.id === id)?.title
    || (typeof legacy?.title === 'string' ? legacy.title.slice(0, 120) : '');
  const text = diagnostics ? message.slice(0, message.lastIndexOf(CONTEXT)) : message;
  return { text: text.replace(/^【自动修复一次】/, ''), target: id ? { id, title: title || id } : null, ...(task.readOnly ? { readOnly: true } : {}) };
}

/** Offer a separate, user-confirmed turn only for an unchanged, blocked panel edit. */
export function wholeDashboardRetry(task: DashboardGeneration, retry: ReturnType<typeof retryDashboardRequest>,
  revision: string, selected: (PanelReference & { revision: string }) | null) {
  if (task.status !== 'FAILED' || task.panelScopeBlocked !== true || task.readOnly || task.autoAttempt !== 0
      || !revision || task.baseRevision !== revision || task.resultRevision !== revision
      || !retry?.target || retry.target.id !== task.panelId || !retry.text.trim() || retry.text.includes(CONTEXT)
      || (selected && (selected.id !== task.panelId || selected.revision !== revision))) return null;
  const { title, id } = retry.target;
  return `请在整页范围内，只调整「${title}」（${id}）所需的代码，保留其他面板、布局和统计口径，不要重写整页。\n\n${retry.text}`;
}

export function dashboardScopeError(revision: string, selected: (PanelReference & { revision: string }) | null, repair?: PreviewReport): string | null {
  if ((selected && selected.revision !== revision) || (repair && repair.revision !== revision)) {
    return '草稿已变化，请在最新预览中重新选择面板或清除修改范围后再提交。';
  }
  if (selected && repair && !repair.issues.some(issue => issue.panelId === selected.id)
      && !repair.panels.some(panel => panel.id === selected.id && panel.state === 'error')) {
    return '当前选中的面板未报告错误，请选择出错的面板或清除修改范围后再修复。';
  }
  return null;
}

export function canAutomaticallyRepair(report: PreviewReport, panelId?: string | null): boolean {
  if (panelId && !report.issues.some(issue => issue.panelId === panelId)) return false;
  return report.settled && report.issues.length > 0 && !report.issues.some(issue => /权限|未授权|登录|401|403|版本已变化|新模型|超时|没有新进度|5\d\d|不可用|连接|网络|次数超过|network|fetch|timeout|unauthor|forbidden/i.test(issue.message));
}
