import { modelingPath } from '../pages/configure/knowledgeWorkspaceRoutes';

export interface DashboardHandoffPayload {
  type: 'dashboard_handoff';
  groupId?: string;
  groupName?: string;
  title: string;
  prompt: string;
  highlights?: string[];
}

export interface ModelingHandoffPayload {
  type: 'modeling_handoff';
  groupId: string;
  groupName?: string;
  kbMode: 'CALIBER' | 'NORMAL';
  canManage: boolean;
  target: 'calibers' | 'rules';
  issueSummary: string;
}

export type QueryGuidancePayload = DashboardHandoffPayload | ModelingHandoffPayload;

function parseJsonObject(raw?: string): Record<string, unknown> | null {
  if (!raw || raw.startsWith('error:')) return null;
  try {
    let parsed: unknown = JSON.parse(raw);
    if (typeof parsed === 'string') parsed = JSON.parse(parsed);
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    /* ignore non-JSON output */
  }
  return null;
}

export function parseGuidancePayload(toolName: string, result?: string): QueryGuidancePayload | null {
  const normalized = toolName.toLowerCase();
  if (!normalized.includes('suggest_dashboard') && !normalized.includes('suggest_modeling_update')) {
    return null;
  }
  const obj = parseJsonObject(result);
  if (!obj) return null;
  if (obj.type === 'dashboard_handoff') {
    const title = typeof obj.title === 'string' && obj.title.trim() ? obj.title.trim() : '数据分析看板';
    const prompt = typeof obj.prompt === 'string' && obj.prompt.trim() ? obj.prompt.trim() : title;
    const highlights = Array.isArray(obj.highlights)
      ? obj.highlights.filter((item): item is string => typeof item === 'string' && item.trim().length > 0).map(item => item.trim())
      : undefined;
    return {
      type: 'dashboard_handoff',
      groupId: typeof obj.groupId === 'string' && obj.groupId.trim() ? obj.groupId.trim() : undefined,
      groupName: typeof obj.groupName === 'string' && obj.groupName.trim() ? obj.groupName.trim() : undefined,
      title,
      prompt,
      highlights: highlights?.length ? highlights : undefined,
    };
  }
  if (obj.type === 'modeling_handoff' && typeof obj.groupId === 'string' && obj.groupId.trim()) {
    const kbMode = obj.kbMode === 'CALIBER' ? 'CALIBER' : 'NORMAL';
    const target = kbMode === 'CALIBER' || obj.target === 'calibers' ? 'calibers' : 'rules';
    return {
      type: 'modeling_handoff',
      groupId: obj.groupId.trim(),
      groupName: typeof obj.groupName === 'string' && obj.groupName.trim() ? obj.groupName.trim() : undefined,
      kbMode,
      canManage: obj.canManage === true,
      target,
      issueSummary: typeof obj.issueSummary === 'string' && obj.issueSummary.trim()
        ? obj.issueSummary.trim()
        : '当前分析主题的口径或业务规则需核对补充后再查询。',
    };
  }
  return null;
}

export function dashboardCreateHref(payload: DashboardHandoffPayload): string {
  const params = new URLSearchParams({ create: '1' });
  if (payload.groupId) params.set('groupId', payload.groupId);
  if (payload.title.trim()) params.set('title', payload.title.trim());
  if (payload.prompt.trim()) params.set('prompt', payload.prompt.trim());
  return `/dashboards?${params.toString()}`;
}

export interface ModelingHandoffLinks {
  primaryLabel: string;
  primaryHref: string;
  chatLabel: string;
  chatHref: string;
}

export function formatModelingChatPrefill(payload: ModelingHandoffPayload, userQuestion?: string): string {
  const scope = payload.kbMode === 'CALIBER' || payload.target === 'calibers' ? '口径配置' : '业务规则';
  const lines = [`问数时遇到${scope}问题，请帮我核对并调整：${payload.issueSummary}`];
  if (userQuestion && userQuestion.trim()) {
    lines.push(`原提问：${userQuestion.trim().slice(0, 160)}`);
  }
  lines.push('我的处理意见是：');
  return lines.join('\n');
}

export function modelingHandoffLinks(payload: ModelingHandoffPayload, userQuestion?: string): ModelingHandoffLinks | null {
  if (!payload.canManage || !payload.groupId) return null;
  const base = modelingPath(payload.groupId);
  const promptQuery = `&prompt=${encodeURIComponent(formatModelingChatPrefill(payload, userQuestion))}`;
  if (payload.kbMode === 'CALIBER' || payload.target === 'calibers') {
    return {
      primaryLabel: '前往「口径」核对修改',
      primaryHref: `${base}?asset=calibers&mode=board`,
      chatLabel: '打开建模对话',
      chatHref: `${base}?asset=calibers&mode=chat${promptQuery}`,
    };
  }
  return {
    primaryLabel: '前往「业务规则」修改',
    primaryHref: `${base}?asset=semantic&view=rules&mode=board`,
    chatLabel: '打开建模对话',
    chatHref: `${base}?asset=semantic&mode=chat${promptQuery}`,
  };
}

export function formatModelingFeedbackText(payload: ModelingHandoffPayload, userQuestion?: string): string {
  const lines = [
    '【知识库口径/规则补充反馈】',
    `知识库：${payload.groupName || payload.groupId}`,
  ];
  if (userQuestion && userQuestion.trim()) {
    lines.push(`提问内容：${userQuestion.trim()}`);
  }
  lines.push(`待核对项：${payload.issueSummary}`);
  return lines.join('\n');
}

export interface DashboardCreatePrefill {
  open: boolean;
  groupId: string;
  title: string;
  prompt: string;
}

export function parseDashboardCreateSearch(params: URLSearchParams): DashboardCreatePrefill {
  if (params.get('create') !== '1') {
    return { open: false, groupId: '', title: '', prompt: '' };
  }
  return {
    open: true,
    groupId: params.get('groupId')?.trim() ?? '',
    title: (params.get('title')?.trim() ?? '').slice(0, 80),
    prompt: (params.get('prompt')?.trim() ?? '').slice(0, 12000),
  };
}
