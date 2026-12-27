import { Fragment, ReactNode, useMemo, useRef, useState } from 'react';
import type { DataEaseConversation, DataEaseDataset, DataEaseDatasetRef, DatasetProfile } from '../../api/dataease';
import { dataEaseConversationName } from '../../api/dataease';
import { datesText } from '../../utils/dataeaseOutline';
import { Found, searchNames } from '../../utils/pinyinSearch';
import Icon from './DesIcon';

/** What is known about a dataset somebody looked at. */
export type Look = DatasetProfile | 'loading' | 'error';

/** Rows drawn at first; more only when asked for. */
const ROWS = 200;
/** People keep going back to the same few; more of them would only push the rest down. */
const LATELY = 6;

function Marked({ text, found }: { text: string; found: Found | null }) {
  if (!found || found.end <= found.start) return <>{text}</>;
  return <>{text.slice(0, found.start)}<mark>{text.slice(found.start, found.end)}</mark>{text.slice(found.end)}</>;
}

/** The dataset somebody is looking at: its dates and what its fields hold. */
function Details({ dataset, look, on, onToggle, onAgain }: { dataset: DataEaseDataset; look: Look | undefined; on: boolean; onToggle: () => void; onAgain: () => void }) {
  const known = typeof look === 'object' ? look : null;
  const examples = !!known?.fields?.some(f => f.example);
  return (
    <aside className="des-details" aria-label={`数据集：${dataset.name}`}>
      <h2 title={dataset.path ? `${dataset.path} / ${dataset.name}` : dataset.name}>{dataset.name}</h2>
      <button type="button" className={`des-btn ${on ? '' : 'des-btn-primary'}`} aria-pressed={on} onClick={onToggle}>{on ? <><Icon name="check" size={14} />已选，点一下取消</> : '选用这个数据集'}</button>
      {look === 'error' ? <p className="des-muted">暂时读不到它的字段，仍可选用。<button type="button" className="des-link" onClick={onAgain}>再读一次</button></p>
        : !known ? <p className="des-muted" role="status"><span className="des-dot" /> 正在读取字段和样例…</p> : <>
          <dl><dt>日期字段</dt><dd className={known.dates.length ? '' : 'is-warn'}>{datesText(known)}</dd></dl>
          <h3>字段（{known.fields?.length ?? 0}）{!known.complete && !examples && <small><span className="des-dot" /> 正在读取样例值</small>}</h3>
          <ul className="des-fields">
            {known.fields?.map(f => <li key={f.name}><span title={f.name}>{f.name}</span><em>{f.type}</em><small title={f.example}>{f.example ?? ''}</small></li>)}
          </ul>
        </>}
    </aside>
  );
}

