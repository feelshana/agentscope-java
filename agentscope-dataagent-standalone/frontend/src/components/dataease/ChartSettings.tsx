import { ReactNode, useEffect, useRef, useState } from 'react';
import { AidName, ChartUpdate, FieldValues, OutlineBlock, OutlineEdit, OutlineFilter, OutlineItem, OutlineMeasure, OutlineTarget, TrendCells, dataEaseFieldValues } from '../../api/dataease';
import { DUAL, TREND } from '../../utils/deChart';
import {
  AGG_LABELS, CHART_TYPES, COMPARES, ChartState, GRANULARITY, STATE_TEXT, TimeKey, aggChoices, averageChange, axisChange, chartIcon, compareWhy, dataText,
  filterFields, filterText, granularityWhy, groupChoices, isDated, isDays, isTable, limitChoices, measureChoices, measureKey, neighbour, numberText, plainType,
  readingOf, readingText, sortSetting, splitChoices, timeChange, timeOf, timeText, trendCompares, trendValues, typeChoices, typedNumber, valuesText,
} from '../../utils/dataeaseOutline';
import { Choice, Field, InlineText } from './controls';
import Icon, { DesIconName } from './DesIcon';

const MANY_MEASURES = ['line', 'area', 'bar', 'bar-horizontal', 'table-normal', TREND];

function Measures({ item, block, busy, onChange }: { item: OutlineItem; block: OutlineBlock; busy: boolean; onChange: (m: OutlineMeasure[]) => void }) {
  const { measures, counted } = measureChoices(block);
  const field = (name: string) => measures.find(m => m.name === name) ?? counted.find(m => m.name === name);
  const unused = (list: typeof measures) => list.filter(m => !item.measures.some(x => x.field === m.name));
  const options = (some: typeof measures, count: typeof counted) => <>
    {some.map(x => <option key={x.name} value={x.name}>{x.name.replace(/\*$/, '')}</option>)}
    {count.length > 0 && <optgroup label="数有多少个不同的">{count.map(x => <option key={x.name} value={x.name}>{x.name}</option>)}</optgroup>}
  </>;
  const more = [unused(measures), unused(counted)] as const;
  const compares = item.measures.some(m => m.compare);
  const set = (i: number, m: OutlineMeasure | null) => onChange(item.measures.flatMap((x, at) => (at !== i ? [x] : m ? [m] : [])));
  return <>
    {item.measures.map((m, i) => {
      const aggs = aggChoices(field(m.field));
      return (
        <div key={`${m.field}-${i}`} className="des-measure">
          {item.type === DUAL && <small>{i ? '右轴' : '左轴'}</small>}
          <select value={m.field} disabled={busy} aria-label={`第 ${i + 1} 个指标`} onChange={e => set(i, { field: e.target.value, agg: field(e.target.value)?.fixed ? undefined : field(e.target.value)?.agg })}>
            {!field(m.field) && <option value={m.field}>{m.field}</option>}
            {options(measures, counted)}
          </select>
          {aggs.length > 0 && <select value={m.agg ?? ''} disabled={busy || aggs.length === 1} aria-label={`${m.field}的统计方式`} onChange={e => set(i, { field: m.field, agg: e.target.value, compare: m.compare })}>
            {m.agg && !aggs.includes(m.agg) && <option value={m.agg}>{AGG_LABELS[m.agg] ?? m.agg}</option>}
            {aggs.map(a => <option key={a} value={a}>{AGG_LABELS[a]}</option>)}
          </select>}
          {item.measures.length > 1 && item.type !== DUAL && <button type="button" className="des-icon-btn" disabled={busy} aria-label={`去掉指标 ${m.field}`} onClick={() => set(i, null)}><Icon name="close" size={12} /></button>}
        </div>
      );
    })}
    {MANY_MEASURES.includes(item.type) && !item.series && (!compares || item.type === 'table-normal') && item.measures.length < (item.type === TREND ? 6 : 5) && more[0].length + more[1].length > 0 && (
      <select className="des-add-measure" value="" disabled={busy} aria-label="再加一个指标"
        onChange={e => { const f = field(e.target.value); if (f) onChange([...item.measures, { field: f.name, agg: f.fixed ? undefined : f.agg }]); }}>
        <option value="">＋ 再加一个指标</option>
        {options(more[0], more[1])}
      </select>
    )}
  </>;
}

