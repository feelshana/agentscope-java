import { parseWrenResult, record } from './wrenToolPresentation';

/**
 * spec158 C: checks the numbers of an answer against this turn's query results. A number that
 * equals a result scaled by 10^4 or 10^8 (but not the result itself) is a likely unit slip, e.g.
 * 284089.04 stored in 万 written as "28.41 万". Only a hint below the answer: nothing is changed
 * or blocked, and numbers computed by run_python count as sourced.
 */
export interface NumberSlip { text: string; source: string; factor: number }

const SCALE: [string, number][] = [['万亿', 1e12], ['亿', 1e8], ['万', 1e4], ['%', 0.01]];

/** Multiplier of a unit text such as 万, 万户, 亿元 or %; 1 for plain counts. */
export function unitScale(unit: string | undefined): number {
  const u = (unit ?? '').trim();
  for (const [prefix, scale] of SCALE) if (u.startsWith(prefix)) return scale;
  return 1;
}

interface Source { value: number; unit?: string }

/** Columns holding a row's display unit, e.g. `unit` of assessment results or `caliber_unit`. */
/** A row unit (spec159 assessment results carry `unit` per row) does not apply to ratio columns. */
const RATIO_COLUMN = /(?:rate|ratio)$/;
const UNIT_COLUMN = /(?:^|\.)(?:unit|value_unit|caliber_unit)$/;
const CONVERTED_UNIT = /(?:^|\.)(?:value_unit|caliber_unit)$/;
const CONVERTED_VALUE = /(?:^|\.)(?:unit_value|caliber_value)$/;

/**
 * Whether a row's unit column describes a value column. `value_unit` names the unit of the converted
 * `unit_value` only: the stored measure beside it (22955349 人 in a 万户 row) keeps its own unit.
 */
export function unitCovers(unitColumn: string, column: string): boolean {
  return !CONVERTED_UNIT.test(unitColumn) || CONVERTED_VALUE.test(column);
}

function numeric(cell: unknown): number | undefined {
  if (typeof cell === 'number' && Number.isFinite(cell)) return cell;
  // Text measures ("284089.04") count; codes and periods without a decimal point do not.
  if (typeof cell === 'string' && /^-?\d+\.\d+$/.test(cell.trim())) return Number(cell);
  return undefined;
}

function querySources(result: string): Source[] {
  const display = parseWrenResult(result);
  const data = display.data;
  if (display.error || !record(data) || !Array.isArray(data.rows)) return [];
  const computed = result.startsWith('[COMPUTE_RECEIPT]');
  const card = display.receipt?.caliber;
  const units = new Map<string, string>();
  if (record(card) && Array.isArray(card.calibers))
    for (const c of card.calibers)
      if (record(c) && typeof c.name === 'string' && typeof c.unit === 'string') units.set(c.name, c.unit);
  const only = new Set(units.values()).size === 1 ? [...units.values()][0] : undefined;
  const columns = Array.isArray(data.columns) ? data.columns.map(c => String(c)) : [];
  const out: Source[] = [];
  for (const row of data.rows) {
    const cells = Array.isArray(row) ? row : record(row) ? Object.values(row) : [];
    const keys = Array.isArray(row) ? columns : record(row) ? Object.keys(row) : [];
    const at = keys.findIndex(k => UNIT_COLUMN.test(k));
    const rowUnit = at >= 0 && typeof cells[at] === 'string' && cells[at] ? cells[at] as string : undefined;
    const named = cells.find(c => typeof c === 'string' && units.has(c));
    const cardUnit = typeof named === 'string' ? units.get(named) : only;
    cells.forEach((cell, i) => {
      const value = numeric(cell);
      const ratio = rowUnit !== undefined && RATIO_COLUMN.test(keys[i] ?? '');
      if (value === undefined) return;
      const covered = rowUnit !== undefined && unitCovers(keys[at], keys[i] ?? '');
      out.push({ value, unit: ratio ? undefined : covered ? rowUnit : cardUnit });
      // compute renames columns, so a value beside value_unit may be in that unit or not: accept both.
      if (computed && rowUnit !== undefined && !covered && !ratio) out.push({ value, unit: rowUnit });
    });
  }
  return out;
}