/** Choosing datasets: one line each, found by name or its pinyin, with a look at their fields. */
export default function DatasetPicker({ datasets, known, chosen, looks, recent, repick, busy, error, project, empty, onToggle, onLook, onRemove, onAgain, onOpen, onBegin, onCancel }: {
  datasets: DataEaseDataset[] | null;
  /** Datasets of the conversation, for names the list does not have. */
  known: DataEaseDatasetRef[];
  chosen: string[]; looks: Record<string, Look>; recent: DataEaseConversation[];
  /** Changing the datasets of an outline instead of starting one. */
  repick: boolean; busy: boolean; error: string;
  /** Which project these come from, with a way to read them again. */
  project: ReactNode;
  /** What to say when there are none at all. */
  empty: string;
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
  // Those used last come first, under a heading of their own.
  const { list, lately } = useMemo(() => {
    const all = datasets ?? [];
    const by = new Map(all.map(d => [d.id, d]));
    const first = [...new Set(recent.flatMap(c => c.datasets.map(d => d.id)))].flatMap(id => by.get(id) ?? []).slice(0, LATELY);
    return { list: [...first, ...all.filter(d => !first.includes(d))], lately: first.length };
  }, [datasets, recent]);
  const hits = useMemo(() => searchNames(list, query), [list, query]);
  const searching = !!query.trim();
  const looked = at ? list.find(d => d.id === at) ?? null : null;
  const search = (value: string) => { setQuery(value); setRows(ROWS); };
  const look = (d: DataEaseDataset) => { setAt(d.id); onLook(d); };
  const toggle = (d: DataEaseDataset) => { setAt(d.id); onToggle(d); };
  const count = !datasets ? '正在读取…' : searching ? `找到 ${hits.length} 个` : `共 ${datasets.length} 个`;
  return (
    <main className="des-pick">
      <div className="des-pick-scroll">
        <div className="des-pick-in">
          <div className="des-pick-head">
            <h1>{repick ? '加减数据集' : '选数据集'}</h1>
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
            <div className="des-list" role="group" aria-label="数据集">
              {datasets === null && error ? <p className="des-pad" role="alert">没有读到数据集：{error} <button type="button" className="des-link" onClick={onAgain}>重试</button></p>
                : datasets === null ? Array.from({ length: 10 }, (_, i) => <div key={i} className="des-row is-ghost" />)
                : !datasets.length ? <p className="des-muted des-pad">{empty}</p>
                  : !hits.length ? <p className="des-muted des-pad">没有名称含“{query.trim()}”的数据集。可以换个说法，也可以只打首字母。</p> : <>
                    {hits.slice(0, rows).map(({ item: d, found }, i) => <Fragment key={d.id}>
                      {!searching && lately > 0 && (i === 0 || i === lately) && <h2 className="des-list-head">{i === 0 ? '最近用过' : '全部数据集'}</h2>}
                      <div className={`des-row ${at === d.id ? 'is-at' : ''} ${chosen.includes(d.id) ? 'is-chosen' : ''}`}>
                        <input type="checkbox" checked={chosen.includes(d.id)} aria-label={`选用 ${d.name}`} onChange={() => toggle(d)} />
                        <button type="button" aria-expanded={at === d.id} onClick={() => look(d)}><Icon name="data" size={15} />
                          <b title={d.name}><Marked text={d.name} found={searching ? found : null} /></b>{d.path && <small title={d.path}>{d.path}</small>}
                        </button>
                      </div>
                    </Fragment>)}
                    {hits.length > rows && <button type="button" className="des-link des-list-more" onClick={() => setRows(n => n + ROWS)}>还有 {hits.length - rows} 个，继续显示</button>}
                  </>}
            </div>
            {looked ? <Details dataset={looked} look={looks[looked.id]} on={chosen.includes(looked.id)} onToggle={() => toggle(looked)} onAgain={() => onLook(looked, true)} />
              : <aside className="des-details is-empty">
                <i><Icon name="data" size={22} /></i>
                <h2>先看看再选</h2>
                <p>点一个数据集的名称，这里会显示它的内容。</p>
                <ul><li><Icon name="list" size={14} />有哪些字段</li><li><Icon name="eye" size={14} />每个字段的样例值</li><li><Icon name="calendar" size={14} />有没有日期，能不能看趋势</li></ul>
              </aside>}
          </div>
        </div>
      </div>
      <div className={`des-tray ${repick ? 'is-short' : ''}`}>
        <div className="des-tray-chips">
          {chosen.length ? <span>已选 {chosen.length} 个</span> : <span className="des-muted">勾选要用的数据集，可以选几个</span>}
          {chosen.map(id => {
            const name = datasets?.find(x => x.id === id)?.name ?? known.find(x => x.id === id)?.name ?? id;
            return <span key={id} className="des-chip"><span title={name}>{name}</span><button type="button" aria-label={`移除 ${name}`} onClick={() => onRemove(id)}><Icon name="close" size={12} /></button></span>;
          })}
          {error && datasets !== null && <span className="des-error-inline" role="alert">{error}</span>}
        </div>
        {repick ? <>
          <button type="button" className="des-btn des-btn-lg" disabled={busy} onClick={onCancel}>取消</button>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!chosen.length || busy} onClick={() => onBegin('step', '')}>{busy ? '正在更新…' : '完成'}</button>
        </> : <>
          <input className="des-want" value={want} onChange={e => setWant(e.target.value)} maxLength={200} placeholder="想看什么（可以不填），如：平台用得怎么样，哪些模块最热门" aria-label="想看什么" />
          <button type="button" className="des-btn des-btn-lg" disabled={!chosen.length || busy} onClick={() => onBegin('step', '')}>逐个数据集来做</button>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!chosen.length || busy} onClick={() => onBegin('auto', want.trim())}><Icon name="spark" />{busy ? '正在准备…' : '一键生成大纲'}</button>
        </>}
      </div>
    </main>
  );
}
