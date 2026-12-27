import { ReactNode, useEffect, useRef, useState } from 'react';

/** A text people change in place: saved on Enter or when leaving it, put back on Escape. */
export function InlineText({ value, label, max, placeholder, className, disabled, onSave }: {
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

export function Switch({ on, label, disabled, onChange }: { on: boolean; label: string; disabled?: boolean; onChange: (on: boolean) => void }) {
  return <button type="button" className={`des-switch ${on ? 'is-on' : ''}`} role="switch" aria-checked={on} aria-label={label} disabled={disabled} onClick={() => onChange(!on)} />;
}

export function Field({ name, why, warn, children }: { name: string; why?: string | null; warn?: boolean; children: ReactNode }) {
  return <div className="des-field"><span>{name}</span><div>{children}{why && <small className={warn ? 'is-warn' : ''}>{why}</small>}</div></div>;
}

export function Choice({ on, why, disabled, onClick, children }: { on: boolean; why?: string | null; disabled: boolean; onClick: () => void; children: ReactNode }) {
  return <button type="button" className={on ? 'is-on' : ''} aria-pressed={on} disabled={disabled || !!why} title={why ?? undefined} onClick={onClick}>{children}</button>;
}
