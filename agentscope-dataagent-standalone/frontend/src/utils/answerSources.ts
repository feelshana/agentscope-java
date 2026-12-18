import { mentions, rounds, unitScale } from './numberTrace';
import { parseWrenResult, record } from './wrenToolPresentation';

/**
 * spec170 (ADR0173): the sources of an answer and the numbers that point at them. Everything is
 * read from this turn's tool results, so a number is tied to a source by the platform, never by
 * the model. Number matching follows the idea of auto-ontology's answer_numbers check (a written
 * number equals a result cell at its own precision, or a simple derivation of cells), written
 * anew for this app.
 */

/** How one condition of a query came about, as the receipt's grounding says. */
export interface SourceCondition { word?: string; column: string; value: string; source: string }

export interface AnswerSource {
  /** 1-based number shown as the superscript. */
  id: number;
  kind: 'query' | 'companion' | 'python';
  label: string;
  table?: string;
  columns: string[];
  rows: unknown[][];
  conditions: SourceCondition[];
  unused: string[];
  period?: string;
  periodBasis?: string;
  catalogPeriod?: string;
  /** The receipt's caliber card, shown as is. */
  caliber?: Record<string, unknown>;
  /** Technical details: the query arguments, or the script and its output. */
  args?: unknown;
  code?: string;
  output?: string;
  /** The tool result the source was read from. */
  raw?: string;
}

/** What a number of the answer was matched to. */
export type CitationKind = 'query' | 'conversion' | 'computation' | 'unverified';

export interface Citation {
  start: number;
  end: number;
  text: string;
  kind: CitationKind;
  /** The source's id; none when unverified. */
  source?: number;
  /** The matched cell, when the number is one. */
  cell?: { row: number; column: number };
  /** The source values a conversion or derivation was made from. */
  from?: string;
}

interface ToolLike { name: string; input?: string; result?: string }

function str(v: unknown): string | undefined {
  return typeof v === 'string' && v.trim() ? v : undefined;
}

function table(data: unknown): { columns: string[]; rows: unknown[][] } {
  if (!record(data) || !Array.isArray(data.rows)) return { columns: [], rows: [] };
  const columns = Array.isArray(data.columns) ? data.columns.map(c => String(c)) : [];
  const rows = data.rows.map(r => Array.isArray(r) ? r : record(r) ? Object.values(r) : [r]);
  return { columns, rows };
}

function conditions(grounding: unknown): SourceCondition[] {
  if (!record(grounding) || !Array.isArray(grounding.conditions)) return [];
  return grounding.conditions.filter(record).map(c => ({
    word: str(c.word), column: String(c.column ?? ''), value: String(c.value ?? ''), source: String(c.source ?? ''),
  }));
}

/** Every query and script result of the turn, numbered in the order they ran. */
export function answerSources(tools: ToolLike[]): AnswerSource[] {
  const out: AnswerSource[] = [];
  for (const t of tools) {
    if (!t.result || t.result.startsWith('error:')) continue;
    if (t.name === 'run_python') {
      let code: string | undefined;
      try { const args: unknown = JSON.parse(t.input ?? ''); if (record(args)) code = str(args.code); } catch { /* not JSON */ }
      out.push({ id: out.length + 1, kind: 'python', label: '计算（run_python）', columns: [], rows: [], conditions: [], unused: [], code, output: t.result, raw: t.result });
      continue;
    }
    if (t.name !== 'query_cube' && t.name !== 'run_sql') continue;
    const display = parseWrenResult(t.result);
    if (display.error) continue;
    const receipt = display.receipt ?? {};
    const grounding = record(receipt.grounding) ? receipt.grounding : undefined;
    const caliber = record(receipt.caliber) ? receipt.caliber : undefined;
    const main = table(display.data);
    const name = str(grounding?.table) ?? (record(receipt.args) ? str(receipt.args.cube) : undefined);
    out.push({
      id: out.length + 1, kind: 'query', label: name ?? (t.name === 'run_sql' ? 'SQL 查询' : '查询'), table: name,
      ...main, conditions: conditions(grounding),
      unused: Array.isArray(grounding?.unused) ? grounding.unused.map(String) : [],
      period: str(grounding?.period), periodBasis: str(grounding?.periodBasis), catalogPeriod: str(grounding?.catalogPeriod),
      caliber, args: receipt.args ?? (str(receipt.sql) ? { sql: receipt.sql } : undefined), raw: t.result,
    });
    if (Array.isArray(receipt.companions))
      for (const c of receipt.companions.filter(record))
        out.push({
          id: out.length + 1, kind: 'companion', label: str(c.label) ?? '附带查询', table: name,
          ...table(c), conditions: [], unused: [], period: str(grounding?.period),
          periodBasis: str(grounding?.periodBasis), catalogPeriod: str(grounding?.catalogPeriod), caliber, args: c.args,
          raw: t.result,
        });
  }
  return out;
}

function numeric(cell: unknown): number | undefined {
  if (typeof cell === 'number' && Number.isFinite(cell)) return cell;
  if (typeof cell === 'string' && /^-?\d+(?:\.\d+)?$/.test(cell.trim())) return Number(cell);
  return undefined;
}

/** Codes and periods such as 20261205 or 202611 are not amounts. */
function amount(columns: string[], column: number, value: number): boolean {
  const name = columns[column] ?? '';
  if (/period|date|day|month|year|账期|日期/i.test(name)) return false;
  return !/^(?:19|20)\d{2}(?:\d{2}){0,2}$/.test(String(value));
}

interface Cell { source: AnswerSource; row: number; column: number; value: number }

/** Cells a derivation may combine: small results only, or the pairs explode. */
const MAX_DERIVED_CELLS = 40;

