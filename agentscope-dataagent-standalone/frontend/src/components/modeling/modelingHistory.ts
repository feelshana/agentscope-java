import type { HitlToolCall, TurnPurpose } from '../../api/chat';
import type { TurnEntry } from '../../api/sessions';
import type { ConfirmationDecision } from '../../api/draftReview';
import type { CoachConversationTurn } from '../../api/modelingQuestions';
import { coachReceipt } from './queryCoachScope';

const CONFIRMATION_PROMPT = '我确定了以下口径，请整理后写入草稿：指标定义、默认过滤、术语写入 knowledge/rules/，'
  + '字段含义写入对应模型的列描述，确定建立的关系写入 relationships.yml；涉及已有口径清单（calibers/）中的口径、指标或统计范围取值的，只改对应清单，不写进规则或列描述；'
  + '不要再次向我确认这些内容，完成后用一两行说明更新了哪些口径。\n';

export function confirmationRequest(decisions: ConfirmationDecision[]): string {
  return CONFIRMATION_PROMPT + decisions.map((d, i) => `${i + 1}. 问题：${d.question}\n   我的确定：${d.answer}`).join('\n');
}

export function confirmationReceipt(text: string): ConfirmationDecision[] | undefined {
  if (!text.startsWith(CONFIRMATION_PROMPT)) return undefined;
  const rows = text.slice(CONFIRMATION_PROMPT.length).split(/(?:^|\n)\d+\. 问题：/).slice(1);
  const decisions = rows.map(row => {
    const separator = '\n   我的确定：';
    const split = row.indexOf(separator);
    return { question: row.slice(0, split).trim(), answer: split < 0 ? '' : row.slice(split + separator.length).trim() };
  });
  return decisions.length && decisions.every(d => d.question && d.answer) ? decisions : undefined;
}

export interface ToolFrame {
  id: string;
  name: string;
  callId?: string;
  input?: string;
  result?: string;
  state: 'running' | 'waiting' | 'done' | 'failed' | 'rejected' | 'unrecorded';
}

export type Segment = { kind: 'text'; text: string } | { kind: 'tool'; frame: ToolFrame };

export interface PendingHitl {
  replyId: string;
  toolCalls: HitlToolCall[];
}

export interface IntentSummary {
  badge: string;
  summary: string;
  scope?: string;
  details?: string[];
}

export interface PanelMessage {
  id: string;
  role: 'user' | 'assistant';
  segments: Segment[];
  pending?: boolean;
  hitl?: PendingHitl;
  startedAt?: string;
  confirmation?: ConfirmationDecision[];
  questionId?: string;
  intent?: IntentSummary;
  purpose?: TurnPurpose;
  caliberModel?: string;
  /** Original payload sent to the agent when a turn needs retry. */
  rawPrompt?: string;
}

function extractNumberedItems(text: string): string[] {
  const items: string[] = [];
  for (const match of text.matchAll(/(?:^|\n)\d+\.\s*(?:\[ID:\s*[^\]]+\]\s*)?([^\n]+)/g)) {
    const line = match[1].trim();
    if (line) items.push(line);
  }
  return items;
}

/**
 * Translates platform-generated orchestrator prompts into concise human-readable intent chips so
 * internal tool instructions (read_file, wren_cli dry-plan, knowledge/questions/<ID>.yml, etc.)
 * never render verbatim as user chat bubbles.
 */
