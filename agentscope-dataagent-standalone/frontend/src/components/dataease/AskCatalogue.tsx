import { KeyboardEvent, useEffect, useMemo, useRef, useState } from 'react';
import type { DataEaseAsk } from '../../api/dataease';
import { SLOT, askKinds } from '../../utils/dataeaseOutline';
import Icon from './DesIcon';

/** A sentence with its gap drawn as a line to be filled in. */
export function Say({ text }: { text: string }) {
  const parts = text.split(SLOT);
  return <>{parts.map((p, i) => <span key={i}>{i > 0 && <u aria-label="要填的内容" />}{p}</span>)}</>;
}

/** Everything that can be said about what is picked: usable sentences to click, the others with the reason. */
export default function AskCatalogue({ about, asks, busy, onPick, onClose }: {
  about: string; asks: DataEaseAsk[] | null; busy: boolean; onPick: (a: DataEaseAsk) => void; onClose: () => void;
}) {
  const [query, setQuery] = useState('');
  const [at, setAt] = useState(0);
  const box = useRef<HTMLDivElement | null>(null);
  const current = useRef<HTMLButtonElement | null>(null);
  const kinds = useMemo(() => askKinds(asks ?? [], query), [asks, query]);
  const usable = useMemo(() => kinds.flatMap(k => k.asks).filter(a => !a.why), [kinds]);
  const index = Math.min(at, usable.length - 1);
  useEffect(() => {
    const away = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) onClose(); };
    window.addEventListener('mousedown', away);
    return () => window.removeEventListener('mousedown', away);
  }, [onClose]);
  useEffect(() => { current.current?.scrollIntoView({ block: 'nearest' }); }, [index]);
  const onKey = (e: KeyboardEvent) => {
    if (e.nativeEvent.isComposing) return;
    if (e.key === 'Escape') { e.preventDefault(); onClose(); }
    if (!usable.length) return;
    if (e.key === 'ArrowDown') { e.preventDefault(); setAt((index + 1) % usable.length); }
    if (e.key === 'ArrowUp') { e.preventDefault(); setAt((index - 1 + usable.length) % usable.length); }
    if (e.key === 'Enter' && !busy) { e.preventDefault(); onPick(usable[index]); }
  };
  return (
    <div ref={box} className="des-cat" role="dialog" aria-label="能怎么说" onKeyDown={onKey}>
      <header>
        <b>能怎么说</b><small title={about}>{about}</small>
        <button type="button" className="des-icon-btn" aria-label="关闭" onClick={onClose}><Icon name="close" size={14} /></button>
      </header>
      <input type="text" autoFocus value={query} placeholder="搜索，如 平均线" aria-label="搜索能怎么说" role="combobox" aria-expanded aria-controls="des-cat-list"
        aria-activedescendant={usable.length ? `des-ask-${index}` : undefined} onChange={e => { setQuery(e.target.value); setAt(0); }} />
      <div id="des-cat-list" className="des-cat-list" role="listbox" aria-label="能怎么说">
        {!asks ? <p className="des-muted"><span className="des-dot" /> 正在看能做什么…</p> : !kinds.length ? <p className="des-muted">没有匹配的说法，也可以直接在输入框里说。</p> : kinds.map(k => (
          <div key={k.kind} role="group" aria-label={k.kind}>
            <h5>{k.kind}</h5>
            {k.asks.map(a => {
              const n = usable.indexOf(a);
              const on = n >= 0 && n === index;
              return (
                <button key={a.say} ref={on ? current : undefined} id={n >= 0 ? `des-ask-${n}` : undefined} type="button" role="option" tabIndex={-1} aria-selected={on}
                  className={`des-cat-item ${on ? 'is-at' : ''}`} disabled={!!a.why || busy} onMouseMove={() => n >= 0 && !on && setAt(n)} onClick={() => onPick(a)}>
                  <Say text={a.say} />{a.why && <small>{a.why}</small>}
                </button>
              );
            })}
          </div>
        ))}
      </div>
      <footer>↑↓ 选择，Enter 使用。没有空位的直接改，有空位的填好再发送。</footer>
    </div>
  );
}
