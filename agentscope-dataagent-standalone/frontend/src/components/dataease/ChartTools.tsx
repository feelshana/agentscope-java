import { ReactNode, useEffect, useRef, useState } from 'react';
import {
  AidName, ChartPaint, ChartUpdate, DataEaseLooks, DeChartData, OutlineBlock, OutlineEdit, OutlineField, OutlineItem, OutlineMeasure, PageTheme, TrendCells,
} from '../../api/dataease';
import { DUAL, TREND, partColor, partsOf } from '../../utils/deChart';
import { WordKey, chartWords, copyOf, counted, moreWords, mostMeasures, recount, sharing } from '../../utils/chartWords';
import {
  COMPARES, GRANULARITY, TimeKey, aggChoices, chartIcon, compareWhy, granularityWhy, isDated, isDays, isTable, kindsFor, limitChoices, measureChoices, measureKey, neighbour, plainType,
  sortSetting, splitChoices, timeChange, timeOf, trendCompares, trendValues, valuesText,
} from '../../utils/dataeaseOutline';
import { Peek, canPeekType, pageColors } from '../../utils/pagePeek';
import { Conditions, Marks } from './ChartParts';
import { Choice, InlineText } from './controls';
import Icon, { DesIconName } from './DesIcon';
import Popover from './Popover';

export type ToolKey = WordKey | 'type' | 'color' | 'mark' | 'more';
export interface Tool { key: ToolKey; at?: number }
export const toolId = (t: Tool) => `${t.key}${t.at ?? ''}`;
const isOpen = (open: Tool | null, t: Tool) => !!open && toolId(open) === toolId(t);

/** Which buttons mean something for a chart. */
function buttonsFor(item: OutlineItem): ToolKey[] {
  const type = plainType(item.type);
  return [...(type === TREND ? [] : ['type' as const]), ...(isTable(type) ? [] : ['color' as const]), ...(type === TREND || type.startsWith('pie') ? [] : ['mark' as const]), 'more'];
}
const BUTTONS: Record<string, { label: string; icon: DesIconName }> = {
  type: { label: '图型', icon: 'bars' }, color: { label: '颜色', icon: 'drop' }, mark: { label: '标注', icon: 'mark' }, more: { label: '更多', icon: 'more' },
};

/** The buttons at the top right of the picked chart. */
export function ChartButtons({ item, off, open, onOpen }: { item: OutlineItem; off: boolean; open: Tool | null; onOpen: (t: Tool | null) => void }) {
  return (
    <div className="des-tools-row" role="toolbar" aria-label={`改「${item.title}」`}>
      {buttonsFor(item).map(key => {
        const on = isOpen(open, { key });
        const { label, icon } = BUTTONS[key];
        return <button key={key} type="button" data-tool={key} className={on ? 'is-on' : ''} disabled={off} aria-expanded={on} title={label} aria-label={label} onClick={() => onOpen(on ? null : { key })}><Icon name={icon} size={14} /><span>{label}</span></button>;
      })}
    </div>
  );
}

/** What the chart shows, in one sentence; on the picked chart its words are buttons. */
export function ChartSentence({ item, block, filterOn, cells, picked, off, open, onOpen }: {
  item: OutlineItem; block: OutlineBlock; filterOn: boolean; cells: TrendCells | null; picked: boolean; off: boolean; open: Tool | null; onOpen: (t: Tool | null) => void;
}) {
  const groups = chartWords(item, block, filterOn, cells?.compares);
  if (!picked) {
    const text = groups.map(g => g.filter(w => !w.quiet).reduce((s, w, i, all) => s + (i && all[i - 1].key && w.key ? '、' : i ? ' ' : '') + w.text, '')).filter(Boolean).join(' · ');
    return <p className="des-words" title={text}>{text}</p>;
  }
  const more = moreWords(item, block, filterOn, compareWhy(item, block));
  return (
    <div className="des-words is-open" role="group" aria-label="这张图看什么，点一个词就能改">
      {groups.flat().map((w, i) => {
        if (!w.key) return <span key={i}>{w.text}</span>;
        const tool: Tool = { key: w.key, at: w.at };
        const on = isOpen(open, tool);
        return <button key={i} type="button" data-tool={toolId(tool)} className={on ? 'is-on' : ''} disabled={off} aria-expanded={on} title={w.text} onClick={() => onOpen(on ? null : tool)}>{w.text}</button>;
      })}
      {(more.length > 0 || item.type === 'indicator') && <button type="button" data-tool="plus" className={`is-plus ${isOpen(open, { key: 'plus' }) ? 'is-on' : ''}`} disabled={off} aria-expanded={isOpen(open, { key: 'plus' })} aria-label="再加条件" title="再看一个数、拆开看、只看一部分、排序、时间" onClick={() => onOpen(isOpen(open, { key: 'plus' }) ? null : { key: 'plus' })}><Icon name="plus" size={12} /></button>}
    </div>
  );
}

