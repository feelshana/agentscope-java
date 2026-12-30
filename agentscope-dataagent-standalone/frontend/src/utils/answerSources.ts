import { mentions, rounds, unitCovers, unitScale, type Mention } from './numberTrace';
import { limitedRowsText, officialToolName, parseWrenResult, record, returnedRows } from './wrenToolPresentation';

/**
 * spec170 (ADR0173): the sources of an answer and the numbers that point at them. Everything is
 * read from this turn's tool results, so a number is tied to a source by the platform, never by
 * the model. Number matching follows the idea of auto-ontology's answer_numbers check (a written
 * number equals a result cell at its own precision, or a simple derivation of cells), written
 * anew for this app.
 */

/** How one condition of a query came about, as the receipt's grounding says. */
export interface SourceCondition { word?: string; column: string; value: string; source: string }

/** spec172: one source table of a query and its related BI report, when one is configured. */
export interface SourceTable { table: string; reportName?: string; reportId?: string; calibers: string[] }

export interface AnswerSource {
  /** 1-based number shown as the superscript. */
  id: number;
  kind: 'query' | 'companion' | 'python' | 'compute';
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
  /** The result table's name within the turn (q1, c1), which later calculations read. */
  resultName?: string;
  /** spec172: the source tables read, and assessment items filled in offline. */
  tables?: SourceTable[];
  offline?: string[];
  /** Only explicit query limits, including any passed on to a calculation via its inputs. */
  limits?: string[];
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
  /** The two cells a difference or ratio was derived from, possibly of two sources. */
  basis?: { source: number; row: number }[];
}

interface ToolLike { name: string; input?: string; result?: string }

/** A compute preview, history eviction or client-side preview limit is not a truncated query. */
function queryLimits(data: unknown, label: string, resultName?: string): string[] {
  if (!record(data) || !Array.isArray(data.rows) || data.truncated !== true) return [];
  return [`${label}${resultName ? `（${resultName}）` : ''}${limitedRowsText(returnedRows(data))}`];
}

export function truncatedResults(tools: ToolLike[]): string[] {
  // Avoid reparsing large receipts without a possible flag when the chat rerenders.
  const candidates = tools.filter(t => t.name !== 'compute' && t.result?.includes('truncated') && t.result.includes('true'));
  return [...new Set(answerSources(candidates).flatMap(s => s.limits ?? []))];
}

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

function sourceTables(value: unknown): SourceTable[] {
  if (!Array.isArray(value)) return [];
  return value.filter(record).flatMap(s => {
    const name = str(s.table);
    return name ? [{ table: name, reportName: str(s.reportName), reportId: str(s.reportId),
      calibers: Array.isArray(s.calibers) ? s.calibers.map(String) : [] }] : [];
  });
}

/** The same table read by several queries counts once, with the items of all of them. */
function mergeTables(all: SourceTable[]): SourceTable[] {
  const out = new Map<string, SourceTable>();
  for (const t of all) {
    const key = JSON.stringify([t.table, t.reportId ?? null, t.reportId ? null : t.reportName]);
    const known = out.get(key);
    out.set(key, known ? { ...known, reportName: known.reportName || t.reportName,
      calibers: [...new Set([...known.calibers, ...t.calibers])] } : t);
  }
  return [...out.values()];
}

/**
 * The source tables behind one number, or behind the whole source without one. An assessment row
 * names its item, so its number has that item's table only; an offline item has none.
 */
export function tablesBehind(source: AnswerSource, citation?: Citation, sources: AnswerSource[] = [source]):
  { tables: SourceTable[]; offline: string[] } {
  if (!citation?.basis) return rowTables(source, citation?.cell?.row);
  const read = citation.basis.flatMap(b => {
    const from = sources.find(s => s.id === b.source);
    return from ? [rowTables(from, b.row)] : [];
  });
  return { tables: mergeTables(read.flatMap(r => r.tables)), offline: [...new Set(read.flatMap(r => r.offline))] };
}

