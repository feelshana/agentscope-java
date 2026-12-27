/**
 * spec117 业务规则: rules stay Markdown bullets under `## ` sections of knowledge/rules/*.md (the
 * only source of truth). The page writes fixed sentence shapes and reads them back into columns;
 * a bullet outside the shapes keeps its raw text and stays editable.
 */

export type RuleKind = 'filter' | 'term' | 'canonical' | 'other';

export interface RuleSection {
  /** The `## ` heading as written in the file. */
  heading: string;
  label: string;
  kind: RuleKind;
  /** Headings the official usage skill routes to (see SemanticContextPanel). */
  official: boolean;
  hint: string;
}

export interface FilterFields { scope: string; condition: string; exception: string }
export interface TermFields { term: string; synonyms: string[]; meaning: string }
export interface CanonicalFields { scope: string; target: string }

export interface RuleItem {
  path: string;
  /** The bullet's line number in its current file, when parsed from a snapshot. */
  line?: number;
  /** null for bullets written before any `## ` heading. */
  heading: string | null;
  /** The bullet text exactly as the backend matches it (continuation lines joined by \n). */
  text: string;
  kind: RuleKind;
  filter?: FilterFields;
  term?: TermFields;
  canonical?: CanonicalFields;
}

export const SECTIONS: RuleSection[] = [
  { heading: 'Default filters', label: '默认过滤', kind: 'filter', official: true, hint: '统计时默认排除或只保留哪些记录；用户明确要求时可以放开' },
  { heading: 'Naming conventions', label: '术语', kind: 'term', official: true, hint: '业务说法对应哪张表、字段或条件' },
  { heading: 'Canonical tables', label: '指定取数表', kind: 'canonical', official: true, hint: '某类问题固定从哪张表或视图取数，例如：统计会员消费时默认用"客户订单明细"视图，不再自己拼表' },
  { heading: 'Metrics', label: '指标口径', kind: 'other', official: true, hint: '核心指标的计算方式与统计口径' },
  { heading: 'External identifiers', label: '外部编码', kind: 'other', official: true, hint: '外部系统编码与本地字段的对应' },
  { heading: 'Currency', label: '货币', kind: 'other', official: true, hint: '金额的币种与单位' },
];
const BY_HEADING = new Map(SECTIONS.map(s => [s.heading, s]));

/** spec157 (ADR0158): in a caliber knowledge base rules hold only question routes and terms. */
const CALIBER_KB_SECTIONS: Record<string, { label: string; hint: string }> = {
  'Canonical tables': { label: '问题路由', hint: '用户问到某些说法时查哪张表、取哪些指标，例如：问“会员活跃”时查会员规模表，并列展示订购数和全场景订购数' },
  'Naming conventions': { label: '术语', hint: '业务说法指什么，例如：“入端”指全场景订购；“省侧发展”指渠道取值为省侧渠道' },
};

/**
 * The sections a rules page offers. A caliber knowledge base keeps row conditions, measures and scope
 * in its caliber lists, so it offers only question routes and terms; another section still shows
 * while it holds rules, so nothing written is hidden.
 */
export function sectionsFor(caliberKb: boolean, present: ReadonlySet<string> = new Set()): RuleSection[] {
  if (!caliberKb) return SECTIONS;
  const kept = SECTIONS.filter(s => CALIBER_KB_SECTIONS[s.heading] || present.has(s.heading))
    .map(s => CALIBER_KB_SECTIONS[s.heading] ? { ...s, ...CALIBER_KB_SECTIONS[s.heading] } : s);
  return [...kept.filter(s => s.heading === 'Canonical tables'), ...kept.filter(s => s.heading !== 'Canonical tables')];
}

