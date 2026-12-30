import type { TurnEntry } from '../api/sessions';
import type { Dashboard } from '../api/dashboards';
import type { PreviewReport } from './dashboardRuntime';

export function dashboardStatus(dashboard: Pick<Dashboard, 'revision' | 'publishedRevision' | 'canEdit'> & { deletionPending?: boolean }) {
  if (dashboard.deletionPending) return { kind: 'deleting', label: '清理待重试' };
  if (!dashboard.publishedRevision) return { kind: 'draft', label: '草稿' };
  return dashboard.canEdit && dashboard.revision !== dashboard.publishedRevision
    ? { kind: 'changed', label: '有未发布修改' } : { kind: 'published', label: '已发布' };
}

export function fileCheckLabel(dashboard: Dashboard, checking: boolean): string {
  if (checking) return '正在检查草稿文件';
  switch (dashboard.fileCheck?.status) {
    case 'CHECKING': return '正在检查草稿文件';
    case 'FAILED': return '文件检查未通过';
    case 'MODEL_CHANGED': return '分析主题模型已更新';
    case 'STALE': return '草稿已变化，需重新检查';
    default: return dashboard.verified ? '文件检查通过' : '草稿尚未检查';
  }
}

export function dashboardPublishHint(dashboard: Dashboard, busy: boolean, preview?: PreviewReport | null): string {
  if (dashboard.deletionPending) return '请先完成看板清理';
  if (dashboard.fileCheck?.status === 'MODEL_CHANGED') return '分析主题模型已更新，请先同步最新模型，再修改或发布。已发布版不受同步影响。';
  if (!dashboard.canPublish) return '需要分析主题管理权限才能发布';
  if (busy) return '请等待本轮生成完成';
  if (!dashboard.html) return '先生成看板，再进行发布';
  if (dashboard.revision === dashboard.publishedRevision) return '与已发布版一致，没有需要发布的修改';
  if (!dashboard.verified) return fileCheckLabel(dashboard, false);
  if (preview !== undefined) {
    if (preview?.revision === dashboard.revision && preview.issues.length) return '预览有错误，请修复后发布';
    if (preview?.revision !== dashboard.revision || !preview.settled) return '正在检查预览';
  }
  return '';
}

/** Preserve the original answer while folding implementation details out of the main conversation. */
export function dashboardReplyParts(text: string): { main: string; details: string } {
  const section = /^(?:#{1,4}\s*)?(?:\*\*)?(?:实现说明|技术说明|技术细节|构建说明|数据与生成说明)(?:\*\*)?\s*[:：]?\s*$/m.exec(text);
  if (section && section.index > 0) return { main: text.slice(0, section.index).trim(), details: text.slice(section.index).trim() };
  const paragraph = /\n\s*\n/.exec(text);
  if (text.length > 600 && paragraph && /`|\bSQL\b|formatter|dataagent\.|代码|\bCSS\b|JavaScript|\bHTML\b/i.test(text)) {
    return { main: text.slice(0, paragraph.index).trim(), details: text.slice(paragraph.index).trim() };
  }
  return { main: text, details: '' };
}

export type DashboardMessage = { id: string; role: 'user' | 'assistant'; text: string; timestampMs?: number; unconfirmed?: boolean; unchanged?: boolean };

/** Tool completion is not the same as successful page generation. */
export function dashboardToolProgress(type: string, tool?: string, result?: string): string | null {
  if (type === 'tool_call') return tool === 'wren_genbi' ? '正在构建或检查看板…'
    : ['write_file', 'edit_file'].includes(tool || '') ? '正在写入页面…' : '正在分析数据与指标…';
  if (type !== 'tool_result') return null;
  if (/^\s*"?Error:|参数校验失败|执行失败/i.test(result || '')) return '本次工具执行未成功，助手正在处理…';
  return ['write_file', 'edit_file'].includes(tool || '') ? '页面已写入，正在继续检查…' : '正在继续处理…';
}

export function dashboardErrorText(error: unknown): string {
  const message = error instanceof Error ? error.message : String(error || '操作失败，请重试');
  return /ServiceUnavailable|status\s*503|服务暂时不可用/i.test(message)
    ? '模型服务暂时不可用，本轮尚未完成，请稍后重试。' : message;
}

/** Tool reasoning stays in generation status; keep the last answer of each persisted turn. */
export function dashboardMessages(history: TurnEntry[]): DashboardMessage[] {
  const result: DashboardMessage[] = [];
  let answer = -1;
  for (const turn of history) {
    if (turn.id?.startsWith('__compaction_summary__:') || turn.id === '__compaction_summary__') continue;
    if (turn.role.toUpperCase() === 'USER') {
      result.push({ id: turn.id, role: 'user', text: turn.content || '', ...(turn.timestampMs ? { timestampMs: turn.timestampMs } : {}) }); answer = -1;
    } else if (turn.role.toUpperCase() === 'ASSISTANT' && turn.content?.trim()) {
      const message: DashboardMessage = { id: turn.id, role: 'assistant', text: dashboardErrorText(turn.content), ...(turn.timestampMs ? { timestampMs: turn.timestampMs } : {}) };
      if (answer < 0) { answer = result.length; result.push(message); }
      else result[answer] = message;
    }
  }
  return result;
}

export interface DashboardBridgeMessage { kind: 'host-ready' | 'runtime-error' | 'query' | 'thumbnail' | 'panel-state' | 'panel-select'; channel?: string; id?: number; sql?: string; warning?: string; error?: string; image?: string; panelId?: string; title?: string; state?: string }

export function dashboardThumbnailValid(image: unknown): image is string {
  return typeof image === 'string' && image.length < 450000 && /^data:image\/png;base64,[A-Za-z0-9+/]+=*$/.test(image);
}

/** Only messages from this preview's exact window and channel may reach authenticated APIs. */
export function dashboardBridgeMessage(event: Pick<MessageEvent, 'source' | 'data'>,
  source: MessageEventSource | null | undefined, channel: string): DashboardBridgeMessage | null {
  if (!source || event.source !== source || !event.data || typeof event.data !== 'object') return null;
  const data = event.data as Record<string, unknown>;
  if (data.kind === 'host-ready') return { kind: 'host-ready' };
  if (data.channel !== channel) return null;
  if (data.kind === 'thumbnail') return dashboardThumbnailValid(data.image) ? { kind: 'thumbnail', image: data.image } : null;
  const panelId = typeof data.panelId === 'string' && /^[a-zA-Z0-9_-]{1,80}$/.test(data.panelId) ? data.panelId : undefined;
  if (data.kind === 'panel-state' || data.kind === 'panel-select') {
    if (!panelId || typeof data.title !== 'string' || data.title.length > 120) return null;
    if (data.kind === 'panel-select') return { kind: 'panel-select', panelId, title: data.title };
    if (!['pending', 'loading', 'ready', 'empty', 'error'].includes(String(data.state))) return null;
    return { kind: 'panel-state', panelId, title: data.title, state: String(data.state), warning: String(data.warning || '').slice(0, 180), error: String(data.error || '').slice(0, 300) };
  }
  if (data.kind === 'runtime-error') return { kind: 'runtime-error', error: String(data.error || '页面运行错误').slice(0, 300) };
  if (data.kind !== 'query' || !Number.isSafeInteger(data.id) || (data.id as number) < 1
    || typeof data.sql !== 'string' || !data.sql.trim() || data.sql.length > 20000) return null;
  if (data.panelId !== undefined && !panelId) return null;
  return { kind: 'query', id: data.id as number, sql: data.sql, ...(panelId ? { panelId } : {}) };
}