type Change = Omit<ChartUpdate, 'id'>;
export interface ToolProps {
  item: OutlineItem; block: OutlineBlock; items: OutlineItem[]; chart: DeChartData | undefined;
  /** Why the chart cannot have each mark; null until that is known. */
  aids: Record<AidName, string | null> | null;
  /** What its numbers can be compared with, if it is an indicator trend. */
  cells: TrendCells | null;
  looks: DataEaseLooks | null; theme: PageTheme; palette?: string;
  filterOn: boolean; built: boolean; off: boolean; turn: number;
  onOpen: (t: Tool | null) => void; onPeek: (p: Peek | null) => void;
  /** stay: the box stays open for the next choice of the same kind. held: what was looked at is shown until the change is there. */
  onEdit: (e: OutlineEdit, options?: { stay?: boolean; held?: Peek }) => void;
  onRename: () => void;
}

/** One choice of a list; why: what is in the way. */
function Option({ on, why, off, icon, note, danger, peek, onPeek, onClick, children }: {
  on?: boolean; why?: string | null; off: boolean; icon?: DesIconName; note?: string; danger?: boolean; peek?: Peek | null; onPeek?: (p: Peek | null) => void; onClick: () => void; children: ReactNode;
}) {
  const show = () => { if (peek && !off && !on) onPeek?.(peek); };
  const hide = () => { if (peek) onPeek?.(null); };
  return (
    <button type="button" className={`des-opt ${on ? 'is-on' : ''} ${danger ? 'is-danger' : ''}`} aria-pressed={on} disabled={off || !!why} title={why ?? undefined}
      onClick={onClick} onPointerEnter={show} onPointerLeave={hide} onFocus={show} onBlur={hide}>
      {icon && <Icon name={icon} size={15} />}<span>{children}</span>{(why || note) && <small>{why ?? note}</small>}
    </button>
  );
}

const bare = (name: string) => name.replace(/\*$/, '');

/** Fields that can be added up or counted; a long list can be searched. */
function FieldList({ block, used, now, off, onPick }: { block: OutlineBlock; used: string[]; now?: string; off: boolean; onPick: (f: OutlineField) => void }) {
  const [q, setQ] = useState('');
  const { measures, counted: dims } = measureChoices(block);
  const free = (list: OutlineField[]) => list.filter(f => (f.name === now || !used.includes(f.name)) && f.name.toLowerCase().includes(q.trim().toLowerCase()));
  const options = (list: OutlineField[]) => list.map(f => <Option key={f.name} on={f.name === now} off={off} onClick={() => f.name !== now && onPick(f)}>{bare(f.name)}</Option>);
  const people = free(dims);
  return <>
    {measures.length + dims.length > 12 && <input type="text" value={q} placeholder="搜字段" aria-label="搜字段" onChange={e => setQ(e.target.value)} />}
    <div className="des-opts">{options(free(measures))}{people.length > 0 && <h5>数有多少个不同的</h5>}{options(people)}{!free(measures).length && !people.length && <p>没有这个字段</p>}</div>
  </>;
}

const fresh = (f: OutlineField): OutlineMeasure => ({ field: f.name, ...(f.fixed ? {} : { agg: f.agg }) });

