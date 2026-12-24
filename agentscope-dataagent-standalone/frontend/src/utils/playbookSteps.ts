/**
 * spec171 P3: the checklist of an analysis playbook, as the platform returns it from
 * open_playbook and playbook_step (`[PLAYBOOK_STEPS]{json}` on its own line). The latest result
 * of each playbook is its current state.
 */

export type PlaybookStepStatus = 'pending' | 'done' | 'skipped';

export interface PlaybookStep {
  step: number;
  text: string;
  status: PlaybookStepStatus;
  results?: string[];
  note?: string;
}

export interface PlaybookChecklist {
  title: string;
  steps: PlaybookStep[];
}

export const PLAYBOOK_TOOLS = new Set(['open_playbook', 'playbook_step']);
const MARK = '[PLAYBOOK_STEPS]';

/** The tool result as plain text: JSON string wrappers and MCP text contents are opened. */
function plain(result: string): string {
  let text = result;
  for (let i = 0; i < 3; i++) {
    try {
      const parsed: unknown = JSON.parse(text);
      if (typeof parsed === 'string') { text = parsed; continue; }
      if (Array.isArray(parsed)) {
        text = parsed.map(part => (part && typeof part === 'object' && typeof (part as { text?: unknown }).text === 'string')
          ? (part as { text: string }).text : '').join('\n');
        continue;
      }
    } catch { /* already plain */ }
    break;
  }
  return text;
}

/** The checklist a tool result carries, or null. */
export function parseChecklist(result: string | undefined): PlaybookChecklist | null {
  if (!result || !result.includes(MARK)) return null;
  const line = plain(result).split(/\r?\n/).find(l => l.startsWith(MARK));
  if (!line) return null;
  try {
    const parsed = JSON.parse(line.slice(MARK.length)) as PlaybookChecklist;
    if (!parsed || typeof parsed.title !== 'string' || !Array.isArray(parsed.steps)) return null;
    return parsed;
  } catch { return null; }
}

/** The current checklist of each playbook opened in a turn, in the order first opened. */
export function playbookChecklists(tools: { name: string; result?: string }[]): PlaybookChecklist[] {
  const byTitle = new Map<string, PlaybookChecklist>();
  for (const tool of tools) {
    if (!PLAYBOOK_TOOLS.has(tool.name)) continue;
    const checklist = parseChecklist(tool.result);
    if (checklist) byTitle.set(checklist.title, checklist);
  }
  return [...byTitle.values()];
}
