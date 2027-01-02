import { useEffect, useRef, useState } from 'react';
import { AidName, ChartUpdate, FieldValues, OutlineBlock, OutlineFilter, OutlineItem, OutlineTarget, dataEaseFieldValues } from '../../api/dataease';
import { DUAL } from '../../utils/deChart';
import { averageChange, axisChange, filterFields, filterText, isDays, measureKey, numberText, readingOf, typedNumber, valuesText } from '../../utils/dataeaseOutline';
import { Choice, InlineText } from './controls';
import Icon from './DesIcon';

type Change = Omit<ChartUpdate, 'id'>;

/** A number people type; what is no number stays in the box and is said to be none. */
export function NumberBox({ value, label, placeholder, disabled, turn, onSave }: {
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

/** The conditions of one chart, and choosing values for another one. */
export function Conditions({ item, block, off, onChange }: { item: OutlineItem; block: OutlineBlock; off: boolean; onChange: (f: OutlineFilter[]) => void }) {
  const all = item.filter ?? [];
  const mine = all.filter(f => !isDays(f));
  const fields = filterFields(block);
  const only = mine.length === 1 && (mine[0].op ?? 'in') === 'in' ? mine[0].field : '';
  const [field, setField] = useState(only);
  const [found, setFound] = useState<FieldValues | null>(null);
  const [error, setError] = useState('');
  const had = (name: string) => all.find(f => f.field === name && (f.op ?? 'in') === 'in')?.values ?? [];
  const [picked, setPicked] = useState<string[]>(() => had(only));
  const [query, setQuery] = useState('');
  /** Values that are not on the list: from a condition there already, or typed here. */
  const [typed, setTyped] = useState<string[]>(() => had(only));
  useEffect(() => {
    if (!field) return;
    const stop = new AbortController();
    setFound(null); setError(''); setQuery('');
    dataEaseFieldValues(block.id, field, stop.signal).then(setFound)
      // Without the list people can still type what they are after.
      .catch(e => { if (!stop.signal.aborted) { setError((e as Error).message); setFound({ values: [] }); } });
    return () => stop.abort();
  }, [block.id, field]);
  const choose = (name: string) => { setPicked(had(name)); setTyped(had(name)); setField(name); };
  const save = () => {
    const rest = all.filter(f => !(f.field === field && (f.op ?? 'in') === 'in'));
    onChange(picked.length ? [...rest, { field, op: 'in', values: picked }] : rest);
  };
  const known = found?.values ?? [];
  const q = query.trim();
  const listed = [...typed.filter(v => !known.includes(v)), ...known].filter(v => !q || v.toLowerCase().includes(q.toLowerCase()));
  // The list only has what was there lately; the platform says so when nothing matches a typed value.
  const own = !!found && !!q && !known.includes(q) && !typed.includes(q);
  const add = () => { setTyped(t => [q, ...t]); setPicked(p => [...p, q]); setQuery(''); };
  if (item.note) return <p>{item.note}</p>;
  return <>
    {mine.map(f => (
      <span key={`${f.field}-${f.op}`} className="des-cond">
        <button type="button" disabled={off || (f.op ?? 'in') !== 'in'} title={filterText(f)} onClick={() => choose(f.field)}>{filterText(f)}</button>
        <button type="button" className="des-icon-btn" disabled={off} aria-label={`去掉条件 ${filterText(f)}`} onClick={() => onChange(all.filter(x => x !== f))}><Icon name="close" size={12} /></button>
      </span>
    ))}
    <h5>{mine.length ? '改条件，或再加一个' : '只看哪一类里的'}</h5>
    <select value={field} disabled={off} aria-label="按哪个字段只看一部分" onChange={e => choose(e.target.value)}>
      <option value="">选一个字段</option>
      {fields.map(d => <option key={d.name} value={d.name}>{d.name}{d.values !== null ? `（${valuesText(d.values)}）` : ''}</option>)}
    </select>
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
        <button type="button" className="des-btn des-btn-primary des-btn-sm" disabled={off || !found || !picked.length && !had(field).length} onClick={save}>{picked.length ? `只看这 ${picked.length} 个` : '看全部'}</button>
      </div>
    )}
  </>;
}

const Line = ({ name, why, children }: { name: string; why?: string | null; children: React.ReactNode }) => (
  <div className="des-set"><span>{name}</span><div>{children}</div>{why && <small>{why}</small>}</div>
);

const PLACES: [number, string][] = [[-1, '自动'], [0, '0'], [1, '1'], [2, '2']];
/** Types without an axis to put bounds, marks or lines on. */
const PLAIN = ['indicator', 'table-normal', 'table-info'];

