import { ReactNode, useEffect, useRef, useState } from 'react';

/** A text people change in place: saved on Enter or when leaving it, put back on Escape. */
export function InlineText({ value, label, max, placeholder, className, disabled, focus, onSave, onDone }: {
  value: string; label: string; max: number; placeholder?: string; className?: string; disabled?: boolean;
  /** There only to be typed in: takes the keys at once, and is gone afterwards. */
  focus?: boolean; onSave: (text: string) => void; onDone?: () => void;
}) {
  const [text, setText] = useState(value);
  const dropped = useRef(false);
  const box = useRef<HTMLInputElement | null>(null);
  useEffect(() => { setText(value); }, [value]);
  useEffect(() => { if (focus) box.current?.select(); }, [focus]);
  const save = () => {
    if (dropped.current) dropped.current = false;
    else if (text.trim() !== value) onSave(text.trim());
    onDone?.();
  };
  return <input ref={box} type="text" className={className} value={text} maxLength={max} aria-label={label} placeholder={placeholder} disabled={disabled}
    onChange={e => setText(e.target.value)} onBlur={save}
    onKeyDown={e => {
      if (e.key === 'Enter' && !e.nativeEvent.isComposing) e.currentTarget.blur();
      if (e.key === 'Escape') { dropped.current = true; setText(value); e.currentTarget.blur(); }
    }} />;
}

export function Switch({ on, label, disabled, onChange }: { on: boolean; label: string; disabled?: boolean; onChange: (on: boolean) => void }) {
  return <button type="button" className={`des-switch ${on ? 'is-on' : ''}`} role="switch" aria-checked={on} aria-label={label} disabled={disabled} onClick={() => onChange(!on)} />;
}

export function Choice({ on, why, disabled, onClick, children }: { on: boolean; why?: string | null; disabled: boolean; onClick: () => void; children: ReactNode }) {
  return <button type="button" className={on ? 'is-on' : ''} aria-pressed={on} disabled={disabled || !!why} title={why ?? undefined} onClick={onClick}>{children}</button>;
}
