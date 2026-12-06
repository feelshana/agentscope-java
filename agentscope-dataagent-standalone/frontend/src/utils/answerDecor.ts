/**
 * Presentation helpers for query answers: assessment states become badges, completion rates in
 * a "完成率" column get a small bar, and a leading "📌 结论" quote becomes the summary card.
 * Pure functions so they can be tested without React.
 */

export type StatusTone = 'met' | 'unmet' | 'running-met' | 'running-unmet' | 'none' | 'offline';

export interface StatusBadge {
  status: string;
  tone: StatusTone;
  icon: string;
}

// Longest first, so 进行中·暂未达标 is not read as 未达标 and 平台无数据 not as 无数据.
const STATUSES: readonly StatusBadge[] = [
  { status: '进行中·暂未达标', tone: 'running-unmet', icon: '◔' },
  { status: '进行中·暂达标', tone: 'running-met', icon: '◔' },
  { status: '平台无数据', tone: 'offline', icon: 'ⓘ' },
  { status: '未达标', tone: 'unmet', icon: '✕' },
  { status: '已达标', tone: 'met', icon: '✓' },
  { status: '无数据', tone: 'none', icon: '–' },
];

const STATUS_PATTERN = new RegExp(`(${STATUSES.map(s => s.status).join('|')})`, 'g');

/** The badge for text that is exactly a state, ignoring spaces and a leading emoji the model may add. */
export function statusOf(text: string): StatusBadge | null {
  const t = text.replace(/^[\s✅❌⚠️⭕🟢🔴🟡⚪️]+/u, '').trim();
  return STATUSES.find(s => s.status === t) ?? null;
}

/** Splits a table cell into plain text and states, e.g. "已达标（已到2期）". */
export function splitStatuses(text: string): Array<string | StatusBadge> {
  if (!STATUS_PATTERN.test(text)) return [text];
  STATUS_PATTERN.lastIndex = 0;
  return text.split(STATUS_PATTERN).filter(Boolean).map(part => STATUSES.find(s => s.status === part) ?? part);
}

/** A rate written as a percentage, e.g. "102.2%"; null for anything else. */
export function percentOf(text: string): number | null {
  const m = /^\s*(-?\d+(?:\.\d+)?)\s*%\s*$/.exec(text);
  return m ? Number(m[1]) : null;
}

/** Columns whose percentages are completion against a target and get a bar. */
export function isRateColumn(header: string | undefined): boolean {
  return !!header && /完成率|达成率|完成度/.test(header);
}

/** Whether a quote is the answer's summary: it starts with 📌 or 结论. */
export function isSummary(text: string): boolean {
  return /^\s*(📌|\**\s*(结论|总结|核心结论))/u.test(text);
}

/** Plain text of rendered children when they are only strings or numbers. */
export function plainText(children: unknown): string | null {
  if (typeof children === 'string' || typeof children === 'number') return String(children);
  if (Array.isArray(children) && children.every(c => typeof c === 'string' || typeof c === 'number')) return children.join('');
  return null;
}

interface HastNode {
  type: string;
  tagName?: string;
  value?: string;
  properties?: Record<string, unknown>;
  children?: HastNode[];
}

function textOf(node: HastNode): string {
  if (node.type === 'text') return node.value ?? '';
  return (node.children ?? []).map(textOf).join('');
}

function elements(node: HastNode, tag: string): HastNode[] {
  const out: HastNode[] = [];
  const walk = (n: HastNode) => {
    if (n.type === 'element' && n.tagName === tag) out.push(n);
    (n.children ?? []).forEach(walk);
  };
  walk(node);
  return out;
}

/** Rehype plugin: each body cell carries its column header as data-col. */
export function rehypeColumns() {
  return (tree: HastNode) => {
    for (const table of elements(tree, 'table')) {
      const headers = elements(table, 'th').map(textOf);
      for (const body of elements(table, 'tbody'))
        for (const row of elements(body, 'tr'))
          elements(row, 'td').forEach((cell, i) => {
            if (headers[i]) cell.properties = { ...(cell.properties ?? {}), dataCol: headers[i] };
          });
    }
  };
}