function rowTables(source: AnswerSource, row?: number): { tables: SourceTable[]; offline: string[] } {
  const all = { tables: source.tables ?? [], offline: source.offline ?? [] };
  const column = source.columns.findIndex(c => /(?:^|\.)caliber$/.test(c));
  const item = row !== undefined && column >= 0 ? source.rows[row]?.[column] : undefined;
  if (typeof item !== 'string') return all;
  if (all.offline.includes(item)) return { tables: [], offline: [item] };
  const tables = all.tables.filter(t => t.calibers.includes(item));
  return tables.length > 0 ? { tables, offline: [] } : all;
}

/** The source tables of these sources, once each and with their reports, and how many items were filled in offline. */
export function answerTables(sources: AnswerSource[]): { tables: SourceTable[]; offline: number } {
  return {
    tables: mergeTables(sources.flatMap(s => s.tables ?? [])),
    offline: new Set(sources.flatMap(s => s.offline ?? [])).size,
  };
}

/** Keep the original superscript numbers, including both inputs of a derived number. */
export function sourceCatalog(sources: AnswerSource[], citations: Citation[]): AnswerSource[] {
  const ids = new Set<number>();
  for (const c of citations) {
    if (c.source != null) ids.add(c.source);
    c.basis?.forEach(input => ids.add(input.source));
  }
  return ids.size ? sources.filter(s => ids.has(s.id))
    : sources.filter(s => s.kind === 'query' && (s.caliber || s.tables?.length || s.offline?.length || s.rows.length));
}