export interface CatalogTable { name: string; title: string; body: string }
/** The model's table catalog split for reading: its tables, and the text every question also gets. */
export function splitCatalog(text: string): { tables: CatalogTable[]; rest: string } {
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const start = lines.indexOf('# 表目录');
  if (start < 0) return { tables: [], rest: text.trim() };
  const next = lines.findIndex((line, i) => i > start && line.startsWith('# '));
  const end = next < 0 ? lines.length : next;
  const [, ...sections] = lines.slice(start + 1, end).join('\n').split(/^## /m);
  return {
    tables: sections.map(section => {
      const [heading, ...body] = section.split('\n');
      const named = /^([^（]+)（(.*)）$/.exec(heading.trim());
      return { name: named?.[1] ?? heading.trim(), title: named?.[2] ?? '', body: body.join('\n').trim() };
    }),
    rest: [...lines.slice(0, start), ...lines.slice(end)].join('\n').trim(),
  };
}
export const sectionOf = (heading: string | null): RuleSection | null => heading ? BY_HEADING.get(heading.trim()) ?? null : null;
export const ruleKey = (rule: RuleItem) => JSON.stringify([rule.path, rule.heading, rule.text]);
export const ruleTitle = (rule: RuleItem) => rule.filter?.scope ?? rule.term?.term ?? rule.canonical?.scope;
/** Platform-generated caliber index (spec156), never edited as a rule; questions read the table catalog instead. */
export const CALIBER_RULES_FILE = 'knowledge/rules/calibers.md';
/** Hand-written rule files shown on the rules page; the generated caliber index is not one. */
export const isRuleFile = (path: string) => /^knowledge\/rules\/[^/]+\.md$/.test(path) && path !== CALIBER_RULES_FILE;
export const rulePath = (section: RuleSection | null) => section?.kind === 'term' ? 'knowledge/rules/naming.md' : 'knowledge/rules/general.md';

/** A display-only index. The suffix of a raw rule is kept separate from its opening words. */
export const RULE_WORKSPACE_ANCHOR_LIMIT = 32;
const STRIP_EDGE_PUNCT = /^[\s、，,。；;：:！？!?·—\-•*`"'“”‘’]+|[\s、，,。；;：:！？!?·—\-•*`]+$/g;
const cleanDisplayChunk = (value: string) => value.replace(/\*\*([^*]+)\*\*/g, '$1').replace(STRIP_EDGE_PUNCT, '').trim();

export function ruleIndex(rule: RuleItem, limit = 20): { anchor: string; summary: string } {
  const title = ruleTitle(rule);
  if (title) return { anchor: title, summary: rule.filter?.condition ?? rule.term?.meaning ?? rule.canonical?.target ?? '' };
  const text = rule.text.trim();
  const namedTerm = rule.kind === 'term' ? /^【[^】]+】/.exec(text)?.[0] : undefined;
  const opening = (namedTerm ?? text.split(/[、，,。；;：:！？!?\n]/, 1)[0]).trim();
  const anchor = Array.from(opening).slice(0, limit).join('');
  return { anchor: anchor || (rule.line ? `第 ${rule.line} 行` : '规则原文'), summary: text.slice(anchor.length).trimStart() };
}

export function ruleWorkspaceTitle(rule: RuleItem) {
  const clip = (value: string) => {
    const chars = Array.from(value);
    if (chars.length <= RULE_WORKSPACE_ANCHOR_LIMIT) return value;
    let cut = chars.slice(0, RULE_WORKSPACE_ANCHOR_LIMIT - 1).join('').replace(/[、，,：:（(【\[/\s]+$/, '');
    const lastOpen = Math.max(cut.lastIndexOf('（'), cut.lastIndexOf('('));
    const lastClose = Math.max(cut.lastIndexOf('）'), cut.lastIndexOf(')'));
    if (lastOpen > lastClose && lastOpen >= 6) cut = cut.slice(0, lastOpen).trim();
    return `${cut}…`;
  };
  const structured = ruleTitle(rule);
  if (structured) {
    const cleanHead = cleanDisplayChunk(structured) || structured;
    if (Array.from(cleanHead).length >= 10) return clip(cleanHead);
    const detail = cleanDisplayChunk(rule.filter?.condition ?? rule.term?.meaning ?? rule.canonical?.target ?? '');
    return clip(detail ? `${cleanHead} · ${detail}` : cleanHead);
  }
  const firstLine = rule.text.trim().split('\n')[0] ?? '';
  const firstSentence = cleanDisplayChunk(firstLine.split(/[。；;！？!?]/, 1)[0] ?? firstLine);
  if (!firstSentence) return rule.line ? `第 ${rule.line} 行` : '规则原文';
  return clip(firstSentence);
}

/** Only replace the delimiters of a legacy term when the normalized sentence round-trips exactly. */
export function normalizeLegacyTerm(path: string, heading: string | null, value: string): RuleItem | undefined {
  if (sectionOf(heading)?.kind !== 'term') return;
  const match = /^【([^】"\r\n]+)】\s*[=＝]\s*(.+)$/u.exec(value.trim());
  if (!match || !match[1].trim() || !match[2].trim()) return;
  const candidate = `"${match[1]}" = ${match[2]}`;
  const rule = readRule(path, heading, candidate);
  return rule.term && termText(rule.term) === candidate ? rule : undefined;
}

const isBullet = (line: string) => line.startsWith('- ') || line.startsWith('* ');
const isContinuation = (line: string) => line.startsWith('  ') && line.trim() !== '';

/** Same reading as DraftItemService#bulletText, so `text` round-trips as `original`. */
export function parseRuleFile(path: string, content: string): RuleItem[] {
  const out: RuleItem[] = [];
  const lines = content.split('\n').map(l => l.replace(/\r$/, ''));
  let heading: string | null = null;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    const h = /^##\s+(.+?)\s*$/.exec(line);
    if (h) { heading = h[1]; continue; }
    if (/^#\s/.test(line)) continue;
    if (!isBullet(line)) continue;
    const lineNumber = i + 1;
    const parts = [line.slice(2).trim()];
    while (i + 1 < lines.length && isContinuation(lines[i + 1])) parts.push(lines[++i].trim());
    out.push({ ...readRule(path, heading, parts.join('\n')), line: lineNumber });
  }
  return out;
}

const FILTER = /^统计「(.+?)」时：([\s\S]+?)(?:（例外：([\s\S]+?)）)?[。.]?$/;
const CANONICAL = /^统计「(.+?)」时默认使用\s*([\s\S]+?)[。.]?$/;
// Mirrors BusinessTermService.ENTRY (spec100): "术语"（同义词："甲"、"乙"）= 解释
const TERM = /^"([^"]+)"\s*(?:[（(]\s*同义词\s*[:：]\s*([^）)]*)[）)])?\s*[=＝]\s*([\s\S]+)$/;

export function readRule(path: string, heading: string | null, text: string): RuleItem {
  const section = sectionOf(heading);
  const kind: RuleKind = section?.kind ?? 'other';
  const item: RuleItem = { path, heading, text, kind };
  if (kind === 'filter') {
    const m = FILTER.exec(text);
    if (m) item.filter = { scope: m[1].trim(), condition: m[2].trim(), exception: (m[3] ?? '').trim() };
  } else if (kind === 'term') {
    const m = TERM.exec(text);
    if (m) {
      const quoted = [...(m[2] ?? '').matchAll(/"([^"]+)"/g)].map(q => q[1].trim());
      const synonyms = quoted.length ? quoted : splitList(m[2] ?? '');
      item.term = { term: m[1].trim(), synonyms, meaning: m[3].trim() };
    }
  } else if (kind === 'canonical') {
    const m = CANONICAL.exec(text);
    if (m) item.canonical = { scope: m[1].trim(), target: m[2].trim() };
  }
  return item;
}

export const splitList = (raw: string) => [...new Set(raw.split(/[,，、;；\n]/).map(s => s.replace(/"/g, '').trim()).filter(Boolean))];

const oneLine = (value: string) => value.replace(/\s*\n\s*/g, ' ').trim();

export function filterText(f: FilterFields) {
  const exception = oneLine(f.exception);
  return `统计「${oneLine(f.scope)}」时：${oneLine(f.condition)}${exception ? `（例外：${exception}）` : ''}`;
}
export function termText(t: TermFields) {
  const synonyms = t.synonyms.map(s => s.replace(/"/g, '').trim()).filter(s => s && s !== t.term.trim());
  return `"${oneLine(t.term).replace(/"/g, '')}"${synonyms.length ? `（同义词：${synonyms.map(s => `"${s}"`).join('、')}）= ` : ' = '}${oneLine(t.meaning)}`;
}
export function canonicalText(c: CanonicalFields) {
  return `统计「${oneLine(c.scope)}」时默认使用 ${oneLine(c.target)}`;
}

/** A short single line for lists. */
export function ruleSummary(rule: RuleItem) {
  if (rule.filter) return `${rule.filter.scope}：${rule.filter.condition}`;
  if (rule.term) return `"${rule.term.term}" = ${rule.term.meaning}`;
  if (rule.canonical) return `${rule.canonical.scope} → ${rule.canonical.target}`;
  return rule.text.split('\n')[0];
}

/** Matches a previous version only by unchanged text or a unique structured title in that section. */
export function publishedRuleVersion(rule: RuleItem, current: RuleItem[], published: RuleItem[]): RuleItem | undefined {
  const file = published.filter(item => item.path === rule.path);
  const unchanged = file.find(item => item.heading === rule.heading && item.text === rule.text);
  if (unchanged) return unchanged;
  const moved = file.filter(item => item.text === rule.text);
  if (moved.length === 1 && current.filter(item => item.path === rule.path && item.text === rule.text).length === 1) return moved[0];
  const title = ruleTitle(rule);
  if (!title) return undefined;
  const matches = (item: RuleItem) => item.path === rule.path && item.heading === rule.heading && ruleTitle(item) === title;
  const earlier = file.filter(matches);
  return earlier.length === 1 && current.filter(matches).length === 1 ? earlier[0] : undefined;
}

export function mentionsRuleIdentifier(text: string, identifier: string): boolean {
  if (!text.includes(identifier)) return false;
  const escaped = identifier.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const word = /^[\x00-\x7F]+$/.test(identifier) ? 'a-zA-Z0-9_' : '\\p{L}\\p{N}_';
  return new RegExp(`(^|[^${word}.])${escaped}($|[^${word}])`, 'u').test(text);
}

/**
 * Fields a rule mentions: every `模型.字段` that exists, plus bare column names that belong to
 * exactly one model (so `region` alone still counts, `id` shared by many does not).
 */
export function ruleRefs(text: string, models: { name: string; columns: { name: string }[] }[]): string[] {
  const refs = new Set<string>();
  const owners = new Map<string, string[]>();
  for (const m of models) for (const c of m.columns) owners.set(c.name, [...(owners.get(c.name) ?? []), m.name]);
  for (const m of models) {
    for (const c of m.columns) {
      const qualified = `${m.name}.${c.name}`;
      if (mentionsRuleIdentifier(text, qualified)) refs.add(qualified);
    }
  }
  for (const [column, list] of owners) {
    if (list.length !== 1 || column.length < 3) continue;
    if (mentionsRuleIdentifier(text, column)) refs.add(`${list[0]}.${column}`);
  }
  return [...refs];
}

/** `模型.字段` written in a rule that no draft model has; shown under 需要处理. */
export function brokenRefs(text: string, models: { name: string; columns: { name: string }[] }[]): string[] {
  const out: string[] = [];
  for (const m of models) {
    for (const hit of text.matchAll(new RegExp(`${m.name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\.([\\p{L}\\p{N}_]+)`, 'gu'))) {
      if (!m.columns.some(c => c.name === hit[1])) out.push(`${m.name}.${hit[1]}`);
    }
  }
  return [...new Set(out)];
}
