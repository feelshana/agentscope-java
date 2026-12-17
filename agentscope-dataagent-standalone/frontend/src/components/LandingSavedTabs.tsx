import React, { useEffect, useRef, useState } from 'react';
import { checkTopics, type SavedQuestion, type SavedQuery, type Topic } from '../api/savedQueries';
import { listGroupPage, type GroupPage } from '../api/datasets';
import { useHistoryState, reportError } from './SessionState';
import { Dialog, Confirm } from './SessionActions';
import Icon from './Icon';
import { pendingTopics, savedPageSize } from '../utils/sessionHistory';

export function SaveButton({ item }: { item: SavedQuestion }) {
  const state = useHistoryState();
  const pending = state.pending.has(item.sourceAnswerId);
  const marked = state.stars.has(item.sourceAnswerId) || state.saving.has(item.sourceAnswerId);
  const label = state.loadFailed ? '重试加载收藏' : marked ? '取消收藏' : '收藏为常用查询';
  return <button type="button" title={label} data-tooltip={label} aria-label={label} aria-pressed={marked}
    disabled={pending || state.loading} className="answer-action-button history-star"
    onClick={() => state.loadFailed ? state.reload() : void state.toggle(item)}><Icon name="star" /></button>;
}

function EditSaved({ item, close }: { item: SavedQuery; close: () => void }) {
  const { edit } = useHistoryState();
  const [value, setValue] = useState(item);
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<GroupPage>();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    const ac = new AbortController();
    const timer = setTimeout(() => {
      listGroupPage({ page, size: 20, listing: 'CHAT', search }, ac.signal).then(rows => {
        if (!ac.signal.aborted) { setResult(rows); setError(''); }
      }).catch(() => { if (!ac.signal.aborted) setError('主题加载失败，请重试'); });
    }, search ? 300 : 0);
    return () => { clearTimeout(timer); ac.abort(); };
  }, [search, page]);
  return <Dialog title="编辑收藏" close={() => !busy && close()}>
    <form onSubmit={async e => {
      e.preventDefault();
      if (busy) return;
      setBusy(true);
      try { await edit(value); close(); }
      catch (e) { setError(e instanceof Error ? e.message : '保存失败'); setBusy(false); }
    }}>
      <label>收藏名称<input autoFocus maxLength={160} required value={value.title} onChange={e => setValue({...value,title:e.target.value})} /></label>
      <label>分析主题<input placeholder="搜索分析主题" type="search" value={search} onChange={e => { setSearch(e.target.value); setPage(0); }} /></label>
      <select aria-label="选择收藏的分析主题" value={value.needsSelection ? '__choose__' : value.groupId || ''} onChange={e => {
        const id = e.target.value;
        setValue({...value,needsSelection:false,groupId:id || null,groupName:result?.items.find(g => g.id === id)?.name});
      }}>
        {value.needsSelection && <option value="__choose__" disabled>原问题使用了多个主题，请重选</option>}
        <option value="">普通聊天</option>
        {value.groupId && !result?.items.some(g => g.id === value.groupId) && <option value={value.groupId}>{value.groupName || '原分析主题'}</option>}
        {result?.items.map(g => <option value={g.id} key={g.id} disabled={!g.canQuery}>{g.name}</option>)}
      </select>
      {result && result.total > 20 && <div><button type="button" className="da-btn" disabled={!page} onClick={() => setPage(page-1)}>上一页</button>
        <button type="button" className="da-btn" disabled={(page+1)*20 >= result.total} onClick={() => setPage(page+1)}>下一页</button></div>}
      <label>查询问题<textarea rows={5} maxLength={4000} required value={value.question} onChange={e => setValue({...value,question:e.target.value})} /></label>
      {error && <p role="alert">{error}</p>}
      <footer><button type="button" className="da-btn" disabled={busy} onClick={close}>取消</button>
        <button className="da-btn da-btn-primary" disabled={busy || !value.title.trim() || !value.question.trim()}>保存</button></footer>
    </form>
  </Dialog>;
}

const savedCollapsedSize = 3;

