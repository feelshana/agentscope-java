import { ReactNode, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';

const GAP = 8;
const find = (selector: string | undefined) => (selector ? document.querySelector<HTMLElement>(`.des-app ${selector}`) : null);

/**
 * A small box at a button or word. Beside a chart it leaves the chart in sight, so that people see
 * what a choice does; without room there it goes under the button, or over it.
 */
export default function Popover({ at, beside, label, wide = false, onClose, children }: {
  /** Selectors inside the page: what was clicked, and what must stay in sight. */
  at: string; beside?: string; label: string; wide?: boolean; onClose: () => void; children: ReactNode;
}) {
  const box = useRef<HTMLDivElement | null>(null);
  const [place, setPlace] = useState<{ left: number; top: number } | null>(null);
  const settle = useCallback(() => {
    const node = box.current;
    const anchor = find(at);
    if (!node || !anchor) return;
    const a = anchor.getBoundingClientRect();
    const w = node.offsetWidth;
    const h = node.offsetHeight;
    const clamp = (v: number, low: number, high: number) => Math.max(low, Math.min(v, Math.max(low, high)));
    const card = find(beside)?.getBoundingClientRect();
    const stage = card && find('.des-stage')?.getBoundingClientRect();
    let next: { left: number; top: number };
    if (card && stage && (card.right + GAP + w <= window.innerWidth - GAP || card.left - GAP - w >= stage.left)) {
      const right = card.right + GAP + w <= window.innerWidth - GAP;
      next = { left: right ? card.right + GAP : card.left - GAP - w, top: clamp(a.top, stage.top + GAP, window.innerHeight - h - GAP) };
    } else {
      const under = a.bottom + 6 + h <= window.innerHeight - 6;
      const over = a.top - 6 - h >= 6;
      next = { left: clamp(a.left, GAP, window.innerWidth - w - GAP), top: under ? a.bottom + 6 : over ? a.top - 6 - h : clamp(a.bottom + 6, 6, window.innerHeight - h - 6) };
    }
    setPlace(p => (p && Math.abs(p.left - next.left) < 1 && Math.abs(p.top - next.top) < 1 ? p : next));
  }, [at, beside]);
  useLayoutEffect(settle);
  useEffect(() => {
    const seen = new ResizeObserver(settle);
    if (box.current) seen.observe(box.current);
    window.addEventListener('resize', settle);
    window.addEventListener('scroll', settle, true);
    return () => { seen.disconnect(); window.removeEventListener('resize', settle); window.removeEventListener('scroll', settle, true); };
  }, [settle]);
  const close = useRef(onClose);
  close.current = onClose;
  useEffect(() => {
    const back = () => { find(at)?.focus(); close.current(); };
    const key = (e: KeyboardEvent) => { if (e.key === 'Escape' && !e.isComposing && !e.defaultPrevented) { e.preventDefault(); back(); } };
    const down = (e: MouseEvent) => {
      const t = e.target as Node;
      // What opened it closes it by itself.
      if (box.current?.contains(t) || (t as Element).closest?.('[data-tool]')) return;
      close.current();
    };
    // Before anything else hears of it: Escape closes this, not what is behind it.
    window.addEventListener('keydown', key, true);
    window.addEventListener('mousedown', down);
    box.current?.focus({ preventScroll: true });
    return () => { window.removeEventListener('keydown', key, true); window.removeEventListener('mousedown', down); };
  }, [at]);
  return (
    <div ref={box} className={`des-pop ${wide ? 'is-wide' : ''}`} role="dialog" aria-label={label} tabIndex={-1}
      style={place ? { left: place.left, top: place.top } : { left: 0, top: 0, visibility: 'hidden' }}>{children}</div>
  );
}
