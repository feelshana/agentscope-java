import { FormEvent, KeyboardEvent, ReactNode, RefObject, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { DataEaseAsk, OutlineBlock } from '../../api/dataease';
import { Result, Scope, scopeKey, scopeOf } from '../../utils/dataeaseOutline';
import Markdown from '../Markdown';
import AskCatalogue, { Say } from './AskCatalogue';
import Icon from './DesIcon';

export type Msg = { id: string; role: 'user' | 'assistant' | 'note' | 'error'; text: string; scope?: string; steps?: string[]; live?: boolean };
/** left: how many things the platform did not do, counted by it and not by the assistant. */
export type Last = Result & { text?: string; tone?: 'ok' | 'no'; left?: number };

/** What the last change did and what it left out, two lines of it unless asked for more. */
function LastResult({ last, children }: { last: Last; children: ReactNode }) {
  const box = useRef<HTMLDivElement | null>(null);
  const [more, setMore] = useState(false);
  const [cut, setCut] = useState(false);
  useEffect(() => { setMore(false); }, [last]);
  useLayoutEffect(() => {
    const node = box.current;
    if (!node || more) return;
    const measure = () => setCut(node.scrollHeight > node.clientHeight + 2);
    measure();
    const seen = new ResizeObserver(measure);
    seen.observe(node);
    return () => seen.disconnect();
  }, [last, more]);
  const no = last.text ? last.tone === 'no' : !last.ok.length;
  return (
    <div className={`des-last ${no ? 'is-no' : ''}`} role="status">
      <div ref={box} className={`des-last-text ${more ? 'is-more' : ''}`}>
        {last.text ? <>
          {!!last.left && <p className="des-last-no"><b>有 {last.left} 项没有做</b></p>}
          <Markdown>{last.text}</Markdown>
        </> : (
          <ul className="des-last-items">
            {last.no.map(t => <li key={t} className="is-no"><Icon name="warn" size={13} /><span>{last.ok.length ? `没有改：${t}` : t}</span></li>)}
            {last.ok.map(t => <li key={t}><Icon name="check" size={13} /><span>{t}</span></li>)}
          </ul>
        )}
      </div>
      <div className="des-last-foot">
        {(cut || more) && <button type="button" className="des-link" aria-expanded={more} onClick={() => setMore(v => !v)}>{more ? '收起' : '展开'}</button>}
        {children}
      </div>
    </div>
  );
}

/** Everything said so far, over the list; closed by Escape, by its button, or by the one that opened it. */
function Talks({ messages, onClose }: { messages: Msg[]; onClose: () => void }) {
  const bottom = useRef<HTMLDivElement | null>(null);
  const close = useRef<HTMLButtonElement | null>(null);
  const first = useRef(true);
  useEffect(() => { close.current?.focus(); }, []);
  // Opened, the conversation is at its last word at once; a long one takes a while to roll by.
  useLayoutEffect(() => { bottom.current?.scrollIntoView({ block: 'end', behavior: first.current ? 'auto' : 'smooth' }); first.current = false; }, [messages]);
  useEffect(() => {
    const key = (e: globalThis.KeyboardEvent) => { if (e.key === 'Escape' && !e.defaultPrevented && !e.isComposing) onClose(); };
    window.addEventListener('keydown', key);
    return () => window.removeEventListener('keydown', key);
  }, [onClose]);
  return (
    <section className="des-talks" role="dialog" aria-label="全部对话">
      <header><b>全部对话</b><button ref={close} type="button" className="des-link" onClick={onClose}>收起</button></header>
      <div className="des-chat-scroll">
        {messages.map(m => {
          if (m.role === 'user') return <div key={m.id} className="des-msg is-user"><div className="des-bubble">{m.scope && <span className="des-scope">{m.scope}</span>}{m.text}</div></div>;
          if (m.role === 'note') return <div key={m.id} className="des-note" role="status"><Icon name="check" size={12} />{m.text}</div>;
          if (m.role === 'error') return <div key={m.id} className="des-msg-error" role="alert">{m.text}</div>;
          if (!m.text && !m.steps?.length && !m.live) return null;
          return (
            <div key={m.id} className="des-msg is-assistant">
              <span className="des-avatar"><Icon name="spark" size={14} /></span>
              <div className="des-bubble">
                {!!m.steps?.length && (
                  <ul className="des-tools">
                    {m.steps.map((s, i) => <li key={i} className={m.live && i === m.steps!.length - 1 ? 'is-live' : ''}><Icon name={m.live && i === m.steps!.length - 1 ? 'spark' : 'check'} size={12} />{s}</li>)}
                  </ul>
                )}
                {m.text ? <Markdown>{m.text}</Markdown> : m.live ? <span className="des-typing"><i /><i /><i /></span> : null}
              </div>
            </div>
          );
        })}
        <div ref={bottom} />
      </div>
    </section>
  );
}

/** Always at the foot of the panel: what just happened, what can be said, and the box to say it in. */
export default function TalkPane({ blocks, scope, picked, about, messages, last, doing, talking, chips, asks, input, box, placeholder, busy, off, onUndo, onInput, onScope, onPick, onSend, onStop }: {
  blocks: OutlineBlock[]; scope: Scope;
  /** The chart that is picked, by its title. */
  picked: string | null;
  /** What the next words are about, in words. */
  about: string;
  messages: Msg[]; last: Last | null;
  /** What the assistant is doing right now; null when it is not. */
  doing: string | null; talking: boolean;
  chips: DataEaseAsk[]; asks: DataEaseAsk[] | null;
  input: string; box: RefObject<HTMLTextAreaElement>; placeholder: string; busy: boolean;
  /** The dashboard is gone: nothing to talk about. */
  off: boolean;
  onUndo?: () => void; onInput: (text: string) => void; onScope: (s: Scope) => void; onPick: (a: DataEaseAsk) => void; onSend: () => void; onStop: () => void;
}) {
  const [open, setOpen] = useState(false);
  const [catalogue, setCatalogue] = useState(false);
  const at = scopeKey(scope);
  useEffect(() => { setCatalogue(false); }, [at]);
  const closeCatalogue = useCallback(() => { setCatalogue(false); box.current?.focus(); }, [box]);
  const closeTalks = useCallback(() => { setOpen(false); box.current?.focus(); }, [box]);
  const type = (text: string) => {
    // "、" is what the same key gives with a Chinese input method.
    if (!input && (text === '/' || text === '、')) { setCatalogue(true); return; }
    onInput(text);
  };
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); onSend(); }
  };
  const submit = (e: FormEvent) => { e.preventDefault(); onSend(); };
  const pick = (a: DataEaseAsk) => { setCatalogue(false); onPick(a); };
  const all = messages.length > 0 && <button type="button" className="des-link" aria-expanded={open} onClick={() => setOpen(v => !v)}>{open ? '收起对话' : '全部对话'}</button>;
  return <>
    {open && <Talks messages={messages} onClose={closeTalks} />}
    <div className="des-dock">
      {doing ? <div className="des-last is-live" role="status"><span className="des-dot" /><span>{doing}</span>{all}</div>
        : last ? <LastResult last={last}>{onUndo && (last.text ? last.tone === 'ok' : last.ok.length > 0) && <button type="button" className="des-link" onClick={onUndo}>撤销</button>}{all}</LastResult>
          : all && <div className="des-last-foot is-alone">{all}</div>}
      {catalogue && <AskCatalogue about={about} asks={asks} busy={busy} onPick={pick} onClose={closeCatalogue} />}
      {chips.length > 0 && !off && (
        <div className="des-asks" aria-label="可以这样说">
          {chips.map(a => <button key={a.say} type="button" className={a.edit ? '' : 'is-fill'} disabled={busy} title={`${a.say}\n${a.edit ? '点一下直接改，可以撤销' : '填好空位再发送'}`} onClick={() => pick(a)}><Say text={a.say} /></button>)}
        </div>
      )}
      <form className="des-composer" onSubmit={submit}>
        <div className="des-talk">对
          <select value={at} onChange={e => onScope(scopeOf(e.target.value))} disabled={busy} aria-label="这句话说的是哪一块">
            <option value="">整个页面</option>
            {blocks.map(b => <option key={b.id} value={`dataset:${b.id}`}>数据集：{b.name}</option>)}
            {picked !== null && <option value={at}>只改：{picked}</option>}
          </select>说
          <button type="button" className="des-link" disabled={off} aria-expanded={catalogue} title="按 / 也能打开" onMouseDown={e => e.stopPropagation()} onClick={() => setCatalogue(v => !v)}><Icon name="bulb" size={13} />能怎么说</button>
        </div>
        <div className="des-composer-row">
          <textarea ref={box} value={input} onChange={e => type(e.target.value)} onKeyDown={onKey} rows={2} placeholder={placeholder} title="Enter 发送，Shift + Enter 换行" aria-label="对话输入" disabled={off} />
          {talking
            ? <button type="button" className="des-send is-stop" onClick={onStop} aria-label="停止"><i /></button>
            : <button type="submit" className="des-send" disabled={!input.trim() || busy} aria-label="发送"><Icon name="send" /></button>}
        </div>
      </form>
    </div>
  </>;
}