function MeasurePop({ p, at, set }: { p: ToolProps; at: number; set: (c: Change, stay?: boolean) => void }) {
  const { item, block, items, off } = p;
  const m = item.measures[at];
  if (!m) return null;
  const { measures, counted: dims } = measureChoices(block);
  const field = [...measures, ...dims].find(f => f.name === m.field);
  const aggs = aggChoices(field);
  const many = sharing(items, item, m).length;
  const others = item.measures.filter((_, i) => i !== at);
  return <>
    {aggs.length > 1 && <>
      <h5>这个数怎么算{many > 1 ? `（${many} 张图在用，会一起改）` : ''}</h5>
      <div className="des-opts">{aggs.map(a => <Option key={a} on={a === m.agg} off={off} onClick={() => a !== m.agg && p.onEdit(recount(items, item, m, a))}>{counted(m.field, a)}</Option>)}</div>
    </>}
    <h5>{item.type === DUAL ? (at ? '右轴（线）看哪个数' : '左轴（柱子）看哪个数') : '换一个数'}</h5>
    <FieldList block={block} used={item.measures.map(x => x.field)} now={m.field} off={off} onPick={f => set({ measures: item.measures.map((x, i) => (i === at ? { ...fresh(f), ...(m.compare ? { compare: m.compare } : {}) } : x)) })} />
    {others.length > 0 && item.type !== DUAL && <Option danger off={off} icon="close" onClick={() => set({ measures: others })}>不看{bare(measureKey(m))}</Option>}
  </>;
}

/** The numbers an indicator trend shows, each with the way it is counted. */
function MeasuresPop({ p, set }: { p: ToolProps; set: (c: Change, stay?: boolean) => void }) {
  const { item, block, off } = p;
  const { measures, counted: dims } = measureChoices(block);
  const all = [...measures, ...dims];
  const most = mostMeasures(item);
  const has = (name: string) => item.measures.some(m => m.field === name);
  // What it shows comes first, so that it can be seen without scrolling.
  const list = [...item.measures.map(m => all.find(f => f.name === m.field) ?? { name: m.field, agg: m.agg ?? 'sum', number: true, id: false, ratio: false, fixed: !m.agg }), ...all.filter(f => !has(f.name))];
  return <>
    <h5>放哪些数，最多 {most} 个</h5>
    <div className="des-opts">
      {list.map(f => {
        const on = has(f.name);
        const m = item.measures.find(x => x.field === f.name);
        const aggs = aggChoices(f);
        return (
          <div key={f.name} className="des-tick">
            <label><input type="checkbox" checked={on} disabled={off || (on ? item.measures.length < 2 : item.measures.length >= most)} onChange={() => set({ measures: on ? item.measures.filter(x => x.field !== f.name) : [...item.measures, fresh(f)] }, true)} /><span title={f.name}>{bare(f.name)}</span></label>
            {m && aggs.length > 1 && <select value={m.agg ?? ''} disabled={off} aria-label={`${f.name}怎么算`} onChange={e => p.onEdit(recount(p.items, item, m, e.target.value), { stay: true })}>{!aggs.includes(m.agg ?? '') && <option value={m.agg ?? ''}>{counted(m.field, m.agg)}</option>}{aggs.map(a => <option key={a} value={a}>{counted(f.name, a)}</option>)}</select>}
          </div>
        );
      })}
    </div>
  </>;
}

function GroupPop({ p, set }: { p: ToolProps; set: (c: Change, stay?: boolean) => void }) {
  const { item, block, off } = p;
  const dated = isDated(item, block);
  const dates = block.dimensions.filter(d => d.date);
  const dims = item.type === TREND || isTable(item.type) ? [] : block.dimensions.filter(d => !d.date && d.name !== item.series);
  const day = dated ? item.dimensions[0] : block.dateField ?? dates[0]?.name;
  // A change against the period before means nothing between categories.
  const plain = item.measures.some(m => m.compare) ? { measures: item.measures.map(({ compare: _c, ...m }) => m) } : {};
  const byDay = (granularity: string): Change => (dated ? { granularity } : { dimensions: [day!], granularity, ...(item.type === 'indicator' ? { type: 'area' } : item.series || plainType(item.type) === 'bar' ? {} : { type: 'area' }) });
  const byName = (name: string): Change => ({
    dimensions: [name], ...plain,
    ...(item.series ? { type: 'bar-stack', series: item.series } : dated && plainType(item.type) !== 'bar' || item.type === 'indicator' ? { type: 'bar-horizontal' } : {}),
  });
  return <>
    {dates.length > 0 && <>
      <h5>看走势</h5>
      <div className="des-opts">{GRANULARITY.map(([v, label]) => <Option key={v} on={dated && item.granularity === v} why={granularityWhy(v, item, block)} off={off} onClick={() => !(dated && item.granularity === v) && set(byDay(v))}>{label}</Option>)}</div>
      {dated && dates.length > 1 && !isTable(item.type) && <><h5>按哪个日期</h5><div className="des-opts">{dates.map(d => <Option key={d.name} on={d.name === day} off={off} onClick={() => d.name !== day && set({ dimensions: [d.name] })}>{d.name}</Option>)}</div></>}
    </>}
    {dims.length > 0 && <>
      <h5>分类对比</h5>
      <div className="des-opts">{dims.map(d => <Option key={d.name} on={!dated && item.dimensions[0] === d.name} off={off} note={d.values !== null ? `${valuesText(d.values)}${d.sparse ? '，多数为空' : ''}` : undefined} onClick={() => (dated || item.dimensions[0] !== d.name) && set(byName(d.name))}>{d.name}</Option>)}</div>
    </>}
  </>;
}