function SavedCards({ draft, fill, expanded }: { draft: string; fill: (item: SavedQuery, topic?: Topic) => void; expanded: boolean }) {
  const { saved, toggle, pending, used } = useHistoryState();
  const [limit, setLimit] = useState(savedPageSize);
  const scrollRef = useRef<HTMLDivElement>(null);
  const [editing, setEditing] = useState<SavedQuery>();
  const [replace, setReplace] = useState<SavedQuery>();
  const [topics, setTopics] = useState<Record<string, Topic | null>>({});
  const [failure, setFailure] = useState(false);
  const [choosing, setChoosing] = useState(false);
  const activePick = useRef<AbortController>();
  const latestDraft = useRef(draft);
  latestDraft.current = draft;
  useEffect(() => () => activePick.current?.abort(), []);
  useEffect(() => {
    if (!expanded) {
      setLimit(savedPageSize);
      if (scrollRef.current) scrollRef.current.scrollTop = 0;
    }
  }, [expanded]);
  const visibleLimit = expanded ? limit : savedCollapsedSize;
  const rows = saved.slice(0, visibleLimit);
  const wanted = JSON.stringify(pendingTopics(rows, topics));
  useEffect(() => {
    if (wanted === '[]' || failure) return;
    const ids = JSON.parse(wanted) as string[];
    const ac = new AbortController();
    checkTopics(ids, ac.signal).then(result => {
      if (!ac.signal.aborted) setTopics(old => ({ ...old, ...Object.fromEntries(ids.map(id => [id, result.find(t => t.id === id) ?? null])) }));
    }).catch(() => { if (!ac.signal.aborted) setFailure(true); });
    return () => ac.abort();
  }, [wanted, failure]);
  async function pick(item: SavedQuery) {
    const controller = new AbortController();
    activePick.current?.abort();
    activePick.current = controller;
    setChoosing(true);
    try {
      const topic = item.groupId ? (await checkTopics([item.groupId], controller.signal))[0] : undefined;
      if (controller.signal.aborted) return;
      if (latestDraft.current.trim() && latestDraft.current !== draft) { setReplace(item); return; }
      if (item.groupId) setTopics(old => ({...old, [item.groupId!]: topic ?? null}));
      fill(item, topic);
      void used(item);
    } catch (e) { if (!controller.signal.aborted) reportError(e); }
    finally { if (!controller.signal.aborted) setChoosing(false); }
  }
  if (!saved.length) return <div className="saved-empty">点击回答下方的 ☆，把常用问题收藏到这里。</div>;
  return <>
    {failure && <button className="da-btn" onClick={() => setFailure(false)}>主题核对失败，点击重试</button>}
    <div ref={scrollRef} className={`saved-scroll${expanded ? ' is-expanded' : ''}`} onScroll={e => {
      const el = e.currentTarget;
      if (expanded && limit < saved.length && el.scrollHeight - el.clientHeight - el.scrollTop < 28) setLimit(limit + savedPageSize);
    }}>
      <div className="saved-grid">{rows.map(item => {
        const topic = item.groupId ? topics[item.groupId] : undefined;
        const label = item.needsSelection ? '多个分析主题，使用时请重选'
          : topic === null ? ['原分析主题已不可用', item.groupName].filter(Boolean).join(' · ')
          : topic?.name || item.groupName || (item.groupId ? '核对主题中…' : '普通聊天');
        return <div className="saved-card" key={item.id}>
          <button className="saved-main" disabled={choosing} title={item.question}
            onClick={() => draft.trim() && draft !== item.question ? setReplace(item) : void pick(item)}>
            <strong>{item.title}</strong>
            <span className="saved-info"><Icon name="book" size="sm" />
              <span title={label} className={topic === null ? 'is-missing' : ''}>{label}</span>
              {topic?.shared && <small>同事共享</small>}<b>填入 <Icon name="chevron" size="sm" /></b>
            </span>
          </button>
          <div className="saved-actions">
            <button title="编辑收藏" aria-label="编辑收藏" onClick={() => setEditing(item)}><Icon name="edit" size="sm" /></button>
            <button title="取消收藏" aria-label="取消收藏" disabled={pending.has(item.sourceAnswerId)} onClick={() => void toggle(item)}><Icon name="star" size="sm" /></button>
          </div>
        </div>;
      })}</div>
      {expanded && limit < saved.length && <button className="saved-more" onClick={() => setLimit(limit + savedPageSize)}>加载更多 · {rows.length} / {saved.length}</button>}
    </div>
    {editing && <EditSaved item={editing} close={() => setEditing(undefined)} />}
    {replace && <Confirm title="替换输入框内容？" text="当前输入的问题尚未发送，填入收藏会覆盖已有内容。" action="替换" close={() => setReplace(undefined)} confirm={() => void pick(replace)} />}
  </>;
}

export function LandingSavedTabs({ children, draft, fill, hasStarters }: {
  children: React.ReactNode; draft: string; hasStarters: boolean; fill: (item: SavedQuery, topic?: Topic) => void;
}) {
  const { saved, loading, loadFailed, reload } = useHistoryState();
  const [selected, select] = useState<boolean>();
  const [expanded, setExpanded] = useState(false);
  const showSaved = selected ?? saved.length > 0;
  const canExpand = showSaved && !loadFailed && saved.length > savedCollapsedSize;
  const isExpanded = expanded && canExpand;
  if (!saved.length && !hasStarters && !loadFailed) return <>{children}</>;
  return <section className="saved-tabs">
    <div className="saved-header">
      <div className="saved-tabbar">
        <button aria-pressed={showSaved} onClick={() => select(true)}><Icon name="star" size="sm" />我的收藏 {loading ? '' : `(${saved.length})`}</button>
        <button aria-pressed={!showSaved} onClick={() => select(false)}>推荐问题</button>
      </div>
      {canExpand && <div className="saved-header-right">
        {isExpanded && saved.length > savedPageSize && <span className="saved-scroll-hint">向下滚动查看更多</span>}
        <button type="button" className="saved-toggle" aria-expanded={isExpanded} onClick={() => setExpanded(v => !v)}>
          <span>{isExpanded ? '收起' : `查看更多 (${saved.length})`}</span>
          <Icon name="chevron" size="sm" />
        </button>
      </div>}
    </div>
    {loadFailed && <button className="da-btn" onClick={reload}>收藏加载失败，点击重试</button>}
    {showSaved && !loadFailed
      ? <SavedCards draft={draft} fill={fill} expanded={isExpanded} /> : <div className="saved-scroll">{children}</div>}
  </section>;
}