/** The conditions of one chart, and choosing values for another one. */
function Conditions({ item, block, busy, onChange }: { item: OutlineItem; block: OutlineBlock; busy: boolean; onChange: (f: OutlineFilter[]) => void }) {
  const all = item.filter ?? [];
  const [field, setField] = useState('');
  const [found, setFound] = useState<FieldValues | null>(null);
  const [error, setError] = useState('');
  const [picked, setPicked] = useState<string[]>([]);
  const [query, setQuery] = useState('');
  /** Values that are not on the list: from a condition there already, or typed here. */
  const [typed, setTyped] = useState<string[]>([]);
  useEffect(() => {
    if (!field) return;
    const stop = new AbortController();
    setFound(null); setError(''); setQuery('');
    dataEaseFieldValues(block.id, field, stop.signal).then(setFound)
      // Without the list people can still type what they are after.
      .catch(e => { if (!stop.signal.aborted) { setError((e as Error).message); setFound({ values: [] }); } });
    return () => stop.abort();
  }, [block.id, field]);
  const choose = (name: string) => {
    const had = all.find(f => f.field === name && (f.op ?? 'in') === 'in')?.values ?? [];
    setPicked(had); setTyped(had);
    setField(name);
  };
  const save = () => {
    const rest = all.filter(f => !(f.field === field && (f.op ?? 'in') === 'in'));
    setField('');
    onChange(picked.length ? [...rest, { field, op: 'in', values: picked }] : rest);
  };
  const known = found?.values ?? [];
  const q = query.trim();
  const listed = [...typed.filter(v => !known.includes(v)), ...known].filter(v => !q || v.toLowerCase().includes(q.toLowerCase()));
  // The list only has what was there lately; the platform says so when nothing matches a typed value.
  const own = !!found && !!q && !known.includes(q) && !typed.includes(q);
  const add = () => { setTyped(t => [q, ...t]); setPicked(p => [...p, q]); setQuery(''); };
  return <>
    {all.filter(f => !isDays(f)).map(f => (
      <span key={`${f.field}-${f.op}`} className="des-cond">
        <button type="button" disabled={busy || (f.op ?? 'in') !== 'in' || !!item.note} title={filterText(f)} onClick={() => choose(f.field)}>{filterText(f)}</button>
        {!item.note && <button type="button" className="des-icon-btn" disabled={busy} aria-label={`去掉条件 ${filterText(f)}`} onClick={() => onChange(all.filter(x => x !== f))}><Icon name="close" size={12} /></button>}
      </span>
    ))}
    {!item.note && <select className="des-add-measure" value={field} disabled={busy} aria-label="按哪个字段只看一部分" onChange={e => choose(e.target.value)}>
      <option value="">{all.some(f => !isDays(f)) ? '＋ 再加一个条件' : '全部数据，选字段只看一部分'}</option>
      {filterFields(block).map(d => <option key={d.name} value={d.name}>{d.name}{d.values !== null ? `（${valuesText(d.values)}）` : ''}</option>)}
    </select>}
    {field && (
      <div className="des-values" role="group" aria-label={`${field}的取值`}>
        {error && <small className="is-warn">{error}</small>}
        {!found ? <small><span className="des-dot" /> 正在读取「{field}」的取值…</small> : <>
          <input type="text" value={query} maxLength={100} placeholder="搜索，或自己输入取值" aria-label="搜索或输入取值" onChange={e => setQuery(e.target.value)}
            onKeyDown={e => { if (e.key === 'Enter' && !e.nativeEvent.isComposing && own) { e.preventDefault(); add(); } }} />
          <div className="des-values-list">
            {listed.slice(0, 100).map(v => <label key={v}><input type="checkbox" checked={picked.includes(v)} onChange={e => setPicked(p => (e.target.checked ? [...p, v] : p.filter(x => x !== v)))} /><span title={v}>{v}</span></label>)}
            {own && <button type="button" className="des-link" onClick={add}>＋ 用“{q}”</button>}
            {!listed.length && !own && !error && <small>{known.length ? '没有匹配的取值' : '近期没有取值，可以自己输入'}</small>}
          </div>
          {known.length > 0 && <small>列的是近 30 天和样例里出现过的，没列出来的可以自己输入</small>}
        </>}
        <div className="des-values-foot">
          <button type="button" className="des-btn des-btn-sm" onClick={() => setField('')}>取消</button>
          <button type="button" className="des-btn des-btn-primary des-btn-sm" disabled={busy || !found} onClick={save}>{picked.length ? `只看这 ${picked.length} 个` : '不加条件'}</button>
        </div>
      </div>
    )}
  </>;
}

