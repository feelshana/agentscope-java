/**
 * Helpers for the "dashboard from datasets" page: starter questions built from the chosen
 * datasets' fields, the instruction center, and replaying a stored conversation.
 */

export interface DatasetFacts { name: string; dimensions: string[]; measures: string[]; dateFields: string[] }

/** A measure as people say it: "记录数*" → "记录数", "操作人_copy" → "操作人数". */
export function measureLabel(name: string): string {
  const plain = name.replace(/\*$/, '').trim();
  if (/_copy$/i.test(plain)) return `${plain.replace(/_copy$/i, '')}数`;
  return plain;
}

const ID_LIKE = /(^id$|_id$|ID$|编号|url|URL|链接|时间|日期|date|time|_at$)/;

/**
 * Starter questions from the fields: a daily trend when there is a date, a ranking and a share
 * by real categories. Measures are left to the assistant, which reads how existing dashboards
 * count them; the platform only names what the fields make possible.
 */
export function starterQuestions(datasets: DatasetFacts[]): string[] {
  const out = ['直接生成一版看板'];
  for (const d of datasets) {
    if (!d.measures.length) continue;
    const prefix = datasets.length > 1 ? `${d.name}：` : '';
    if (d.dateFields.length) out.push(`${prefix}每天的整体走势`);
    const categories = d.dimensions.filter(x => !d.dateFields.includes(x) && !ID_LIKE.test(x));
    if (categories[0]) out.push(`${prefix}各${categories[0]}的对比排行`);
    if (categories[1] && datasets.length === 1) out.push(`${categories[1]}的占比分布`);
  }
  if (datasets.length > 1) out.push('把各数据集的核心指标放在一起对比');
  return [...new Set(out)].slice(0, 5);
}

/** Instruction center: common changes by kind, in the spirit of Quick BI's 小Q. */
export const INSTRUCTIONS: { group: string; items: string[] }[] = [
  { group: '图表', items: ['换成折线图', '换成柱状图', '换成饼图', '只看前 5', '改成去重计数', '删除这个图'] },
  { group: '时间', items: ['趋势改成按月看', '默认看上个月', '默认看近 7 天', '这个图不受日期筛选影响'] },
  { group: '布局', items: ['加一个明细表', '把排行放到趋势前面', '改个更贴切的标题'] },
  { group: '整体', items: ['换个思路重新生成', '精简到 6 个图以内', '按业务模块分区展示'] },
];

/** Chart-level instructions only make sense with a chart picked. */
export const CHART_ONLY = new Set(['换成折线图', '换成柱状图', '换成饼图', '只看前 5', '改成去重计数', '删除这个图', '这个图不受日期筛选影响']);

/**
 * The message sent when a chart is picked. The server reads the chart id from this prefix
 * (DataEaseTurn#of) and refuses changes to anything else in that turn.
 */
export function scoped(message: string, chart?: { viewId: string; title: string } | null): string {
  return chart ? `【只改图表「${chart.title}」（图表ID ${chart.viewId}），其余保持不变】${message}` : message;
}

/** The user's words without the chart scope prefix, for display. */
export function unscoped(message: string): { text: string; chart: string | null } {
  const m = /^【只改图表「(.+?)」(?:（图表ID [\w-]+）)?，其余保持不变】/.exec(message);
  return m ? { text: message.slice(m[0].length), chart: m[1] } : { text: message, chart: null };
}

export interface StoredTurn { role: string; content: string | null; toolName: string | null }
export type ReplayLine = { role: 'user' | 'assistant' | 'tool'; text: string };

/** A stored conversation as chat lines: user words, tool steps and final replies. */
export function replay(turns: StoredTurn[], toolNames: Record<string, string>): ReplayLine[] {
  const lines: ReplayLine[] = [];
  for (const t of turns) {
    const role = (t.role || '').toUpperCase();
    if (role === 'USER' && t.content?.trim()) lines.push({ role: 'user', text: t.content });
    else if (role === 'TOOL' && t.toolName) lines.push({ role: 'tool', text: toolNames[t.toolName] || t.toolName });
    else if (role === 'ASSISTANT' && t.content?.trim()) {
      const last = lines[lines.length - 1];
      if (last?.role === 'assistant') last.text = t.content;
      else lines.push({ role: 'assistant', text: t.content });
    }
  }
  return lines;
}

/**
 * Name of the self-report project the login session is in. The id comes from the server; the
 * self-report page keeps names in localStorage as `mgwh/<n>/<projectId>/projectIdName`. Its
 * `lastProjectIdName` is only the project last opened in that page, so it is used just when it
 * is not known to belong to another id.
 */
export function selfReportProjectName(projectId: string | undefined, entries: [string, string][]): string {
  if (!projectId) return '';
  const names = entries.flatMap(([key, value]) => {
    const id = /^mgwh\/[^/]+\/([^/]+)\/projectIdName$/.exec(key)?.[1];
    return id && value ? [{ id, value }] : [];
  });
  const own = names.find(n => n.id === projectId);
  if (own) return own.value;
  const last = entries.find(([key]) => key === 'lastProjectIdName')?.[1];
  return last && !names.some(n => n.value === last) ? last : `项目 ${projectId}`;
}