const TIMES: [TimeKey, string][] = [['page', '跟着页面的时间'], ['7', '固定近 7 天'], ['30', '固定近 30 天'], ['all', '固定看全部时间']];

function WordPop({ tool, p, set }: { tool: Tool; p: ToolProps; set: (c: Change, stay?: boolean) => void }) {
  const { item, block, off, filterOn, cells } = p;
  switch (tool.key) {
    case 'measure': return <MeasurePop p={p} at={tool.at ?? 0} set={set} />;
    case 'measures': return <MeasuresPop p={p} set={set} />;
    case 'group': return <GroupPop p={p} set={set} />;
    case 'another': return <><h5>再看哪个数</h5><FieldList block={block} used={item.measures.map(m => m.field)} off={off} onPick={f => set({ measures: [...item.measures, fresh(f)] })} /></>;
    case 'filter': return <Conditions key={item.id} item={item} block={block} off={off} onChange={filter => set({ filter })} />;
    case 'value': {
      const value = item.trend?.value ?? 'latest';
      return <div className="des-opts">{trendValues(item, filterOn).map(v => <Option key={v.value} on={v.value === value} off={off} note={v.value === 'total' ? '不能再对比' : undefined} onClick={() => v.value !== value && set({ value: v.value })}>{v.label}</Option>)}</div>;
    }
    case 'compares':
      return !cells ? <p><span className="des-dot" /> 正在看能和什么比…</p> : <>
        <h5>和什么比，最多 {cells.most} 个</h5>
        <div className="des-opts">{cells.compares.map(c => {
          const on = !!item.trend?.compares.includes(c.kind);
          return <label key={c.kind} className="des-tick" title={c.why}><input type="checkbox" checked={on} disabled={off || !!c.why && !on || !on && (item.trend?.compares.length ?? 0) >= cells.most} onChange={() => set({ compares: trendCompares(item, c.kind, cells) }, true)} /><span>{c.label}</span>{c.why && <small>{c.why}</small>}</label>;
        })}</div>
      </>;
    case 'change': {
      const why = compareWhy(item, block) ?? null;
      return <>
        {item.measures.map((m, i) => <div key={`${m.field}-${i}`}>
          <h5>{bare(measureKey(m))}</h5>
          <div className="des-seg">{COMPARES.map(([v, label]) => <Choice key={v} on={(m.compare ?? '') === v} why={v ? why : null} disabled={off}
            onClick={() => (m.compare ?? '') !== v && set({ measures: item.measures.map((x, at) => (at === i ? { field: x.field, agg: x.agg, compare: (v || undefined) as OutlineMeasure['compare'] } : x)) }, true)}>{label}</Choice>)}</div>
        </div>)}
        {why && <p>{why}</p>}
      </>;
    }
    case 'columns': return <>
      <h5>{item.type === 'table-info' ? '列出哪些列' : '按哪些列分组'}</h5>
      <div className="des-opts">{[...item.dimensions, ...block.dimensions.map(d => d.name).filter(n => !item.dimensions.includes(n))].map(name => {
        const on = item.dimensions.includes(name);
        return <label key={name} className="des-tick"><input type="checkbox" checked={on} disabled={off || on && item.dimensions.length === 1} onChange={() => set({ dimensions: on ? item.dimensions.filter(x => x !== name) : [...item.dimensions, name] }, true)} /><span>{name}</span></label>;
      })}</div>
    </>;
    case 'split': {
      const split = splitChoices(item, block);
      if (!split) return null;
      const fields = [...split.fields, ...(item.series && !split.fields.some(d => d.name === item.series) ? [{ name: item.series, values: null }] : [])];
      return <>
        <div className="des-opts">
          <Option on={!item.series} off={off} onClick={() => item.series && set({ series: '' })}>不拆开</Option>
          {fields.map(d => <Option key={d.name} on={item.series === d.name} off={off} note={d.values !== null ? valuesText(d.values) : undefined} onClick={() => item.series !== d.name && set({ series: d.name })}>再按{d.name}拆开</Option>)}
        </div>
        {(split.why || split.note) && <p>{split.why ?? split.note}</p>}
      </>;
    }
    case 'order': {
      const sort = sortSetting(item, block);
      const limits = limitChoices(item, block);
      return <>
        {sort && <>
          <h5>顺序</h5>
          {sort.fields.length > 1 && (
            <select value={sort.field} disabled={off} aria-label="按哪一项排序" onChange={e => { const to = sort.fields.find(f => f.field === e.target.value); if (to) set({ sort: { field: to.field, order: to.ways[0].order } }, true); }}>
              {!sort.field && <option value="">没有指定顺序</option>}
              {sort.fields.map(f => <option key={f.field} value={f.field}>按{f.label}</option>)}
            </select>
          )}
          {sort.ways.length > 0 && <div className="des-seg">{sort.ways.map(w => <Choice key={`${w.field}-${w.order}`} on={w.on} disabled={off} onClick={() => !w.on && set({ sort: { field: w.field, order: w.order } }, true)}>{w.label}</Choice>)}</div>}
        </>}
        {limits && <><h5>显示多少</h5><div className="des-seg">{limits.map(l => <Choice key={l.limit} on={(item.limit ?? 0) === l.limit} disabled={off} onClick={() => (item.limit ?? 0) !== l.limit && set({ limit: l.limit }, true)}>{l.label}</Choice>)}</div></>}
      </>;
    }
    case 'time': {
      const now = item.dateFilter && !filterOn ? 'all' : timeOf(item);
      const why = (key: TimeKey) => (key === 'all' ? null : key === 'page' ? (filterOn ? null : '页面没有放日期筛选') : block.dateState === 'MONTHLY' ? '每月只有一条数据' : item.note ?? null);
      return <>
        <div className="des-opts">{TIMES.map(([key, label]) => <Option key={key} on={now === key} why={why(key)} off={off} onClick={() => now !== key && set(timeChange(item, key, block.dateField ?? ''))}>{label}</Option>)}</div>
        <p>{block.reason ?? `按「${item.filter?.find(isDays)?.field ?? block.dateField}」算，截至昨天`}</p>
      </>;
    }
    case 'plus': {
      const more = [...(item.type === 'indicator' ? [{ key: 'group' as const, label: '按日期或类别看' }] : []), ...moreWords(item, block, filterOn, compareWhy(item, block))];
      return <div className="des-opts">{more.map(m => <Option key={m.key} off={off} onClick={() => p.onOpen({ key: m.key })}>{m.label}</Option>)}</div>;
    }
    default: return null;
  }
}