/** A number people type; what is no number stays in the box and is said to be none. */
function NumberBox({ value, label, placeholder, disabled, turn, onSave }: {
  value: number | null | undefined; label: string; placeholder: string; disabled: boolean; turn: number; onSave: (v: number | null) => void;
}) {
  const box = useRef<HTMLInputElement | null>(null);
  const [text, setText] = useState(numberText(value));
  const [wrong, setWrong] = useState(false);
  const dropped = useRef(false);
  const put = () => { setText(numberText(value)); setWrong(false); };
  // Also when a change was refused: the box shows what the chart has, not what was asked for.
  // Somebody typing in it meanwhile is left alone.
  useEffect(() => { if (document.activeElement !== box.current) put(); }, [value, turn]);
  const save = () => {
    if (dropped.current) { dropped.current = false; return; }
    const v = typedNumber(text);
    if (v === undefined) { setWrong(true); return; }
    setWrong(false);
    if (v !== (value ?? null)) onSave(v);
  };
  return <input ref={box} type="text" inputMode="decimal" className={`des-number ${wrong ? 'is-wrong' : ''}`} value={text} maxLength={20} aria-label={label} aria-invalid={wrong} title={wrong ? '请填一个数，如 2000、50万' : label}
    placeholder={placeholder} disabled={disabled} onChange={e => { setText(e.target.value); setWrong(false); }} onBlur={save}
    onKeyDown={e => {
      if (e.key === 'Enter' && !e.nativeEvent.isComposing) e.currentTarget.blur();
      if (e.key === 'Escape') { dropped.current = true; put(); e.currentTarget.blur(); }
    }} />;
}

