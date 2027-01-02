import { Fragment, ReactNode, useMemo, useRef, useState } from 'react';
import type { DataEaseConversation, DataEaseDataset, DataEaseDatasetRef, DatasetNames, DatasetProfile } from '../../api/dataease';
import { dataEaseConversationName } from '../../api/dataease';
import { datesText } from '../../utils/dataeaseOutline';
import { addWish, barred, Foreign, foreignText, lastOnes, MOST_DATASETS, RENAME, unchecked } from '../../utils/datasetPick';
import { Found, searchNames } from '../../utils/pinyinSearch';
import Icon from './DesIcon';
import useListedNames from './useListedNames';

/** What is known about a dataset somebody looked at. */
export type Look = DatasetProfile | 'loading' | 'error';

const SLOW = '最近取数超过 30 秒';

/** Rows drawn at first; more only when asked for. */
const ROWS = 200;
/** People keep going back to the same few; more of them would only push the rest down. */
const LATELY = 6;

function Marked({ text, found }: { text: string; found: Found | null }) {
  if (!found || found.end <= found.start) return <>{text}</>;
  return <>{text.slice(0, found.start)}<mark>{text.slice(found.start, found.end)}</mark>{text.slice(found.end)}</>;
}

/** The dataset somebody is looking at: what it has to show, what to ask, or why it cannot be picked. */
function Details({ dataset, look, foreign, off, full, on, onToggle, onAgain, onAsk }: {
  dataset: DataEaseDataset; look: Look | undefined; foreign: string[]; off: boolean;
  /** As many are chosen as there can be. */
  full: boolean; on: boolean; onToggle: () => void; onAgain: () => void; onAsk?: (ask: string) => void;
}) {
  const known = typeof look === 'object' ? look : null;
  const fields = known?.fields ?? [];
  const numbers = fields.filter(f => f.number);
  const groups = fields.filter(f => !f.number);
  const names = (list: typeof fields) => <div className="des-names">{list.map(f => <span key={f.name} className={foreign.includes(f.name) ? 'is-no' : ''} title={f.example ? `如：${f.example}` : undefined}>{f.name}{f.type === '日期' && '（日期）'}</span>)}</div>;
  return (
    <aside className="des-details" aria-label={`数据集：${dataset.name}`}>
      <h2 title={dataset.path ? `${dataset.path} / ${dataset.name}` : dataset.name}>{dataset.name}</h2>
      {off ? <div className="des-barred" role="status"><b>不能选：{foreignText(foreign)}</b><p>{RENAME}</p><button type="button" className="des-link" onClick={onAgain}>改好了，重新核对</button></div>
        : <button type="button" className={`des-btn ${on ? '' : 'des-btn-primary'}`} aria-pressed={on} disabled={!on && full} onClick={onToggle}>{on ? <><Icon name="check" size={14} />已选，点一下取消</> : full ? `最多选 ${MOST_DATASETS} 个` : '选用这个数据集'}</button>}
      {look === 'error' ? <p className="des-muted">没有读到它的字段，还不能确定能不能选。<button type="button" className="des-link" onClick={onAgain}>再读一次</button></p>
        : !known ? <p className="des-muted" role="status"><span className="des-dot" /> 正在读取字段…</p> : <>
          {!off && !!onAsk && !!known.asks?.length && <><h3>可以这样问，点一下填进去</h3><div className="des-asks">{known.asks.map(a => <button key={a} type="button" onClick={() => onAsk(a)}>{a}</button>)}</div></>}
          <h3>可以看的数</h3>{numbers.length ? names(numbers) : <p className="des-muted">没有数值字段，可以数有多少条。</p>}
          <h3>可以按这些分</h3>{names(groups)}
          <dl><dt>日期字段</dt><dd className={known.dates.length ? '' : 'is-warn'}>{datesText(known)}</dd>{known.slow && <><dt>取数</dt><dd className="is-warn">{SLOW}，出图要多等一会儿</dd></>}</dl>
        </>}
    </aside>
  );
}

/**
 * Choosing datasets: one line each, found by name or its pinyin, with a look at their fields. Only
 * those whose fields all have Chinese names can be picked; the others stay in the list and say why.
 */