function TypePop({ p, set }: { p: ToolProps; set: (c: Change, stay?: boolean, held?: Peek) => void }) {
  const { item, block, chart, off } = p;
  const kinds = kindsFor(item, block);
  const peek = (type: string): Peek | null => (canPeekType(chart, item, block, type) ? { id: item.id, type } : null);
  const icon = (type: string) => (chartIcon(type) ?? 'grid') as DesIconName;
  const first = item.measures[0];
  return <>
    <div className="des-kinds">{kinds.fits.map(k => <Option key={k.type} on={k.on} off={off} icon={icon(k.type)} peek={peek(k.type)} onPeek={p.onPeek}
      onClick={() => !k.on && set({ type: k.type, ...(item.series ? { series: item.series } : {}) }, false, peek(k.type) ?? undefined)}>{k.label}</Option>)}</div>
    {kinds.first.length > 0 && <>
      <h5>只留「{bare(measureKey(first))}」，就能换成</h5>
      <div className="des-kinds">{kinds.first.map(k => <Option key={k.type} off={off} icon={icon(k.type)} onClick={() => set({ type: k.type, measures: [first] })}>{k.label}</Option>)}</div>
    </>}
    {kinds.not.length > 0 && <details className="des-fold"><summary>另外 {kinds.not.length} 种不适合这张图</summary><ul>{kinds.not.map(n => <li key={n.label}><b>{n.label}</b>{n.why}</li>)}</ul></details>}
  </>;
}

