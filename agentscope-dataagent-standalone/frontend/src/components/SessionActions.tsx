import React, { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import Icon from './Icon';
import { useHistoryState } from './SessionState';

export function Dialog({ title, close, children }: { title: string; close: () => void; children: React.ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return createPortal(<dialog className="history-dialog" ref={ref} aria-label={title} onCancel={e => { e.preventDefault(); close(); }}>
    <h3>{title}</h3>{children}
  </dialog>, document.body);
}

export function Confirm({ title, text, action, close, confirm, danger = false }: {
  title: string; text: string; action: string; close: () => void; confirm: () => void; danger?: boolean;
}) {
  return <Dialog title={title} close={close}><p>{text}</p>
    <footer><button className="da-btn" onClick={close}>取消</button>
      <button className={danger ? 'rail-batch-delete' : 'da-btn da-btn-primary'} onClick={() => { close(); confirm(); }}>{action}</button></footer>
  </Dialog>;
}

export function SessionActions({ id, title, pinned, header, active, open }: {
  id: string; title: string; pinned: boolean; header?: boolean; active?: boolean; open?: () => void;
}) {
  const { patch, remove, setBatch } = useHistoryState();
  const [editing, setEditing] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const [pos, setPos] = useState<{top: number; left: number} | null>(null);
  const cancel = useRef(false);
  const menu = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!pos) return;
    function outside(e: Event) {
      if (!menu.current?.contains(e.target as Node) && !trigger.current?.contains(e.target as Node)) setPos(null);
    }
    function escape(e: KeyboardEvent) { if (e.key === 'Escape') { setPos(null); trigger.current?.focus(); } }
    document.addEventListener('pointerdown', outside);
    document.addEventListener('keydown', escape);
    window.addEventListener('scroll', outside, true);
    menu.current?.querySelector('button')?.focus({ preventScroll: true });
    return () => {
      document.removeEventListener('pointerdown', outside);
      document.removeEventListener('keydown', escape);
      window.removeEventListener('scroll', outside, true);
    };
  }, [pos]);
  const startEdit = () => { cancel.current = false; setEditing(true); };
  const pin = () => void patch(id, { pinned: !pinned });
  const pinLabel = pinned ? '取消置顶' : '置顶会话';
  if (editing) return <input className="history-inline" aria-label="会话名称" autoFocus defaultValue={title} maxLength={160}
    onFocus={e => e.target.select()} onKeyDown={e => {
      if (e.nativeEvent.isComposing) return;
      if (e.key === 'Escape') { cancel.current = true; e.currentTarget.blur(); }
      if (e.key === 'Enter') e.currentTarget.blur();
    }} onBlur={e => {
      const value = e.target.value.trim();
      setEditing(false);
      if (!cancel.current && value && value !== title) void patch(id, { title: value });
    }} />;
  return <>
    <button className={header ? 'history-head-title' : 'rail-session-open'} title={header ? '点击重命名会话' : undefined}
      aria-current={active ? 'page' : undefined} onDoubleClick={startEdit} onClick={e => {
        if (header) return startEdit();
        if (!active && e.detail <= 1) open?.();
      }}>
      {!header && pinned && <Icon name="pin" size="sm" />}
      <span className="rail-session-title">{title}</span>
    </button>
    {header && <button className="history-pin" title={pinLabel} aria-pressed={pinned} onClick={pin}><Icon name="pin" size="sm" />{pinned ? '已置顶' : '置顶'}</button>}
    <button className={header ? 'history-action' : 'history-action rail-more'} ref={trigger} aria-label={`更多操作：${title}`}
      aria-expanded={!!pos} onClick={e => {
        const r = e.currentTarget.getBoundingClientRect();
        setPos(pos ? null : { top: r.bottom + 186 > innerHeight ? Math.max(5,r.top - 180) : r.bottom + 4,
          left: Math.max(6, Math.min(innerWidth - 172, r.right - 165)) });
      }}><Icon name="moreHorizontal" /></button>
    {pos && createPortal(<div className="history-menu" ref={menu} style={pos} onClick={() => setPos(null)}>
      <button onClick={pin}><Icon name="pin" size="sm" />{pinLabel}</button>
      <button onClick={startEdit}><Icon name="edit" size="sm" />重命名</button>
      <button onClick={() => setBatch({ key: id, selected: !pinned })}><Icon name="checkSquare" size="sm" />批量管理</button>
      <button onClick={() => setConfirm(true)}><Icon name="trash" size="sm" />删除</button>
    </div>, document.body)}
    {confirm && <Confirm danger title="删除会话？" text={`将永久删除「${title}」及其历史记录。已收藏的常用查询会保留。`}
      action="删除" close={() => setConfirm(false)} confirm={() => void remove(id)} />}
  </>;
}