/** Count physical tables once even when different queries link to different reports. */
export function groupReports(tables: SourceTable[]) {
  const groups = new Map<string, SourceTable[]>();
  for (const table of tables) {
    const group = groups.get(table.table);
    if (group) group.push(table);
    else groups.set(table.table, [table]);
  }
  return Array.from(groups, ([name, items]) => ({
    name,
    reports: items.filter((t): t is SourceTable & { reportName: string } => !!t.reportName),
    count: new Set(items.flatMap(t => t.calibers)).size,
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
    if (t.name === 'compute') {
      const newline = t.result.indexOf('\n');
      let receipt: unknown;
      let data: unknown;
      try { receipt = JSON.parse(t.result.slice(0, newline < 0 ? undefined : newline).replace(/^\[COMPUTE_RECEIPT\]/, '')); } catch { /* no receipt */ }
      // The table is the line after the receipt; a note for the model may follow it.
      const body = newline < 0 ? '' : t.result.slice(newline + 1).split('\n')[0];
      try { data = body ? JSON.parse(body) : undefined; } catch { /* not a table */ }
      const purpose = record(receipt) ? str(receipt.purpose) : undefined;
      const inputs = record(receipt) && Array.isArray(receipt.inputs) ? receipt.inputs : [];
      const read = out.filter(s => s.resultName !== undefined && inputs.includes(s.resultName));
      out.push({
        id: out.length + 1, kind: 'compute', label: purpose ? `计算：${purpose}` : '计算（compute）', ...table(data),
        conditions: [], unused: [], code: record(receipt) ? str(receipt.sql) : undefined, raw: t.result,
        resultName: record(receipt) ? str(receipt.name) : undefined,
        tables: mergeTables(read.flatMap(s => s.tables ?? [])),
        offline: [...new Set(read.flatMap(s => s.offline ?? []))],
        limits: [...new Set(read.flatMap(s => s.limits ?? []))],
      });
      continue;
    }
    const tool = officialToolName(t.name, t.input);
    if (tool !== 'query_cube' && tool !== 'run_sql') continue;
    const display = parseWrenResult(t.result);
    if (display.error) continue;
    const receipt = display.receipt ?? {};
    const grounding = record(receipt.grounding) ? receipt.grounding : undefined;
    const caliber = record(receipt.caliber) ? receipt.caliber : undefined;
    const main = table(display.data);
    const tables = sourceTables(receipt.sources);
    const offline = Array.isArray(receipt.offline) ? receipt.offline.map(String) : [];
    const name = str(grounding?.table) ?? (record(receipt.args) ? str(receipt.args.cube) : undefined);
    const label = name ?? (tool === 'run_sql' ? 'SQL 查询' : '查询');
    const resultName = /\*\*结果表（平台）：\*\* (q\d+)（/.exec(t.result)?.[1];
    out.push({
      id: out.length + 1, kind: 'query', label, table: name,
      ...main, conditions: conditions(grounding),
      unused: Array.isArray(grounding?.unused) ? grounding.unused.map(String) : [],
      period: str(grounding?.period), periodBasis: str(grounding?.periodBasis), catalogPeriod: str(grounding?.catalogPeriod),
      caliber, args: receipt.args ?? (str(receipt.sql) ? { sql: receipt.sql } : undefined), raw: t.result,
      resultName, tables, offline,
      limits: queryLimits(display.data, (tables.length === 1 && tables[0].reportName) || label, resultName),
    });
    if (Array.isArray(receipt.companions))
      for (const c of receipt.companions.filter(record))
        out.push({
          id: out.length + 1, kind: 'companion', label: str(c.label) ?? '附带查询', table: name,
          ...table(c), conditions: [], unused: [], period: str(grounding?.period),
          limits: queryLimits(c, str(c.label) ?? '附带查询'),
          periodBasis: str(grounding?.periodBasis), catalogPeriod: str(grounding?.catalogPeriod), caliber, args: c.args,
          raw: t.result, tables, offline,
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

/** The cell's own value times its row unit, e.g. 6864.66 in a row whose unit is 万小时. */
interface Cell { source: AnswerSource; row: number; column: number; value: number; scale: number }

/** A row's unit column (assessment results carry `unit` per row); it does not apply to ratio columns. */
const UNIT_COLUMN = /(?:^|\.)(?:unit|value_unit|caliber_unit)$/;
const RATIO_COLUMN = /(?:rate|ratio|率|百分比)/;

/** Numbers written inside text cells, e.g. 166 of a target written as "166部". */
function textNumbers(cell: unknown): number[] {
  if (typeof cell !== 'string' || numeric(cell) !== undefined) return [];
  return [...cell.matchAll(/(?<![\d.])-?\d+(?:\.\d+)?(?![\d.])/g)].map(m => Number(m[0]));
}

/** Cells a derivation may combine: small results only, or the pairs explode. */
const MAX_DERIVED_CELLS = 40;
/** Cells the answer writes, kept for derivations; an answer rarely writes more. */
const MAX_WRITTEN_CELLS = 200;

/** Ties each number of the answer to a query cell, a conversion of cells, or a script's output. */
export function citeNumbers(answer: string, sources: AnswerSource[], question = ''): Citation[] {
  const cells: Cell[] = [];
  const texts: Cell[] = [];
  for (const s of sources)
    if (s.kind !== 'python') {
      const unitAt = s.columns.findIndex(c => UNIT_COLUMN.test(c));
      s.rows.forEach((r, row) => {
        const unit = unitAt >= 0 && typeof r[unitAt] === 'string' ? r[unitAt] as string : undefined;
        r.forEach((cell, column) => {
          const value = numeric(cell);
          const name = s.columns[column] ?? '';
          // compute renames columns, so its values keep the row unit whatever the column is called.
          const covered = s.kind === 'compute' || unitCovers(s.columns[unitAt] ?? '', name);
          const scale = unit && covered && !RATIO_COLUMN.test(name) ? unitScale(unit) : 1;
          if (value !== undefined && amount(s.columns, column, value)) cells.push({ source: s, row, column, value, scale });
          for (const v of textNumbers(cell)) texts.push({ source: s, row, column, value: v, scale: 1 });
        });
      });
    }
  if (cells.length === 0 && texts.length === 0) return [];
  const printed: { source: AnswerSource; value: number }[] = [];
  for (const s of sources)
    if (s.kind === 'python' && s.output)
      for (const m of s.output.matchAll(/-?\d+(?:\.\d+)?/g)) printed.push({ source: s, value: Number(m[0]) });
  const asked = new Set(mentions(question).map(m => m.value));
  const out: Citation[] = [];
  // Cells the answer itself writes: a change or share next to them is derived from them, however
  // large the results are (12-06 minus 12-05 of one province among hundreds of cells).
  const written: Cell[] = [];
  const later: { at: number; n: Mention }[] = [];
  for (const n of mentions(answer)) {
    if (asked.has(n.value)) continue;
    const base = { start: n.index, end: n.end, text: n.text };
    const kindOf = (c: Cell, converted: boolean): CitationKind => c.source.kind === 'compute' ? 'computation' : converted ? 'conversion' : 'query';
    // The cell as written in its own row unit, e.g. "6864.66 万小时" for 6864.66 in a 万小时 row.
    const same = cells.find(c => (n.scale === 1 || n.scale === c.scale) && rounds(n.value, n.decimals, c.value))
      ?? texts.find(c => n.scale === 1 && rounds(n.value, n.decimals, c.value) && c.value === n.value);
    if (same) {
      if (cells.includes(same)) written.push(same);
      out.push({ ...base, kind: kindOf(same, false), source: same.source.id, cell: { row: same.row, column: same.column } });
      continue;
    }
    const scaled = cells.find(c => rounds(n.value, n.decimals, (c.value * c.scale) / n.scale) || rounds(n.value, n.decimals, c.value / n.scale)
      || n.bare && rounds(n.value, n.decimals, c.value));
    if (scaled) {
      written.push(scaled);
      out.push({ ...base, kind: kindOf(scaled, n.scale !== 1), source: scaled.source.id,
        cell: { row: scaled.row, column: scaled.column }, from: String(scaled.value) });
      continue;
    }
    later.push({ at: out.length, n });
    out.push({ ...base, kind: 'unverified' });
  }
  const pool = [...new Set(written)].slice(0, MAX_WRITTEN_CELLS);
  for (const { at, n } of later) {
    const base = { start: n.index, end: n.end, text: n.text };
    const derived = derive(n.value, n.decimals, n.scale, pool, true) ?? derive(n.value, n.decimals, n.scale, cells.slice(0, MAX_DERIVED_CELLS));
    if (derived) { out[at] = { ...base, kind: 'conversion', source: derived.source, from: derived.from, basis: derived.basis }; continue; }
    const computed = printed.find(p => rounds(n.value, n.decimals, p.value) || rounds(n.value, n.decimals, p.value / n.scale));
    if (computed) out[at] = { ...base, kind: 'computation', source: computed.source.id };
  }
  return out;
}

/**
 * A difference, ratio or share of two cells written at its own precision: of one source, or of
 * any two cells the answer itself writes (`written`), e.g. the same figure of two queried days.
 */
function derive(value: number, decimals: number, scale: number, cells: Cell[], written = false): { source: number; from: string; basis: { source: number; row: number }[] } | undefined {
  for (const a of cells)
    for (const b of cells) {
      if (a === b || (!written && a.source !== b.source)) continue;
      const candidates: [number, string][] = [[a.value - b.value, `${a.value} − ${b.value}`]];
      if (b.value !== 0) candidates.push([a.value / b.value, `${a.value} ÷ ${b.value}`], [(a.value - b.value) / b.value, `(${a.value} − ${b.value}) ÷ ${b.value}`]);
      for (const [v, from] of candidates)
        if (rounds(value, decimals, v / scale) || (a.scale === b.scale && rounds(value, decimals, (v * a.scale) / scale)))
          return { source: a.source.id, from, basis: [a, b].map(c => ({ source: c.source.id, row: c.row })) };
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