const NUMBER = /(?<![\w.])(-?\d{1,3}(?:,\d{3})+(?:\.\d+)?|-?\d+(?:\.\d+)?)\s*(万亿|亿|万|%)?(?!\d)/g;
const NOT_AMOUNT = /^\s*(?:年|月|日|号|期|季度|个月|天|周|月份|点|时|:|：\d)/;

/** `bare`: no unit word follows, e.g. a table cell whose header says （万户）. */
export interface Mention { text: string; value: number; scale: number; decimals: number; bare: boolean; index: number; end: number }

export function mentions(answer: string): Mention[] {
  const out: Mention[] = [];
  for (const m of answer.matchAll(NUMBER)) {
    const raw = m[1].replace(/,/g, '');
    const after = answer.slice((m.index ?? 0) + m[0].length);
    const before = answer.slice(Math.max(0, (m.index ?? 0) - 1), m.index ?? 0);
    if (!m[2] && NOT_AMOUNT.test(after)) continue;
    if (/[QqVv第]/.test(before)) continue;
    // Years, months and day codes such as 2026, 202610 or 20261001.
    if (!m[2] && /^(?:19|20)\d{2}(?:\d{2}){0,2}$/.test(raw)) continue;
    // Fewer than three significant digits match too many results by chance.
    if (raw.replace(/^-?0*\.?0*/, '').replace('.', '').length < 3) continue;
    out.push({
      text: m[0].trim(), value: Number(raw), scale: unitScale(m[2]),
      decimals: raw.includes('.') ? raw.length - raw.indexOf('.') - 1 : 0,
      bare: !m[2] && !/^\s*\p{L}/u.test(after),
      index: m.index ?? 0, end: (m.index ?? 0) + m[0].trimEnd().length,
    });
  }
  return out;
}

/** Whether a written number is the value rounded to the written precision. */
export function rounds(written: number, decimals: number, value: number): boolean {
  return Math.abs(written - value) <= 0.5 * 10 ** -decimals * (1 + 1e-9) + Math.abs(value) * 1e-12;
}

/** Numbers printed by run_python, so values it computed are not reported as unsourced. */
function pythonNumbers(results: string[]): number[] {
  const out: number[] = [];
  for (const r of results) for (const m of r.matchAll(/-?\d+(?:\.\d+)?/g)) out.push(Number(m[0]));
  return out;
}

export function numberSlips(answer: string, queries: (string | undefined)[], python: (string | undefined)[] = []): NumberSlip[] {
  const sources = queries.flatMap(r => (r ? querySources(r) : []));
  if (!answer || sources.length === 0) return [];
  const printed = pythonNumbers(python.filter((r): r is string => !!r));
  // Units a table header names, e.g. "在订会员数（万人）", apply to its bare cells.
  const headers = [...answer.matchAll(/[（(]\s*(万亿|亿|万)/g)].map(m => unitScale(m[1]));
  const out: NumberSlip[] = [];
  for (const n of mentions(answer)) {
    if (printed.some(p => rounds(n.value, n.decimals, p))) continue;
    // The written amount in the source's own unit, e.g. "28.41万" read against a 万 column.
    // A bare number may be written in the source's own unit, which the table header then names.
    const correct = sources.some(s => rounds(n.value, n.decimals, (s.value * unitScale(s.unit)) / n.scale)
      || (n.bare && (rounds(n.value, n.decimals, s.value)
        || headers.some(h => rounds(n.value, n.decimals, (s.value * unitScale(s.unit)) / h)))));
    if (correct) continue;
    for (const s of sources) {
      const expected = (s.value * unitScale(s.unit)) / n.scale;
      const factor = [1e4, 1e8, 1e-4, 1e-8].find(f => rounds(n.value, n.decimals, expected / f));
      if (factor) {
        out.push({ text: n.text, source: `${s.value}${s.unit ? `（单位：${s.unit}）` : ''}`, factor: factor >= 1 ? factor : 1 / factor });
        break;
      }
    }
  }
  return out;
}

const TIMES: Record<number, string> = { 10000: '1万', 100000000: '1亿' };

export function slipText(slips: NumberSlip[]): string {
  return slips.slice(0, 3).map(s => `「${s.text}」与取数结果 ${s.source}相差${TIMES[s.factor] ?? s.factor}倍`).join('；')
    + (slips.length > 3 ? ` 等 ${slips.length} 处` : '') + '，单位疑似换算错误，请以取数结果为准。';
}