/** Bounds, marks and lines of one chart; what does not fit it says why. */
function ReadingAids({ item, aids, busy, turn, onChange }: {
  item: OutlineItem; aids: Record<AidName, string | null> | null; busy: boolean; turn: number; onChange: (c: Omit<ChartUpdate, 'id'>) => void;
}) {
  if (!aids) return <small><span className="des-dot" /> 正在看这张图能加什么…</small>;
  const r = readingOf(item);
  const dual = item.type === DUAL;
  const across = item.type.endsWith('-horizontal') ? '横轴' : '纵轴';
  const targets = (next: OutlineTarget[]) => onChange({ targets: next });
  const bounds = (right: boolean) => {
    const key = right ? 'axisRight' : 'axis';
    const name = dual ? (right ? '右轴' : '左轴') : across;
    const now = r[key];
    return (
      <Field key={key} name={name}>
        <div className="des-bounds">
          <NumberBox value={now?.min} label={`${name}最小值`} placeholder="自动" disabled={busy} turn={turn} onSave={v => onChange({ [key]: axisChange(now, 'min', v) })} />
          <span>到</span>
          <NumberBox value={now?.max} label={`${name}最大值`} placeholder="自动" disabled={busy} turn={turn} onSave={v => onChange({ [key]: axisChange(now, 'max', v) })} />
          {now && <button type="button" className="des-link" disabled={busy} onClick={() => onChange({ [key]: {} })}>恢复自动</button>}
        </div>
      </Field>
    );
  };
  return <>
    {bounds(false)}
    {dual && bounds(true)}
    <Field name="最高最低" why={aids.extremes}>
      <div className="des-seg"><Choice on={!r.extremes} disabled={busy} onClick={() => r.extremes && onChange({ extremes: false })}>不标</Choice><Choice on={r.extremes} why={aids.extremes} disabled={busy} onClick={() => !r.extremes && onChange({ extremes: true })}>标出来</Choice></div>
    </Field>
    <Field name="平均线" why={aids.average}>
      <div className="des-seg">
        <Choice on={!r.average.length} disabled={busy} onClick={() => r.average.length > 0 && onChange({ average: [] })}>不加</Choice>
        {item.measures.map(m => {
          const name = measureKey(m);
          return <Choice key={name} on={r.average.includes(name)} why={aids.average} disabled={busy} onClick={() => onChange({ average: averageChange(item, name) })}>{item.measures.length > 1 ? name.replace(/\*$/, '') : '加上'}</Choice>;
        })}
      </div>
    </Field>
    <Field name="目标线" why={aids.target}>
      {r.targets.map((t, i) => {
        const change = (c: Partial<OutlineTarget> | null) => targets(r.targets.flatMap((x, at) => (at !== i ? [x] : c ? [{ ...x, ...c }] : [])));
        return (
          <div key={`${t.name}-${t.value}-${i}`} className="des-bounds">
            <NumberBox value={t.value} label={`目标线「${t.name}」的数值`} placeholder="数值" disabled={busy} turn={turn} onSave={v => change(v === null ? null : { value: v })} />
            <InlineText value={t.name ?? ''} label="目标线的名字" max={20} disabled={busy} onSave={name => name && change({ name })} />
            {dual && <select value={t.axis ?? 'left'} disabled={busy} aria-label={`目标线「${t.name}」按哪个轴`} onChange={e => change({ axis: e.target.value as 'left' | 'right' })}><option value="left">左轴</option><option value="right">右轴</option></select>}
            <button type="button" className="des-icon-btn" disabled={busy} aria-label={`去掉目标线 ${t.name}`} onClick={() => change(null)}><Icon name="close" size={12} /></button>
          </div>
        );
      })}
      {!aids.target && r.targets.length < 2 && <NumberBox key={r.targets.length} value={null} label="加一条目标线，填数值" placeholder={r.targets.length ? '再加一条，填数值' : '填数值，如 1500'} disabled={busy} turn={turn} onSave={v => v !== null && targets([...r.targets, { value: v, name: r.targets.length ? '目标 2' : '目标' }])} />}
    </Field>
  </>;
}

/** What the cells of an indicator trend say under their names. */
function CellSettings({ item, cells, filterOn, busy, onChange }: {
  item: OutlineItem; cells: TrendCells | null; filterOn: boolean; busy: boolean; onChange: (c: Omit<ChartUpdate, 'id'>) => void;
}) {
  const values = trendValues(item, filterOn);
  const value = item.trend?.value ?? 'latest';
  const total = value === 'total';
  const no = total ? `合计没有可比的上一段，大数看${values[0].label}时才能选` : null;
  return <>
    <Field name="大数">
      <div className="des-seg">{values.map(v => <Choice key={v.value} on={value === v.value} disabled={busy} onClick={() => value !== v.value && onChange({ value: v.value })}>{v.label}</Choice>)}</div>
    </Field>
    <Field name="对比" why={no ?? (cells ? [...new Set(cells.compares.map(c => c.why).filter(Boolean))].join('；') || (cells.compares.length > cells.most ? `最多选 ${cells.most} 个` : null) : null)}>
      {cells
        ? <div className="des-seg">{cells.compares.map(c => <Choice key={c.kind} on={!!item.trend?.compares.includes(c.kind)} why={no ?? c.why} disabled={busy} onClick={() => onChange({ compares: trendCompares(item, c.kind, cells) })}>{c.label}</Choice>)}</div>
        : <small><span className="des-dot" /> 正在看能和什么比…</small>}
    </Field>
  </>;
}

