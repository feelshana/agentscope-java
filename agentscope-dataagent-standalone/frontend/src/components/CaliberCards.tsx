import { parseWrenResult, record } from '../utils/wrenToolPresentation';

/** spec158 C: one caliber a query on a caliber Cube read, as its receipt names it. */
export interface CaliberCardItem {
  name: string;
  subject: string;
  condition?: string;
  unit?: string;
  note?: string;
  system?: string;
  pending?: string;
  document?: string;
  periods: string[];
  scopes: string[];
  version?: number;
}

function text(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() ? value : undefined;
}

/** Calibers read by this answer's queries, once each; periods and scopes of repeated reads merge. */
export function caliberCards(results: (string | undefined)[]): CaliberCardItem[] {
  const out = new Map<string, CaliberCardItem>();
  for (const result of results) {
    if (!result || !result.includes('"caliber":{')) continue;
    const card = parseWrenResult(result).receipt?.caliber;
    if (!record(card) || !Array.isArray(card.calibers)) continue;
    const period = text(card.period);
    const scopes = Array.isArray(card.scopes)
      ? card.scopes.filter(record).map(s => `${text(s.label) ?? ''}：${text(s.value) ?? ''}`)
      : [];
    for (const c of card.calibers) {
      if (!record(c) || !text(c.name)) continue;
      const key = `${text(card.list) ?? ''}#${String(c.name)}`;
      const item = out.get(key) ?? {
        name: String(c.name), subject: text(card.subject) ?? '',
        condition: text(c.condition), unit: text(c.unit), note: text(c.note), system: text(c.system),
        pending: text(c.pending), document: text(c.document), periods: [], scopes: [],
        version: typeof card.version === 'number' ? card.version : undefined,
      };
      if (period && !item.periods.includes(period)) item.periods.push(period);
      for (const s of scopes) if (!item.scopes.includes(s)) item.scopes.push(s);
      out.set(key, item);
    }
  }
  return [...out.values()];
}

const ROW = { display: 'flex', gap: 8, lineHeight: 1.6 } as const;
const KEY = { color: 'var(--da-text-muted)', whiteSpace: 'nowrap', minWidth: 56 } as const;

function Line({ k, v }: { k: string; v?: string }) {
  return v ? <div style={ROW}><span style={KEY}>{k}</span><span style={{ overflowWrap: 'anywhere' }}>{v}</span></div> : null;
}

/** One caliber's definition: what was counted, in which unit, against which target. */
export function CaliberCard({ item }: { item: CaliberCardItem }) {
  return <div className="da-caliber-card" style={{ padding: '6px 0', borderTop: '1px solid var(--da-border, #eee)' }}>
    <div style={{ fontWeight: 600 }}>{item.name}{item.unit ? `（单位：${item.unit}）` : ''}
      <span style={{ fontWeight: 400, color: 'var(--da-text-muted)', marginLeft: 8 }}>{item.subject}{item.system ? ` · ${item.system}` : ''}</span></div>
    <Line k="取数条件" v={item.condition} />
    <Line k="账期" v={item.periods.join('；')} />
    <Line k="范围" v={item.scopes.join('；')} />
    <Line k="说明" v={item.note} />
    <Line k="待确认" v={item.pending} />
    <Line k="出处" v={[item.document, item.version !== undefined ? `发布版本 v${item.version}` : undefined].filter(Boolean).join(' · ')} />
  </div>;
}

/** spec158 C: the calibers behind an answer, collapsed below it. */
export default function CaliberCards({ items }: { items: CaliberCardItem[] }) {
  if (items.length === 0) return null;
  return <details className="da-web-sources da-caliber-cards">
    <summary>本次取数口径（{items.length}）</summary>
    <div style={{ marginTop: 4 }}>{items.map(i => <CaliberCard key={`${i.subject}#${i.name}`} item={i} />)}</div>
  </details>;
}