export default function DatasetPicker({ datasets, known, chosen, looks, foreign, slow, kept, recent, repick, busy, error, project, empty, onNames, onToggle, onLook, onRemove, onAgain, onOpen, onBegin, onCancel }: {
  datasets: DataEaseDataset[] | null;
  /** Datasets of the conversation, for names the list does not have. */
  known: DataEaseDatasetRef[];
  chosen: string[]; looks: Record<string, Look>; foreign: Foreign;
  /** Datasets that took long to answer lately. */
  slow: string[];
  /** Datasets the page uses already: whatever their fields are called, these stay usable. */
  kept: string[];
  recent: DataEaseConversation[];
  /** Changing the datasets of an outline instead of starting one. */
  repick: boolean; busy: boolean; error: string;
  /** Which project these come from, with a way to read them again. */
  project: ReactNode;
  /** What to say when there are none at all. */
  empty: string;
  onNames: (found: DatasetNames[]) => void;
  onToggle: (d: DataEaseDataset) => void; onLook: (d: DataEaseDataset, again?: boolean) => void; onRemove: (id: string) => void;
  /** Reads the list once more after it did not come. */
  onAgain: () => void;
  onOpen: (conversationId: string) => void; onBegin: (mode: 'auto' | 'step', want: string) => void; onCancel: () => void;
}) {
  const [text, setText] = useState('');
  const [query, setQuery] = useState('');
  const composing = useRef(false);
  const [at, setAt] = useState<string | null>(null);
  const [rows, setRows] = useState(ROWS);
  const [want, setWant] = useState('');
  const wish = useRef<HTMLInputElement>(null);
  const scroll = useRef<HTMLDivElement>(null);
  // What was known when the list was drawn: a row that turns out to be no choice stays where it is
  // until the next search, instead of moving away from under somebody's pointer.
  const settled = useRef(foreign);
  const latest = useRef(foreign);
  latest.current = foreign;
  // Those used last come first, under a heading of their own; those nobody can pick come last.
  const { list, lately } = useMemo(() => {
    settled.current = latest.current;
    const all = datasets ?? [];
    const by = new Map(all.map(d => [d.id, d]));
    const first = [...new Set(recent.flatMap(c => c.datasets.map(d => d.id)))].flatMap(id => by.get(id) ?? []).filter(d => !barred(d.id, settled.current, kept)).slice(0, LATELY);
    return { list: [...first, ...lastOnes(all.filter(d => !first.includes(d)), settled.current, kept)], lately: first.length };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [datasets, recent, query]);
  const hits = useMemo(() => {
    const found = searchNames(list, query);
    return query.trim() ? [...found.filter(h => !barred(h.item.id, settled.current, kept)), ...found.filter(h => barred(h.item.id, settled.current, kept))] : found;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [list, query]);
  const drawn = useMemo(() => hits.slice(0, rows), [hits, rows]);
  useListedNames(scroll, drawn, id => foreign[id] !== undefined || kept.includes(id), onNames);
  const open = unchecked(chosen, foreign, kept);
  const wait = open.some(id => looks[id] !== 'error');
  const ready = chosen.length > 0 && !open.length && !busy;
  const searching = !!query.trim();
  const looked = at ? list.find(d => d.id === at) ?? null : null;
  const search = (value: string) => { setQuery(value); setRows(ROWS); };
  const look = (d: DataEaseDataset) => { setAt(d.id); onLook(d); };
  const toggle = (d: DataEaseDataset) => { setAt(d.id); onToggle(d); };
  const full = chosen.length >= MOST_DATASETS;
  const name = (id: string) => datasets?.find(x => x.id === id)?.name ?? known.find(x => x.id === id)?.name ?? id;
  const count = !datasets ? '正在读取…' : searching ? `找到 ${hits.length} 个` : `共 ${datasets.length} 个`;
  return (
    <main className="des-pick">
      <div className="des-pick-scroll">
        <div className="des-pick-in">
          <div className="des-pick-head">
            <h1>{repick ? '加减数据集' : '选数据集'}</h1>
            <small>最多 {MOST_DATASETS} 个，字段都是中文名的才能选</small>
            <span role="status">{count}</span>
            <label className="des-search">
              <Icon name="search" size={15} />
              <input type="search" value={text} autoFocus placeholder="搜数据集名称，支持拼音，如 yhlc" aria-label="搜索数据集名称"
                // What an input method has not finished yet is no search.
                onCompositionStart={() => { composing.current = true; }}
                onCompositionEnd={e => { composing.current = false; search(e.currentTarget.value); }}
                onChange={e => { setText(e.target.value); if (!composing.current) search(e.target.value); }} />
            </label>
          </div>
          {repick ? <p className="des-pick-note">留下的数据集，已经做好的图不会变；去掉的数据集，它的图会一起去掉。</p> : project}
          {recent.length > 0 && !searching && !repick && (
            <div className="des-recent" aria-label="继续最近的仪表盘">
              <span>继续最近的</span>
              {recent.slice(0, 4).map(c => (
                <button key={c.conversationId} type="button" title={`${dataEaseConversationName(c)}\n${c.datasets.map(d => d.name).join('、')}`} onClick={() => onOpen(c.conversationId)}>
                  {!c.dashboardId && <em className="des-lib-draft">草稿</em>}<span>{dataEaseConversationName(c)}</span>
                </button>
              ))}
            </div>
          )}
          <div className="des-pick-split">
            <div className="des-list" role="group" aria-label="数据集" ref={scroll}>
              {datasets === null && error ? <p className="des-pad" role="alert">没有读到数据集：{error} <button type="button" className="des-link" onClick={onAgain}>重试</button></p>
                : datasets === null ? Array.from({ length: 10 }, (_, i) => <div key={i} className="des-row is-ghost" />)
                : !datasets.length ? <p className="des-muted des-pad">{empty}</p>
                  : !hits.length ? <p className="des-muted des-pad">没有名称含“{query.trim()}”的数据集。可以换个说法，也可以只打首字母。</p> : <>
                    {drawn.map(({ item: d, found }, i) => { const off = barred(d.id, foreign, kept); const on = chosen.includes(d.id); return <Fragment key={d.id}>
                      {!searching && lately > 0 && (i === 0 || i === lately) && <h2 className="des-list-head">{i === 0 ? '最近用过' : '全部数据集'}</h2>}
                      <div data-id={d.id} className={`des-row ${at === d.id ? 'is-at' : ''} ${on ? 'is-chosen' : ''} ${off ? 'is-off' : ''}`}>
                        <input type="checkbox" checked={on} disabled={off || !on && full} title={off ? '字段不是中文名，不能选' : !on && full ? `最多选 ${MOST_DATASETS} 个，先去掉一个` : undefined} aria-label={`选用 ${d.name}`} onChange={() => toggle(d)} />
                        <button type="button" aria-expanded={at === d.id} onClick={() => look(d)}><Icon name="data" size={15} />
                          <b title={d.name}><Marked text={d.name} found={searching ? found : null} /></b>{off ? <small className="is-no" title={foreign[d.id]!.join('、')}>不能选：{foreignText(foreign[d.id]!)}</small> : d.path && <small title={d.path}>{d.path}</small>}{!off && slow.includes(d.id) && <em title={`${SLOW}，出图要多等一会儿`}>取数慢</em>}
                        </button>
                      </div>
                    </Fragment>; })}
                    {hits.length > rows && <button type="button" className="des-link des-list-more" onClick={() => setRows(n => n + ROWS)}>还有 {hits.length - rows} 个，继续显示</button>}
                  </>}
            </div>
            {looked ? <Details dataset={looked} look={looks[looked.id]} foreign={foreign[looked.id] ?? []} off={barred(looked.id, foreign, kept)} full={full} on={chosen.includes(looked.id)}
              onToggle={() => toggle(looked)} onAgain={() => onLook(looked, true)} onAsk={repick ? undefined : a => { setWant(w => addWish(w, a)); wish.current?.focus(); }} />
              : <aside className="des-details is-empty">
                <i><Icon name="data" size={22} /></i>
                <h2>先看看再选</h2>
                <p>点一个数据集的名称，这里会显示它的内容。</p>
                <ul><li><Icon name="list" size={14} />有哪些数、能按什么分</li><li><Icon name="bulb" size={14} />可以怎么问</li><li><Icon name="calendar" size={14} />有没有日期，能不能看趋势</li></ul>
              </aside>}
          </div>
        </div>
      </div>
      <div className={`des-tray ${repick ? 'is-short' : ''}`}>
        <div className="des-tray-chips">
          {chosen.length ? <span>已选 {chosen.length} 个</span> : <span className="des-muted">勾选要用的数据集，最多 {MOST_DATASETS} 个</span>}
          {chosen.map(id => <span key={id} className={`des-chip ${open.includes(id) ? 'is-open' : ''}`}>{open.includes(id) && looks[id] !== 'error' && <span className="des-dot" />}<span title={name(id)}>{name(id)}</span><button type="button" aria-label={`移除 ${name(id)}`} onClick={() => onRemove(id)}><Icon name="close" size={12} /></button></span>)}
          {open.length > 0 && <span className="des-muted" role="status">{wait ? '正在核对字段名，几秒就好…' : `没有读到「${name(open[0])}」的字段，请再读一次或换一个`}</span>}
          {error && datasets !== null && <span className="des-error-inline" role="alert">{error}</span>}
        </div>
        {repick ? <>
          <button type="button" className="des-btn des-btn-lg" disabled={busy} onClick={onCancel}>取消</button>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!chosen.length || open.length > 0 || busy} onClick={() => onBegin('step', '')}>{busy ? '正在更新…' : '完成'}</button>
        </> : <>
          <input className="des-want" ref={wish} value={want} onChange={e => setWant(e.target.value)} maxLength={200} placeholder="想看什么（可以不填），如：平台用得怎么样，哪些模块最热门" aria-label="想看什么"
            onKeyDown={e => { if (e.key === 'Enter' && !e.nativeEvent.isComposing && ready) onBegin('auto', want.trim()); }} />
          <button type="button" className="des-btn des-btn-lg" disabled={!ready} title="先进大纲页，一句一句说想看什么" onClick={() => onBegin('step', '')}>先说想法</button>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!ready} onClick={() => onBegin('auto', want.trim())}><Icon name="spark" />{busy ? '正在准备…' : want.trim() ? '按我说的生成大纲' : '自动生成大纲'}</button>
        </>}
      </div>
    </main>
  );
}