/** Ties each number of the answer to a query cell, a conversion of cells, or a script's output. */
export function citeNumbers(answer: string, sources: AnswerSource[], question = ''): Citation[] {
  const cells: Cell[] = [];
  for (const s of sources)
    if (s.kind !== 'python')
      s.rows.forEach((r, row) => r.forEach((cell, column) => {
        const value = numeric(cell);
        if (value !== undefined && amount(s.columns, column, value)) cells.push({ source: s, row, column, value });
      }));
  if (cells.length === 0) return [];
  const printed: { source: AnswerSource; value: number }[] = [];
  for (const s of sources)
    if (s.kind === 'python' && s.output)
      for (const m of s.output.matchAll(/-?\d+(?:\.\d+)?/g)) printed.push({ source: s, value: Number(m[0]) });
  const asked = new Set(mentions(question).map(m => m.value));
  const out: Citation[] = [];
  for (const n of mentions(answer)) {
    if (asked.has(n.value)) continue;
    const base = { start: n.index, end: n.end, text: n.text };
    const same = cells.find(c => n.scale === 1 && rounds(n.value, n.decimals, c.value));
    if (same) { out.push({ ...base, kind: 'query', source: same.source.id, cell: { row: same.row, column: same.column } }); continue; }
    const scaled = cells.find(c => rounds(n.value, n.decimals, c.value / n.scale) || n.bare && rounds(n.value, n.decimals, c.value));
    if (scaled) {
      out.push({ ...base, kind: n.scale === 1 ? 'query' : 'conversion', source: scaled.source.id,
        cell: { row: scaled.row, column: scaled.column }, from: String(scaled.value) });
      continue;
    }
    const derived = derive(n.value, n.decimals, n.scale, cells.slice(0, MAX_DERIVED_CELLS));
    if (derived) { out.push({ ...base, kind: 'conversion', source: derived.source, from: derived.from }); continue; }
    const computed = printed.find(p => rounds(n.value, n.decimals, p.value) || rounds(n.value, n.decimals, p.value / n.scale));
    if (computed) { out.push({ ...base, kind: 'computation', source: computed.source.id }); continue; }
    out.push({ ...base, kind: 'unverified' });
  }
  return out;
}

/** A difference, ratio or share of two cells of one source, written at its own precision. */
function derive(value: number, decimals: number, scale: number, cells: Cell[]): { source: number; from: string } | undefined {
  for (const a of cells)
    for (const b of cells) {
      if (a === b || a.source !== b.source) continue;
      const candidates: [number, string][] = [[a.value - b.value, `${a.value} − ${b.value}`]];
      if (b.value !== 0) candidates.push([a.value / b.value, `${a.value} ÷ ${b.value}`], [(a.value - b.value) / b.value, `(${a.value} − ${b.value}) ÷ ${b.value}`]);
      for (const [v, from] of candidates)
        if (rounds(value, decimals, v / scale)) return { source: a.source.id, from };
    }
  return undefined;
}

const SUPERSCRIPT = '⁰¹²³⁴⁵⁶⁷⁸⁹';

/** A source number as superscript digits. */
export function superscript(id: number): string {
  return String(id).split('').map(d => SUPERSCRIPT[Number(d)]).join('');
}

/** The address a citation link carries: cite://<source id>/<index> or cite://u/<index>. */
export const CITE_REF = /^cite:\/\/(u|\d+)\/(\d+)$/;

/**
 * The answer with a link after each cited number. Code spans and blocks are left alone, and a
 * number inside a link text is not cited, so the markdown keeps its shape.
 */
export function withCitations(answer: string, citations: Citation[]): string {
  const skip: [number, number][] = [];
  for (const m of answer.matchAll(/```[\s\S]*?```|`[^`\n]*`|\[[^\]\n]*\]\([^)\n]*\)/g))
    skip.push([m.index ?? 0, (m.index ?? 0) + m[0].length]);
  let out = '';
  let at = 0;
  citations.forEach((c, i) => {
    if (skip.some(([s, e]) => c.start >= s && c.start < e)) return;
    out += answer.slice(at, c.end);
    const mark = c.source === undefined ? '?' : superscript(c.source);
    out += `[${mark}](cite://${c.source ?? 'u'}/${i})`;
    at = c.end;
  });
  return out + answer.slice(at);
}

const KIND_LABEL: Record<CitationKind, string> = {
  query: '查询结果', conversion: '换算', computation: '计算', unverified: '未核对',
};

export function citationKindLabel(kind: CitationKind): string {
  return KIND_LABEL[kind];
}

/** For the source panel: the user's question split into condition words, unused words and the rest. */
export function markQuestion(question: string, source: AnswerSource): { text: string; mark?: 'condition' | 'unused' }[] {
  const words: [string, 'condition' | 'unused'][] = [
    ...source.conditions.filter(c => c.word).map(c => [c.word as string, 'condition'] as [string, 'condition']),
    ...source.unused.map(w => [w, 'unused'] as [string, 'unused']),
  ];
  words.sort((a, b) => b[0].length - a[0].length);
  const marks: ('condition' | 'unused' | undefined)[] = new Array(question.length).fill(undefined);
  for (const [w, mark] of words)
    for (let at = question.indexOf(w); at >= 0 && w; at = question.indexOf(w, at + 1))
      for (let i = at; i < at + w.length; i++) marks[i] ??= mark;
  const out: { text: string; mark?: 'condition' | 'unused' }[] = [];
  for (let i = 0; i < question.length; i++) {
    const last = out[out.length - 1];
    if (last && last.mark === marks[i]) last.text += question[i];
    else out.push({ text: question[i], mark: marks[i] });
  }
  return out;
}

/** The unit scale of a written unit, re-exported for the panel. */
export { unitScale };
