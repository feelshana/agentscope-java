import { ReactNode, useEffect, useRef, useState } from 'react';
import { AidName, ChartUpdate, FieldValues, OutlineBlock, OutlineEdit, OutlineFilter, OutlineItem, OutlineMeasure, OutlineTarget, OutlineView, PageLayout, PageTheme, TrendCells, dataEaseFieldValues } from '../../api/dataease';
import { DUAL, TREND } from '../../utils/deChart';
import {
  AGG_LABELS, CHART_TYPES, COMPARES, ChartState, GRANULARITY, LAYOUTS, PERIODS, STATE_TEXT, Scope, THEMES, TimeKey, aggChoices, averageChange, axisChange,
  chartIcon, compareWhy, dateRow, filterFields, filterText, granularityWhy, groupChoices, isDated, isDays, isTable, limitChoices, measureChoices, measureKey,
  neighbour, numberText, ownDays, periodChoice, plainType, readingOf, splitChoices, timeChange, timeOf, trendCompares, trendValues, typeChoices, typedNumber, valuesText,
} from '../../utils/dataeaseOutline';
import Icon, { DesIconName } from './DesIcon';

/** A text people change in place: saved on Enter or when leaving it, put back on Escape. */
function InlineText({ value, label, max, placeholder, className, disabled, onSave }: {
  value: string; label: string; max: number; placeholder?: string; className?: string; disabled?: boolean; onSave: (text: string) => void;
}) {
  const [text, setText] = useState(value);
  const dropped = useRef(false);
  useEffect(() => { setText(value); }, [value]);
  const save = () => {
    if (dropped.current) { dropped.current = false; return; }
    if (text.trim() !== value) onSave(text.trim());
  };
  return <input type="text" className={className} value={text} maxLength={max} aria-label={label} placeholder={placeholder} disabled={disabled}
    onChange={e => setText(e.target.value)} onBlur={save}
    onKeyDown={e => {
      if (e.key === 'Enter' && !e.nativeEvent.isComposing) e.currentTarget.blur();
      if (e.key === 'Escape') { dropped.current = true; setText(value); e.currentTarget.blur(); }
    }} />;
}

function Switch({ on, label, disabled, onChange }: { on: boolean; label: string; disabled?: boolean; onChange: (on: boolean) => void }) {
  return <button type="button" className={`des-switch ${on ? 'is-on' : ''}`} role="switch" aria-checked={on} aria-label={label} disabled={disabled} onClick={() => onChange(!on)} />;
}

function Field({ name, why, warn, children }: { name: string; why?: string | null; warn?: boolean; children: ReactNode }) {
  return <div className="des-field"><span>{name}</span><div>{children}{why && <small className={warn ? 'is-warn' : ''}>{why}</small>}</div></div>;
}