/** Numbers, marks and lines of one chart; what does not fit it says why. */
export function Marks({ item, aids, labelled, off, turn, onChange }: {
  item: OutlineItem; aids: Record<AidName, string | null> | null;
  /** Whether the chart says its numbers now, chosen or not. */
  labelled: boolean; off: boolean; turn: number; onChange: (c: Change) => void;
}) {
  if (!aids) return <p><span className="des-dot" /> 正在看这张图能加什么…</p>;
  const r = readingOf(item);
  const dual = item.type === DUAL;
  const across = item.type.endsWith('-horizontal') ? '横轴' : '纵轴';
  const targets = (next: OutlineTarget[]) => onChange({ targets: next });
  const pair = (name: string, on: boolean, why: string | null, set: (v: boolean) => void) => (
    <Line name={name} why={why}><div className="des-seg"><Choice on={on} why={why} disabled={off} onClick={() => !on && set(true)}>有</Choice><Choice on={!on} disabled={off} onClick={() => on && set(false)}>没有</Choice></div></Line>
  );
  const bounds = (right: boolean) => {
    const key = right ? 'axisRight' : 'axis';
    const name = dual ? (right ? '右轴' : '左轴') : across;
    const now = r[key];
    return (
      <Line key={key} name={`${name}范围`}>
        <div className="des-bounds">
          <NumberBox value={now?.min} label={`${name}最小值`} placeholder="自动" disabled={off} turn={turn} onSave={v => onChange({ [key]: axisChange(now, 'min', v) })} />
          <span>到</span>
          <NumberBox value={now?.max} label={`${name}最大值`} placeholder="自动" disabled={off} turn={turn} onSave={v => onChange({ [key]: axisChange(now, 'max', v) })} />
          {now && <button type="button" className="des-link" disabled={off} onClick={() => onChange({ [key]: {} })}>恢复自动</button>}
        </div>
      </Line>
    );
  };
  const places = !aids.places && (
    <Line name="小数位"><div className="des-seg">{PLACES.map(([n, label]) => <Choice key={n} on={(r.places ?? -1) === n} disabled={off} onClick={() => (r.places ?? -1) !== n && onChange({ places: n })}>{label}</Choice>)}</div></Line>
  );
  if (PLAIN.includes(item.type)) return places || <p>{aids.places}</p>;
  const averaged = item.measures.length > 1 ? (
    <Line name="平均线" why={aids.average}>
      <div className="des-seg">
        <Choice on={!r.average.length} disabled={off} onClick={() => r.average.length > 0 && onChange({ average: [] })}>没有</Choice>
        {item.measures.map(m => {
          const name = measureKey(m);
          return <Choice key={name} on={r.average.includes(name)} why={aids.average} disabled={off} onClick={() => onChange({ average: averageChange(item, name) })}>{name.replace(/\*$/, '')}</Choice>;
        })}
      </div>
    </Line>
  ) : pair('平均线', r.average.length > 0, aids.average, v => onChange({ average: v ? [measureKey(item.measures[0])] : [] }));
  // What does not go with this type takes one line together; what is set stays within reach.
  const without = ([['显示数值', aids.numbers, false], ['最高最低', aids.extremes, r.extremes], ['平均线', aids.average, r.average.length > 0], ['目标线', aids.target, r.targets.length > 0]] as [string, string | null, boolean][])
    .flatMap(([name, why, on]) => (why && !on ? [{ name, why }] : []));
  const has = (name: string) => !without.some(w => w.name === name);
  return <>
    {has('显示数值') && pair('显示数值', r.numbers ?? labelled, aids.numbers, v => onChange({ numbers: v }))}
    {has('最高最低') && pair('最高最低', r.extremes, aids.extremes, v => onChange({ extremes: v }))}
    {has('平均线') && averaged}
    {has('目标线') && <Line name="目标线" why={aids.target}>
      {r.targets.map((t, i) => {
        const change = (c: Partial<OutlineTarget> | null) => targets(r.targets.flatMap((x, at) => (at !== i ? [x] : c ? [{ ...x, ...c }] : [])));
        return (
          <div key={`${t.name}-${t.value}-${i}`} className="des-bounds">
            <NumberBox value={t.value} label={`目标线「${t.name}」的数值`} placeholder="数值" disabled={off} turn={turn} onSave={v => change(v === null ? null : { value: v })} />
            <InlineText value={t.name ?? ''} label="目标线的名字" max={20} disabled={off} onSave={name => name && change({ name })} />
            {dual && <select value={t.axis ?? 'left'} disabled={off} aria-label={`目标线「${t.name}」按哪个轴`} onChange={e => change({ axis: e.target.value as 'left' | 'right' })}><option value="left">左轴</option><option value="right">右轴</option></select>}
            <button type="button" className="des-icon-btn" disabled={off} aria-label={`去掉目标线 ${t.name}`} onClick={() => change(null)}><Icon name="close" size={12} /></button>
          </div>
        );
      })}
      {!aids.target && r.targets.length < 2 && <NumberBox key={r.targets.length} value={null} label="加一条目标线，填数值" placeholder={r.targets.length ? '再加一条，填数值' : '填数值，如 1500'} disabled={off} turn={turn} onSave={v => v !== null && targets([...r.targets, { value: v, name: r.targets.length ? '目标 2' : '目标' }])} />}
    </Line>}
    {(!aids.axis || places) && (
      <details className="des-fold" open={!!r.axis || !!r.axisRight || (r.places ?? -1) >= 0}>
        <summary>坐标范围、小数位</summary>
        {!aids.axis && bounds(false)}
        {!aids.axis && dual && bounds(true)}
        {places}
      </details>
    )}
    {without.length > 0 && <details className="des-fold"><summary>{without.map(w => w.name).join('、')}不适合这张图</summary><ul>{without.map(w => <li key={w.name}><b>{w.name}</b>{w.why}</li>)}</ul></details>}
  </>;
}