export function summarizePlatformPrompt(content: string): {
  text: string; intent?: IntentSummary; questionId?: string; purpose?: TurnPurpose; caliberModel?: string;
} {
  const trimmed = content.trim();
  const coach = coachReceipt(trimmed);
  if (coach) {
    return {
      text: coach.label,
      questionId: coach.id,
      intent: { badge: '问数优化', summary: coach.label },
    };
  }
  if (trimmed.startsWith('请加载官方 Wren 技能，按官方 Auto-pilot')) {
    return { text: '开始自动建模', purpose: 'auto', intent: { badge: '自动建模', summary: '开始自动建模' } };
  }
  if (trimmed.includes('请以"问数优化"的方式分析以下常用问题') || trimmed.startsWith('请为以下业务问题逐题生成 SQL 并写入试问文件')) {
    const questions = extractNumberedItems(trimmed);
    const summary = questions.length === 1
      ? `分析业务问题：${questions[0]}`
      : questions.length > 1
        ? `分析 ${questions.length} 道业务问题`
        : '分析业务问题并检查口径与 SQL';
    return {
      text: summary,
      intent: { badge: '问数优化', summary, details: questions.length > 1 ? questions : undefined },
    };
  }
  if (trimmed.startsWith('请按以下已批准的建模方案写入草稿')) {
    const items = extractNumberedItems(trimmed);
    const summary = items.length ? `应用已批准的建模方案（${items.length} 项）` : '应用已批准的建模方案';
    return {
      text: summary,
      intent: { badge: '应用方案', summary, details: items.length ? items : undefined },
    };
  }
  if (trimmed.startsWith('业务文档有变化：')) {
    const body = trimmed.slice('业务文档有变化：'.length).split(/。文档位于\s*raw\/docs\//)[0].trim();
    const summary = body ? `同步业务文档变更：${body}` : '同步业务文档变更到模型';
    return { text: summary, purpose: 'document', intent: { badge: '同步文档', summary } };
  }
  if (trimmed.startsWith('建模人员调整了表 ')) {
    const head = trimmed.split('草稿模型已按此更新')[0].trim().replace(/[；;。]+$/, '');
    const summary = head || '按新字段重新建模';
    return { text: summary, intent: { badge: '字段调整', summary } };
  }
  const scoped = /^当前(公共视图|业务文档|数据表)：([^\n]+)[\s\S]*?\n用户要求：([\s\S]+)$/.exec(trimmed);
  if (scoped) {
    const kind = scoped[1];
    let name = scoped[2].trim();
    try { const parsed: unknown = JSON.parse(name); if (typeof parsed === 'string') name = parsed; } catch { /* keep raw */ }
    const userAsk = scoped[3].trim();
    return {
      text: userAsk,
      intent: { badge: `${kind}核对`, scope: `${kind} · ${name}`, summary: userAsk },
    };
  }
  if (trimmed.startsWith('请建设语义资产。需求或已有 SQL 如下：\n')) {
    const need = trimmed.slice('请建设语义资产。需求或已有 SQL 如下：\n'.length).trim();
    const first = need.split(/\r?\n/)[0].slice(0, 80);
    const summary = first ? `起草公共视图：${first}` : '起草公共视图';
    return { text: summary, intent: { badge: '起草视图', summary } };
  }
  const caliber = /^请按业务文档(.+?)(?:更新模型|为模型)\s+([^\s]+)\s+/.exec(trimmed);
  if (caliber) {
    const updating = trimmed.includes('更新模型');
    const what = trimmed.includes('明细声明') ? '明细声明' : '口径清单';
    const summary = updating ? `按文档更新 ${caliber[2]} 的${what}` : `为 ${caliber[2]} 起草${what}`;
    return { text: summary, purpose: 'caliber', caliberModel: caliber[2], intent: { badge: '口径起草', summary } };
  }
  return { text: content };
}

export function recentCoachTurns(messages: PanelMessage[], questionId: string): CoachConversationTurn[] {
  const turns: CoachConversationTurn[] = [];
  const text = (message: PanelMessage) => message.segments
    .flatMap(segment => segment.kind === 'text' ? [segment.text] : []).join('\n').slice(0, 800);
  for (let i = messages.length - 1; i > 0 && turns.length < 2; i--) {
    const reply = messages[i];
    const user = messages[i - 1];
    if (reply.role === 'assistant' && reply.questionId === questionId && !reply.pending && user.role === 'user') {
      turns.push({ user: text(user), assistant: text(reply) });
    }
  }
  return turns.reverse();
}

export function restoreModelingHistory(entries: TurnEntry[], hitl?: PendingHitl): PanelMessage[] {
  const messages: PanelMessage[] = [];
  let user: TurnEntry | undefined;
  let reply: PanelMessage | undefined;
  let calls: ToolFrame[] = [];

  for (const entry of entries) {
    if (entry.role === 'USER') {
      user = entry;
      reply = undefined;
      calls = [];
      const content = entry.content ?? '';
      if (content.trim()) {
        const confirmation = confirmationReceipt(content);
        const summarized = confirmation ? { text: content } : summarizePlatformPrompt(content);
        messages.push({
          id: entry.id,
          role: 'user',
          confirmation,
          intent: summarized.intent,
          purpose: summarized.purpose,
          caliberModel: summarized.caliberModel,
          rawPrompt: content,
          segments: [{ kind: 'text', text: summarized.text }],
        });
      }
      continue;
    }
    const narration = entry.role === 'ASSISTANT' ? entry.content : null;
    const tool = entry.role === 'TOOL' ? entry.toolName : null;
    if (!narration?.trim() && !tool) continue;
    if (!reply) {
      reply = { id: entry.id, role: 'assistant', segments: [], questionId: coachReceipt(user?.content ?? '')?.id };
      messages.push(reply);
    }
    if (narration?.trim()) reply.segments.push({ kind: 'text', text: narration });
    if (!tool) continue;

    const result = entry.toolResult ?? undefined;
    if (result !== undefined) {
      const call = [...calls].reverse().find(frame => frame.state === 'unrecorded' &&
        (entry.toolCallId && frame.callId ? frame.callId === entry.toolCallId : frame.name === tool));
      if (call) {
        call.result = result;
        call.state = result.startsWith('error') ? 'failed' : 'done';
        continue;
      }
    }
    const frame: ToolFrame = {
      id: entry.id, name: tool, callId: entry.toolCallId ?? undefined, input: entry.toolInput ?? undefined, result,
      state: result === undefined ? 'unrecorded' : result.startsWith('error') ? 'failed' : 'done',
    };
    reply.segments.push({ kind: 'tool', frame });
    calls.push(frame);
  }

  if (hitl) {
    if (!reply) {
      reply = { id: `restored-${hitl.replyId}`, role: 'assistant', segments: [] };
      messages.push(reply);
    }
    reply.hitl = hitl;
    const waiting = new Set(hitl.toolCalls.map(call => call.id));
    for (const frame of calls) {
      if (frame.callId && waiting.has(frame.callId) && frame.state === 'unrecorded') frame.state = 'waiting';
    }
  }
  // The draft endpoint filters by a lower time bound only. It can restore the latest turn's
  // unpublished changes, but cannot reliably attribute newer writes to older replies.
  if (reply && user && user.timestampMs > 0) reply.startedAt = new Date(user.timestampMs).toISOString();
  return messages;
}