/** Colours in everyday names, and any other one. */
function Inks({ looks, now, off, label, onPeek, onPick }: { looks: DataEaseLooks; now?: string | null; off: boolean; label: string; onPeek: (c: string | null) => void; onPick: (c: string) => void }) {
  const [own, setOwn] = useState('');
  const box = useRef<HTMLInputElement | null>(null);
  const take = useRef(onPick);
  take.current = onPick;
  // The system's colour box tells of every step on the way; only what it is closed with is taken.
  useEffect(() => {
    const node = box.current;
    const done = () => { if (node) take.current(node.value); setOwn(''); };
    node?.addEventListener('change', done);
    return () => node?.removeEventListener('change', done);
  }, []);
  const known = looks.inks.some(i => i.color.toLowerCase() === now?.toLowerCase());
  return (
    <div className="des-inks" role="group" aria-label={label}>
      {looks.inks.map(i => {
        const on = i.color.toLowerCase() === now?.toLowerCase();
        return <button key={i.color} type="button" className={on ? 'is-on' : ''} aria-pressed={on} aria-label={i.label} title={i.label} disabled={off} style={{ background: i.color }}
          onPointerEnter={() => !off && onPeek(i.color)} onPointerLeave={() => onPeek(null)} onFocus={() => !off && onPeek(i.color)} onBlur={() => onPeek(null)} onClick={() => !on && onPick(i.color)} />;
      })}
      <label title="自己选一种颜色" className={now && !known ? 'is-on' : ''} style={now && !known ? { background: now } : undefined}>
        <input type="color" aria-label={`${label}：自己选`} disabled={off} value={own || (now && /^#[0-9a-f]{6}$/i.test(now) ? now : '#3d7bf7')} ref={box} onChange={e => { setOwn(e.target.value); onPeek(e.target.value); }} />
      </label>
    </div>
  );
}

const Strip = ({ colors }: { colors: string[] }) => <i className="des-strip" aria-hidden="true">{colors.slice(0, 6).map((c, i) => <i key={i} style={{ background: c }} />)}</i>;

/** One set of colours for the whole page or one chart. */
export function PaletteOption({ label, colors, on, off, peek, onPeek, onPick }: { label: string; colors: string[]; on: boolean; off: boolean; peek: Peek; onPeek: (p: Peek | null) => void; onPick: () => void }) {
  return <Option on={on} off={off} peek={peek} onPeek={onPeek} onClick={() => !on && onPick()}>{label}<Strip colors={colors} /></Option>;
}

function ColorPop({ p, set }: { p: ToolProps; set: (c: Change, stay?: boolean, held?: Peek) => void }) {
  const { item, chart, looks, theme, palette, off } = p;
  const [part, setPart] = useState('');
  if (!looks) return <p><span className="des-dot" /> 正在读有哪些颜色…</p>;
  const paint: ChartPaint = { color: item.paint?.color ?? null, parts: item.paint?.parts ?? {} };
  const pie = item.type.startsWith('pie');
  const several = !!item.series || pie || item.type !== TREND && item.measures.length > 1;
  const names = chart && !chart.pending ? partsOf(chart).filter(n => !/^\((空|空白)\)$/.test(n)) : [];
  const look = (next: ChartPaint): Peek => ({ id: item.id, paint: next });
  const reset = item.paint && <Option off={off} icon="undo" onClick={() => set({ color: '' }, true, look({ color: null, parts: {} }))}>恢复成跟着整页</Option>;
  const end = <>{reset}{!item.paint && <p>现在跟着整页的颜色。整页一起换，点画布上方的“外观”。</p>}</>;
  if (!several) return <>
    <h5>这张图的颜色</h5>
    <Inks looks={looks} label="这张图的颜色" now={paint.color} off={off} onPeek={c => p.onPeek(c ? look({ color: c, parts: {} }) : null)} onPick={c => set({ color: c }, true, look({ color: c, parts: {} }))} />
    {end}
  </>;
  return <>
    <h5>换一套配色</h5>
    <div className="des-opts">{looks.palettes.filter(x => x.id !== 'follow').map(x => <PaletteOption key={x.id} label={x.label} colors={pageColors(looks, theme, x.id)} on={paint.color === x.id} off={off} peek={look({ color: x.id, parts: {} })} onPeek={p.onPeek}
      onPick={() => set({ color: x.id }, true, look({ color: x.id, parts: {} }))} />)}</div>
    {names.length > 0 && <>
      <h5>只改其中一类</h5>
      <div className="des-opts des-parts">{names.map((name, i) => <div key={name}>
        <button type="button" className={`des-opt ${part === name ? 'is-on' : ''}`} aria-expanded={part === name} disabled={off} onClick={() => setPart(part === name ? '' : name)}><i className="des-blot" style={{ background: partColor(chart!, name, i) }} /><span title={name}>{name}</span></button>
        {part === name && <>
          <Inks looks={looks} label={`${name}的颜色`} now={paint.parts[name]} off={off} onPeek={c => p.onPeek(c ? look({ ...paint, parts: { ...paint.parts, [name]: c } }) : null)}
            onPick={c => set({ colorOf: { [name]: c } }, true, look({ ...paint, parts: { ...paint.parts, [name]: c } }))} />
          {paint.parts[name] && <button type="button" className="des-link" disabled={off} onClick={() => set({ colorOf: { [name]: '' } }, true)}>恢复「{name}」原来的颜色</button>}
        </>}
      </div>)}</div>
    </>}
    {end}
  </>;
}

function MorePop({ p, set }: { p: ToolProps; set: (c: Change, stay?: boolean) => void }) {
  const { item, items, built, off } = p;
  const up = neighbour(items, item.id, -1);
  const down = neighbour(items, item.id, 1);
  return (
    <div className="des-opts">
      <Option off={off} icon="edit" onClick={p.onRename}>改标题</Option>
      <Option off={off || !up} icon="up" onClick={() => up && p.onEdit({ swap: [[item.id, up]] })}>往前移</Option>
      <Option off={off || !down} icon="down" onClick={() => down && p.onEdit({ swap: [[item.id, down]] })}>往后移</Option>
      {item.type !== TREND && <Option off={off} icon="copy" onClick={() => p.onEdit(copyOf(item))}>复制一张</Option>}
      <Option off={off} icon="trash" danger note="Delete" onClick={() => p.onEdit({ remove: [item.id] })}>删掉这张图</Option>
      {!built && <label className="des-say">这张图回答什么问题<InlineText value={item.question ?? ''} label="这张图回答什么问题" max={60} placeholder="选填，写给以后改的人看" disabled={off} onSave={question => set({ question }, true)} /></label>}
    </div>
  );
}

const TITLES: Record<ToolKey, string> = {
  type: '图型', color: '颜色', mark: '标注', more: '更多', measure: '看哪个数', measures: '看哪些数', value: '大数', compares: '对比', change: '环比、同比', group: '按什么看',
  columns: '列', split: '拆开看', filter: '只看一部分', order: '排序', time: '时间', another: '再看一个数', plus: '再加条件',
};

/** What opens at a button or word of the picked chart. */
export default function ToolPop({ tool, ...p }: ToolProps & { tool: Tool }) {
  const set = (change: Change, stay = false, held?: Peek) => p.onEdit({ update: [{ id: p.item.id, ...change }] }, { stay, held });
  const beside = ['type', 'color', 'mark', 'more'].includes(tool.key);
  // A word that is not in the sentence yet was chosen from the list behind the plus.
  const said = chartWords(p.item, p.block, p.filterOn).flat().some(w => w.key && toolId({ key: w.key, at: w.at }) === toolId(tool));
  return (
    <Popover at={`[data-tool="${beside || said || tool.key === 'plus' ? toolId(tool) : 'plus'}"]`} beside={beside ? '.des-chart.is-selected' : undefined} label={TITLES[tool.key]} wide={tool.key === 'mark' || tool.key === 'type'} onClose={() => p.onOpen(null)}>
      {tool.key === 'type' ? <TypePop p={p} set={set} />
        : tool.key === 'color' ? <ColorPop p={p} set={set} />
          : tool.key === 'mark' ? <Marks key={p.item.id} item={p.item} aids={p.aids} labelled={!!p.chart?.labels} off={p.off} turn={p.turn} onChange={c => set(c, true)} />
            : tool.key === 'more' ? <MorePop p={p} set={set} />
              : <WordPop tool={tool} p={p} set={set} />}
    </Popover>
  );
}

/** Whether a chart can be changed here at all; some were made by hand in self-report. */
export const changeable = (item: OutlineItem | undefined, block: OutlineBlock | undefined): boolean => !!item && !!block && !!chartIcon(item.type);
