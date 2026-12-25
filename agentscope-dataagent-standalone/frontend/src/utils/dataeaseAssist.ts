/**
 * Helpers for the "dashboard from datasets" page: replaying a stored conversation and naming the
 * self-report project.
 */

/** The user's words without the chart prefix that conversations before spec176 carry, for display. */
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