/** Whether each number is shown as it is or as its change since the period before. */
function Compares({ item, why, busy, onChange }: { item: OutlineItem; why: string | null; busy: boolean; onChange: (m: OutlineMeasure[]) => void }) {
  return <Field name="对比" why={why}>
    {item.measures.map((m, i) => (
      <div key={`${m.field}-${i}`} className="des-seg">
        {item.measures.length > 1 && <small>{measureKey(m).replace(/\*$/, '')}</small>}
        {COMPARES.map(([v, label]) => <Choice key={v} on={(m.compare ?? '') === v} why={v ? why : null} disabled={busy}
          onClick={() => (m.compare ?? '') !== v && onChange(item.measures.map((x, at) => (at === i ? { field: x.field, agg: x.agg, compare: (v || undefined) as OutlineMeasure['compare'] } : x)))}>{label}</Choice>)}
      </div>
    ))}
  </Field>;
}

export type Part = 'data' | 'time' | 'reading' | 'words';

/** One group of settings; closed, it says what is set. */
function Group({ id, name, now, open, onOpen, children }: { id: Part; name: string; now: string; open: boolean; onOpen: (p: Part | null) => void; children: ReactNode }) {
  return (
    <section className={`des-part ${open ? 'is-open' : ''}`}>
      <button type="button" aria-expanded={open} onClick={() => onOpen(open ? null : id)}><b>{name}</b><small title={now}>{open ? '' : now}</small><Icon name="chevron" size={14} /></button>
      {open && <div className="des-part-body">{children}</div>}
    </section>
  );
}

const TIMES: [TimeKey, string][] = [['page', '随页面变化'], ['7', '近 7 天'], ['30', '近 30 天'], ['all', '全部数据']];
/** Types without an axis to put bounds, marks or lines on. */
const NO_AXIS = ['indicator', 'pie', 'pie-donut', 'table-normal', 'table-info', TREND];