function Choice({ on, why, disabled, onClick, children }: { on: boolean; why?: string | null; disabled: boolean; onClick: () => void; children: ReactNode }) {
  return <button type="button" className={on ? 'is-on' : ''} aria-pressed={on} disabled={disabled || !!why} title={why ?? undefined} onClick={onClick}>{children}</button>;
}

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
  const why = compareWhy(item, block);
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
          {why !== undefined && (!why || m.compare) && <select value={m.compare ?? ''} disabled={busy} aria-label={`${m.field}看原值还是涨跌`} onChange={e => set(i, { field: m.field, agg: m.agg, compare: (e.target.value || undefined) as OutlineMeasure['compare'] })}>
            {COMPARES.map(([v, label]) => <option key={v} value={v}>{label}</option>)}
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
  useEffect(() => {
    if (!field) return;
    const stop = new AbortController();
    setFound(null); setError(''); setQuery('');
    dataEaseFieldValues(block.id, field, stop.signal).then(setFound).catch(e => { if (!stop.signal.aborted) setError((e as Error).message); });
    return () => stop.abort();
  }, [block.id, field]);
  const choose = (name: string) => {
    setPicked(all.find(f => f.field === name && (f.op ?? 'in') === 'in')?.values ?? []);
    setField(name);
  };
  const save = () => {
    const rest = all.filter(f => !(f.field === field && (f.op ?? 'in') === 'in'));
    setField('');
    onChange(picked.length ? [...rest, { field, op: 'in', values: picked }] : rest);
  };
  const listed = (found?.values ?? []).filter(v => !query || v.toLowerCase().includes(query.trim().toLowerCase()));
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
        {error ? <small className="is-warn">{error}</small> : !found ? <small><span className="des-dot" /> 正在读取「{field}」的取值…</small> : <>
          {found.values.length > 8 && <input type="text" value={query} placeholder="搜索取值" aria-label="搜索取值" onChange={e => setQuery(e.target.value)} />}
          <div className="des-values-list">
            {listed.slice(0, 100).map(v => <label key={v}><input type="checkbox" checked={picked.includes(v)} onChange={e => setPicked(p => (e.target.checked ? [...p, v] : p.filter(x => x !== v)))} /><span title={v}>{v}</span></label>)}
            {!listed.length && <small>{found.values.length ? '没有匹配的取值' : '这个字段没有取值'}</small>}
          </div>
          {!found.complete && <small>只列出出现最多的 {found.values.length} 个，找不到时在对话里直接写取值</small>}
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
  if (!aids) return <Field name="读数"><small><span className="des-dot" /> 正在看这张图能加什么…</small></Field>;
  // Cards, pies and tables have no axis, so nothing of all this.
  if (aids.axis) return <Field name="读数" why={aids.axis.replace(/，不能设.*/, '，不能加平均线、目标线')}><span className="des-muted">—</span></Field>;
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

const TIMES: [TimeKey, string][] = [['page', '随页面变化'], ['7', '近 7 天'], ['30', '近 30 天'], ['all', '全部数据']];

/** Everything about one chart that can be changed without words. */
function Editor({ item, block, items, aids, cells, turn, busy, built, filterOn, onEdit }: {
  item: OutlineItem; block: OutlineBlock; items: OutlineItem[]; aids: Record<AidName, string | null> | null; cells: TrendCells | null; turn: number; busy: boolean; built: boolean; filterOn: boolean;
  onEdit: (e: OutlineEdit) => void;
}) {
  const set = (change: Omit<ChartUpdate, 'id'>) => onEdit({ update: [{ id: item.id, ...change }] });
  const types = typeChoices(item, block);
  // Why there can be no second axis is said on the button: it holds for nearly every chart.
  const whys = [...new Set(types.filter(t => t.type !== DUAL).map(t => t.why).filter(Boolean))];
  const groups = groupChoices(item.type, block);
  const limits = limitChoices(item, block);
  const few = limits?.find(l => l.why)?.why;
  const up = neighbour(items, item.id, -1);
  const down = neighbour(items, item.id, 1);
  const linkable = block.dateState !== 'NO_DATE_FIELD';
  const time = item.dateFilter && !filterOn ? 'all' : timeOf(item);
  const why = !linkable ? block.reason : time === 'page' ? block.reason ?? `按「${block.dateField}」筛选`
    : time !== 'all' ? `一直只看「${item.filter?.find(isDays)?.field}」${filterText(item.filter!.find(isDays)!)}，截至昨天`
      : !filterOn ? '页面没有放日期筛选' : block.reason ?? '一直显示全部数据';
  const timeWhy = (key: TimeKey) => (key === 'all' ? null : !linkable ? '没有日期字段' : key === 'page' ? (filterOn ? null : '页面没有放日期筛选') : block.dateState === 'MONTHLY' ? '每月只有一条数据' : item.note ?? null);
  const type = plainType(item.type);
  const split = splitChoices(item, block);
  return (
    <div className="des-editor">
      <Field name="图表" why={whys.join('；')}>
        <div className="des-seg">{types.map(t => <Choice key={t.type} on={t.type === type} why={t.why} disabled={busy} onClick={() => t.type !== type && set({ type: t.type, ...(item.series && ['bar', 'bar-horizontal', 'line', 'area'].includes(t.type) ? { series: item.series } : {}) })}>{t.label}</Choice>)}</div>
      </Field>
      <Field name="标题"><InlineText value={item.title} label="图的标题" max={60} disabled={busy} onSave={title => title && set({ title })} /></Field>
      {!built && <Field name="说明"><InlineText value={item.question ?? ''} label="这张图回答什么问题" max={60} placeholder="这张图回答什么问题" disabled={busy} onSave={question => set({ question })} /></Field>}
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
      {isDated(item, block) && (
        <Field name="粒度"><div className="des-seg">{GRANULARITY.map(([v, label]) => <Choice key={v} on={item.granularity === v} why={granularityWhy(v, item, block)} disabled={busy} onClick={() => item.granularity !== v && set({ granularity: v })}>{label}</Choice>)}</div></Field>
      )}
      {item.type === TREND && <CellSettings item={item} cells={cells} filterOn={filterOn} busy={busy} onChange={set} />}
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
      {limits && (
        <Field name="显示" why={few}><div className="des-seg">{limits.map(l => <Choice key={l.limit} on={(item.limit ?? 0) === l.limit} why={l.why} disabled={busy} onClick={() => (item.limit ?? 0) !== l.limit && set({ limit: l.limit })}>{l.label}</Choice>)}</div></Field>
      )}
      <Field name="时间" why={why} warn={block.dateState === 'STALE'}>
        <div className="des-seg">{TIMES.map(([key, label]) => <Choice key={key} on={time === key} why={timeWhy(key)} disabled={busy} onClick={() => time !== key && set(timeChange(item, key, block.dateField ?? ''))}>{label}</Choice>)}</div>
      </Field>
      <ReadingAids key={item.id} item={item} aids={aids} busy={busy} turn={turn} onChange={set} />
      <div className="des-editor-foot">
        <button type="button" className="des-btn des-btn-sm" disabled={busy || !up} onClick={() => up && onEdit({ swap: [[item.id, up]] })}><Icon name="up" size={12} />前移</button>
        <button type="button" className="des-btn des-btn-sm" disabled={busy || !down} onClick={() => down && onEdit({ swap: [[item.id, down]] })}><Icon name="down" size={12} />后移</button>
        <button type="button" className="des-btn des-btn-sm" disabled={busy} onClick={() => onEdit({ remove: [item.id] })}><Icon name="trash" size={12} />删除</button>
      </div>
    </div>
  );
}

function describe(item: OutlineItem): string {
  const parts = [
    item.dimensions.length ? (item.type === 'table-info' ? `${item.dimensions.length} 列` : `按${[...item.dimensions, ...(item.series ? [item.series] : [])].join('、')}`) : '',
    item.measures.map(m => m.label || m.field.replace(/\*$/, '')).join('、'), item.limit ? `前 ${item.limit}` : '',
    item.trend?.value === 'total' ? '合计' : '',
    (item.filter ?? []).map(filterText).join('、'),
  ];
  return parts.filter(Boolean).join(' · ');
}

function Row({ item, open, state, filterOn, onOpen }: { item: OutlineItem; open: boolean; state: ChartState; filterOn: boolean; onOpen: () => void }) {
  const linked = item.dateFilter && filterOn;
  const ref = useRef<HTMLButtonElement | null>(null);
  // Picked on the page: bring the chart and its settings into view. At once, as the page scrolls smoothly meanwhile.
  useEffect(() => { if (open) (ref.current?.parentElement ?? ref.current)?.scrollIntoView({ block: 'nearest' }); }, [open]);
  return (
    <button ref={ref} type="button" className={`des-item ${open ? 'is-open' : ''}`} aria-expanded={open} onClick={onOpen}>
      <span className="des-item-icon"><Icon name={(chartIcon(item.type) ?? 'grid') as DesIconName} size={15} /></span>
      <span className="des-item-text"><b>{item.title}</b><small>{item.question || describe(item)}</small></span>
      <span className="des-item-state">
        <i className={linked ? 'is-ok' : ''} title={linked ? '随日期筛选变化' : ownDays(item) ? `固定看近 ${ownDays(item)} 天` : '不随日期筛选变化'}><Icon name={linked ? 'calendar' : 'unlinked'} size={15} /></i>
        <i className={state === 'ok' ? 'is-ok' : state === 'pending' ? 'is-wait' : 'is-warn'} title={STATE_TEXT[state]}>{state === 'pending' ? <span className="des-dot" /> : <Icon name={state === 'ok' ? 'check' : 'warn'} size={15} />}</i>
      </span>
    </button>
  );
}

function DateCard({ view, items, on, busy, built, onEdit }: { view: OutlineView; items: OutlineItem[]; on: boolean; busy: boolean; built: boolean; onEdit: (e: OutlineEdit) => void }) {
  const any = view.blocks.some(b => b.dateState !== 'NO_DATE_FIELD');
  const marks = { on: 'check', off: 'unlinked', none: 'unlinked', warn: 'warn' } as const;
  return (
    <section className="des-group" aria-label="日期筛选">
      <header><Icon name="calendar" /><b>日期筛选</b>
        {!built && <span className="des-push"><Switch on={on} label="页面放日期筛选" disabled={busy || !any} onChange={dateFilterOn => onEdit({ dateFilterOn })} /></span>}
      </header>
      <div className="des-dates">
        {view.blocks.map(b => {
          const row = dateRow(b, items, on);
          return (
            <div key={b.id} className="des-date">
              <i className={`is-${row.mark}`}><Icon name={marks[row.mark]} size={15} /></i>
              <span><b title={b.name}>{b.name}</b><small className={row.mark === 'warn' ? 'is-warn' : ''}>{row.text}</small></span>
              {b.dates.length > 0 && on && !built ? (
                <span className="des-date-pick">
                  <select value={b.dateField ?? ''} disabled={busy} aria-label={`${b.name}用哪个日期字段筛选`} onChange={e => onEdit({ datasets: [{ dataset: b.id, dateField: e.target.value }] })}>
                    {b.dates.map(d => <option key={d.field} value={d.field}>{d.field}</option>)}
                  </select>
                  {row.total > 0 && <button type="button" className="des-link" disabled={busy} onClick={() => onEdit({ datasets: [{ dataset: b.id, linked: row.linked < row.total }] })}>{row.linked < row.total ? '全部关联' : '全部取消'}</button>}
                </span>
              ) : <span className="des-muted">{b.dates.length ? b.dateField : '—'}</span>}
            </div>
          );
        })}
      </div>
    </section>
  );
}

/** The page as a list: before the dashboard exists its outline, afterwards the charts that are on it. */
export default function OutlinePanel({ view, items, built, title, range, look, states, scope, aids, cells, turn, busy, onScope, onEdit, onFill, onDatasets }: {
  view: OutlineView; items: OutlineItem[]; built: boolean; title: string;
  /** Afterwards: the period the page opens with. */
  range: { from: string; to: string } | null;
  /** Afterwards: the page's look and arrangement; null inside when somebody made their own. */
  look: { theme: PageTheme | null; layout: PageLayout | null } | null;
  states: Record<string, ChartState>; scope: Scope; busy: boolean;
  /** Why the picked chart cannot have each reading aid; null until that is known. */
  aids: Record<AidName, string | null> | null;
  /** What the picked chart's numbers can be compared with, if it is an indicator trend. */
  cells: TrendCells | null;
  /** Counts the changes made here, refused ones too. */
  turn: number;
  onScope: (s: Scope) => void; onEdit: (e: OutlineEdit) => void; onFill: (datasetId: string) => void; onDatasets: () => void;
}) {
  const outline = view.outline;
  const filterOn = built ? items.some(i => i.dateFilter) || !!range : !!outline?.dateFilter.enabled;
  const period = outline && !built ? periodChoice(outline.dateFilter) : null;
  const theme = look ? look.theme : outline?.theme ?? null;
  const layout = look ? look.layout : outline?.layout ?? null;
  const at = scope.kind === 'dataset' ? scope.id : scope.kind === 'chart' ? items.find(i => i.id === scope.id)?.dataset : null;
  const next = view.blocks.find(b => b.id !== at && !items.some(i => i.dataset === b.id));
  const elsewhere = items.filter(i => !view.blocks.some(b => b.id === i.dataset));
  const row = (item: OutlineItem) => {
    const open = scope.kind === 'chart' && scope.id === item.id;
    const block = view.blocks.find(b => b.id === item.dataset);
    return (
      <div key={item.id}>
        <Row item={item} open={open} state={states[item.id] ?? 'pending'} filterOn={filterOn} onOpen={() => onScope(open ? { kind: 'page' } : { kind: 'chart', id: item.id })} />
        {open && (block && chartIcon(item.type)
          ? <Editor item={item} block={block} items={items} aids={aids} cells={cells} turn={turn} busy={busy} built={built} filterOn={filterOn} onEdit={onEdit} />
          : <div className="des-editor"><small className="des-muted">这张图是在自助报表里做的，请在自助报表里修改。</small></div>)}
      </div>
    );
  };
  return (
    <div className="des-outline">
      <InlineText className="des-outline-title" value={title} label="仪表盘名称" max={60} disabled={busy} onSave={t => t && onEdit({ title: t })} />
      <div className="des-assume">
        {!built && <label>给谁看<InlineText value={outline?.audience ?? ''} label="给谁看" max={60} placeholder="如 平台运营" disabled={busy} onSave={audience => onEdit({ audience })} /></label>}
        {(period || range) && (
          <label>默认时间
            <select value={period?.key ?? 'now'} disabled={busy || !filterOn} onChange={e => { const c = PERIODS.find(x => x.key === e.target.value); if (c) onEdit({ dateFilter: c.period }); }}>
              {period?.key === 'other' && <option value="other">{period.label}</option>}
              {!period && range && <option value="now">{range.from} 至 {range.to}</option>}
              {PERIODS.map(c => <option key={c.key} value={c.key}>{c.label}</option>)}
            </select>
          </label>
        )}
        <label>外观
          <select value={theme ?? ''} disabled={busy} onChange={e => onEdit({ theme: e.target.value as PageTheme })}>
            {!theme && <option value="" disabled>自定义</option>}
            {THEMES.map(t => <option key={t.id} value={t.id}>{t.label}</option>)}
          </select>
        </label>
        <label title={LAYOUTS.find(l => l.id === layout)?.hint ?? '有人在自助报表里排过；选一种会把整页重新排一遍'}>版式
          <select value={layout ?? ''} disabled={busy} onChange={e => onEdit({ layout: e.target.value as PageLayout })}>
            {!layout && <option value="" disabled>自定义</option>}
            {LAYOUTS.map(l => <option key={l.id} value={l.id} title={l.hint}>{l.label}</option>)}
          </select>
        </label>
      </div>
      {!!outline?.notes.length && !built && <div className="des-notes"><b>平台做了调整</b><ul>{outline.notes.map(n => <li key={n}>{n}</li>)}</ul></div>}
      <DateCard view={view} items={items} on={filterOn} busy={busy} built={built} onEdit={onEdit} />
      {view.blocks.map((b, n) => {
        const mine = items.filter(i => i.dataset === b.id);
        const part = outline?.datasets.find(p => p.id === b.id);
        const current = at === b.id;
        // Being worked on: what else would fit stays in reach after each chart added.
        const here = scope.kind === 'dataset' && scope.id === b.id;
        const chips = b.suggestions.length > 0 && <div className="des-suggest">{b.suggestions.map(s => <button key={s.title} type="button" disabled={busy} onClick={() => onEdit({ add: [s.add] })} title={`加一张${CHART_TYPES.find(t => t.type === s.add.type)?.label ?? '图'}`}><Icon name={((s.add.type && chartIcon(s.add.type)) || 'plus') as DesIconName} size={12} />{s.title}</button>)}</div>;
        return (
          <section key={b.id} className={`des-group ${current ? 'is-current' : ''}`} aria-label={b.name}>
            <header>
              <b>{n + 1}.</b>
              {part && !built ? <InlineText className="des-section" value={part.section} label={`${b.name}的区块名`} max={30} disabled={busy} onSave={section => section && onEdit({ datasets: [{ dataset: b.id, section }] })} /> : <b>{part?.section ?? b.name}</b>}
              {b.name !== part?.section && <small title={b.name}>{b.name}</small>}<small className="des-push">{mine.length ? `${mine.length} 张图` : '还没开始'}</small>
            </header>
            {mine.map(row)}
            {built ? (
              <div className="des-group-foot"><button type="button" className="des-btn des-btn-ghost des-btn-sm" disabled={busy} onClick={() => onScope({ kind: 'dataset', id: b.id })}><Icon name="plus" size={12} />用这个数据集加图</button></div>
            ) : mine.length ? (
              <div className="des-group-foot">
                <button type="button" className="des-btn des-btn-ghost des-btn-sm" disabled={busy} aria-expanded={here} onClick={() => onScope(here ? { kind: 'page' } : { kind: 'dataset', id: b.id })}><Icon name="plus" size={12} />在这块加图</button>
                {current && next && <button type="button" className="des-btn des-btn-ghost des-btn-sm" disabled={busy} onClick={() => onScope({ kind: 'dataset', id: next.id })}>接着做：{outline?.datasets.find(p => p.id === next.id)?.section ?? next.name}</button>}
                {here && (chips || <small className="des-muted">在下面说要加什么图。</small>)}
              </div>
            ) : (
              <div className="des-empty-block">
                {current && <span>在下面说想看什么，或点一个直接加：</span>}
                {current && chips}
                <div>
                  {!current && <button type="button" className="des-btn des-btn-sm" disabled={busy} onClick={() => onScope({ kind: 'dataset', id: b.id })}>开始做这块</button>}
                  <button type="button" className="des-btn des-btn-sm" disabled={busy} onClick={() => onFill(b.id)}><Icon name="spark" size={12} />让 AI 填这块</button>
                </div>
              </div>
            )}
          </section>
        );
      })}
      {elsewhere.length > 0 && <section className="des-group" aria-label="其他图表"><header><b>其他图表</b><small className="des-push">{elsewhere.length} 张图</small></header>{elsewhere.map(row)}</section>}
      {!built && <button type="button" className="des-btn des-more" disabled={busy} onClick={onDatasets}><Icon name="plus" size={12} />加减数据集</button>}
    </div>
  );
}