/** Everything about one chart that can be changed without words, in place of the list of charts. */
export default function ChartSettings({ item, block, items, state, aids, cells, turn, busy, built, filterOn, part, onPart, onBack, onEdit }: {
  item: OutlineItem; block: OutlineBlock | undefined; items: OutlineItem[]; state: ChartState;
  /** Why the chart cannot have each reading aid; null until that is known. */
  aids: Record<AidName, string | null> | null;
  /** What its numbers can be compared with, if it is an indicator trend. */
  cells: TrendCells | null;
  turn: number; busy: boolean; built: boolean; filterOn: boolean;
  /** The group that is open; it stays so from one chart to the next. */
  part: Part | null; onPart: (p: Part | null) => void; onBack: () => void; onEdit: (e: OutlineEdit) => void;
}) {
  const head = <>
    <header className="des-one-head"><button type="button" className="des-link" onClick={onBack}><Icon name="back" size={14} />返回清单</button><b title={item.title}>{item.title}</b></header>
    {state !== 'ok' && state !== 'pending' && <p className="des-one-state"><Icon name="warn" size={13} />{STATE_TEXT[state]}</p>}
  </>;
  if (!block || !chartIcon(item.type)) return <div className="des-one">{head}<p className="des-muted">这张图是在自助报表里做的，请在自助报表里修改。</p></div>;
  const set = (change: Omit<ChartUpdate, 'id'>) => onEdit({ update: [{ id: item.id, ...change }] });
  const types = typeChoices(item, block);
  // Why there can be no second axis is said on the button: it holds for nearly every chart.
  const whys = [...new Set(types.filter(t => t.type !== DUAL).map(t => t.why).filter(Boolean))];
  const groups = groupChoices(item.type, block);
  const limits = limitChoices(item, block);
  const sort = sortSetting(item, block);
  const up = neighbour(items, item.id, -1);
  const down = neighbour(items, item.id, 1);
  const linkable = block.dateState !== 'NO_DATE_FIELD';
  const time = item.dateFilter && !filterOn ? 'all' : timeOf(item);
  const why = time === 'page' ? block.reason ?? `按「${block.dateField}」筛选`
    : time !== 'all' ? `一直只看「${item.filter?.find(isDays)?.field}」${filterText(item.filter!.find(isDays)!)}，截至昨天`
      : !filterOn ? '页面没有放日期筛选' : block.reason ?? '一直显示全部数据';
  const timeWhy = (key: TimeKey) => (key === 'all' ? null : key === 'page' ? (filterOn ? null : '页面没有放日期筛选') : block.dateState === 'MONTHLY' ? '每月只有一条数据' : item.note ?? null);
  const type = plainType(item.type);
  const split = splitChoices(item, block);
  const compare = compareWhy(item, block);
  const axis = aids ? !aids.axis : !NO_AXIS.includes(type);
  const group = (id: Part) => ({ id, open: part === id, onOpen: onPart });
  return (
    <div className="des-one">
      {head}
      <Group {...group('data')} name="数据" now={`${CHART_TYPES.find(t => t.type === type)?.label} · ${dataText(item)}`}>
        <Field name="图表" why={whys.join('；')}>
          <div className="des-types">{types.map(t => <Choice key={t.type} on={t.type === type} why={t.why} disabled={busy} onClick={() => t.type !== type && set({ type: t.type, ...(item.series && ['bar', 'bar-horizontal', 'line', 'area'].includes(t.type) ? { series: item.series } : {}) })}><Icon name={(chartIcon(t.type) ?? 'grid') as DesIconName} size={17} /><span>{t.label}</span></Choice>)}</div>
        </Field>
        {item.type !== 'table-info' && <Field name="指标"><Measures item={item} block={block} busy={busy} onChange={measures => set({ measures })} /></Field>}
        {isTable(item.type) ? (
          <Field name={item.type === 'table-info' ? '列' : '分组'}>
            <div className="des-seg">{block.dimensions.map(d => {
              const on = item.dimensions.includes(d.name);
              return <Choice key={d.name} on={on} why={on && item.dimensions.length === 1 ? '至少留一列' : null} disabled={busy}
                onClick={() => set({ dimensions: on ? item.dimensions.filter(x => x !== d.name) : [...item.dimensions, d.name] })}>{d.name}</Choice>;
            })}</div>
          </Field>
        ) : groups.length > 0 && (
          <Field name="分组">
            <select value={item.dimensions[0] ?? ''} disabled={busy} aria-label="按什么分组" onChange={e => set({ dimensions: [e.target.value] })}>
              {!groups.some(d => d.name === item.dimensions[0]) && <option value={item.dimensions[0] ?? ''}>{item.dimensions[0] ?? '选择字段'}</option>}
              {groups.map(d => <option key={d.name} value={d.name}>{d.name}{d.date ? '（日期）' : d.values !== null ? `（${valuesText(d.values)}${d.sparse ? '，多数为空' : ''}）` : ''}</option>)}
            </select>
          </Field>
        )}
        {split && (split.fields.length > 0 || item.series) && (
          <Field name="拆分" why={split.why ?? split.note}>
            <div className="des-measure">
              <select value={item.series ?? ''} disabled={busy || (!item.series && !!split.why)} aria-label="每根柱子或每条线再按什么拆分" onChange={e => set({ series: e.target.value })}>
                <option value="">不拆分</option>
                {item.series && !split.fields.some(d => d.name === item.series) && <option value={item.series}>{item.series}</option>}
                {split.fields.map(d => <option key={d.name} value={d.name}>按{d.name}（{valuesText(d.values!)}）</option>)}
              </select>
              {item.series && type === 'bar' && <select value={item.type} disabled={busy} aria-label="各部分怎么放" onChange={e => set({ type: e.target.value, series: item.series })}><option value="bar-stack">叠在一起</option><option value="bar-group">并排</option></select>}
            </div>
          </Field>
        )}
        <Field name="只看" why={item.note}><Conditions key={item.id} item={item} block={block} busy={busy} onChange={filter => set({ filter })} /></Field>
        {sort && (
          <Field name="排序">
            {sort.fields.length > 1 && (
              <select className="des-sort-by" value={sort.field} disabled={busy} aria-label="按哪一项排序" onChange={e => {
                const to = sort.fields.find(f => f.field === e.target.value);
                if (to) set({ sort: { field: to.field, order: to.ways[0].order } });
              }}>
                {!sort.field && <option value="">没有指定顺序</option>}
                {sort.fields.map(f => <option key={f.field} value={f.field}>按{f.label}</option>)}
              </select>
            )}
            {sort.ways.length > 0 && <div className="des-seg">{sort.ways.map(w => <Choice key={`${w.field}-${w.order}`} on={w.on} disabled={busy} onClick={() => !w.on && set({ sort: { field: w.field, order: w.order } })}>{w.label}</Choice>)}</div>}
          </Field>
        )}
        {limits && (
          <Field name="显示"><div className="des-seg">{limits.map(l => <Choice key={l.limit} on={(item.limit ?? 0) === l.limit} disabled={busy} onClick={() => (item.limit ?? 0) !== l.limit && set({ limit: l.limit })}>{l.label}</Choice>)}</div></Field>
        )}
      </Group>
      {linkable && <Group {...group('time')} name="时间" now={timeText(item, block, filterOn)}>
        <Field name="看哪段" why={why}>
          <div className="des-seg">{TIMES.map(([key, label]) => <Choice key={key} on={time === key} why={timeWhy(key)} disabled={busy} onClick={() => time !== key && set(timeChange(item, key, block.dateField ?? ''))}>{label}</Choice>)}</div>
        </Field>
        {isDated(item, block) && (
          <Field name="粒度"><div className="des-seg">{GRANULARITY.map(([v, label]) => <Choice key={v} on={item.granularity === v} why={granularityWhy(v, item, block)} disabled={busy} onClick={() => item.granularity !== v && set({ granularity: v })}>{label}</Choice>)}</div></Field>
        )}
      </Group>}
      {(axis || compare !== undefined || item.type === TREND) && <Group {...group('reading')} name="读数" now={readingText(item)}>
        {item.type === TREND && <CellSettings item={item} cells={cells} filterOn={filterOn} busy={busy} onChange={set} />}
        {compare !== undefined && <Compares item={item} why={compare} busy={busy} onChange={measures => set({ measures })} />}
        {axis && <ReadingAids key={item.id} item={item} aids={aids} busy={busy} turn={turn} onChange={set} />}
      </Group>}
      <Group {...group('words')} name="标题和说明" now={item.question || item.title}>
        <Field name="标题"><InlineText value={item.title} label="图的标题" max={60} disabled={busy} onSave={title => title && set({ title })} /></Field>
        {!built && <Field name="说明"><InlineText value={item.question ?? ''} label="这张图回答什么问题" max={60} placeholder="这张图回答什么问题" disabled={busy} onSave={question => set({ question })} /></Field>}
      </Group>
      <div className="des-editor-foot">
        <button type="button" className="des-btn des-btn-sm" disabled={busy || !up} onClick={() => up && onEdit({ swap: [[item.id, up]] })}><Icon name="up" size={12} />前移</button>
        <button type="button" className="des-btn des-btn-sm" disabled={busy || !down} onClick={() => down && onEdit({ swap: [[item.id, down]] })}><Icon name="down" size={12} />后移</button>
        <button type="button" className="des-btn des-btn-sm" disabled={busy} onClick={() => onEdit({ remove: [item.id] })}><Icon name="trash" size={12} />删除</button>
      </div>
    </div>
  );
}
