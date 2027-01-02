import type { DataEaseLooks, OutlineEdit, PageLayout, PageTheme } from '../../api/dataease';
import { LAYOUTS, PERIODS, THEMES } from '../../utils/dataeaseOutline';
import { FOLLOW, Peek, pageColors } from '../../utils/pagePeek';
import { PaletteOption } from './ChartTools';
import Popover from './Popover';

export type PageTool = 'look' | 'layout' | 'days';
export interface PageSet { theme: PageTheme | null; palette: string; layout: PageLayout | null; /** In words; null when the page has no date filter. */ days: string | null }

const paletteName = (looks: DataEaseLooks | null, id: string) => (id === FOLLOW ? '' : looks?.palettes.find(p => p.id === id)?.label ?? '');

/** How the whole page looks, is arranged and which days it opens with. */
export function PageButtons({ now, looks, off, open, onOpen }: { now: PageSet; looks: DataEaseLooks | null; off: boolean; open: PageTool | null; onOpen: (t: PageTool | null) => void }) {
  const palette = paletteName(looks, now.palette);
  const button = (key: PageTool, label: string, value: string) => (
    <button type="button" data-tool={key} className="des-btn des-btn-ghost des-page-tool" disabled={off} aria-expanded={open === key} onClick={() => onOpen(open === key ? null : key)}><small>{label}</small>{value}</button>
  );
  return <>
    {button('look', '外观', `${THEMES.find(t => t.id === now.theme)?.label ?? '自定义'}${palette ? ` · ${palette}` : ''}`)}
    {button('layout', '版式', LAYOUTS.find(l => l.id === now.layout)?.label ?? '自定义')}
    {now.days && button('days', '时间', now.days)}
  </>;
}

/** What opens at one of them. */
export function PagePop({ open, now, looks, own, off, onPeek, onEdit, onClose }: {
  open: PageTool; now: PageSet; looks: DataEaseLooks | null;
  /** Charts with colours of their own. */
  own: number; off: boolean; onPeek: (p: Peek | null) => void; onEdit: (e: OutlineEdit, options?: { stay?: boolean; held?: Peek }) => void; onClose: () => void;
}) {
  const hover = (peek: Peek) => ({ onPointerEnter: () => !off && onPeek(peek), onPointerLeave: () => onPeek(null), onFocus: () => !off && onPeek(peek), onBlur: () => onPeek(null) });
  const theme = now.theme ?? 'light';
  return (
    <Popover at={`[data-tool="${open}"]`} label={{ look: '整页外观', layout: '版式', days: '默认时间' }[open]} onClose={onClose}>
      {open === 'look' && (!looks ? <p><span className="des-dot" /> 正在读有哪些外观…</p> : <>
        <h5>整页外观</h5>
        <div className="des-looks">{looks.themes.map(t => (
          <button key={t.id} type="button" className={now.theme === t.id ? 'is-on' : ''} aria-pressed={now.theme === t.id} disabled={off} {...hover({ theme: t.id })}
            onClick={() => now.theme !== t.id && onEdit({ theme: t.id }, { stay: true, held: { theme: t.id } })}>
            <span style={{ background: t.look.page }}><i style={{ background: t.look.header }} /><i style={{ background: t.look.card }}>{[10, 18, 13, 22].map((h, i) => <b key={h} style={{ height: h, background: pageColors(looks, t.id, now.palette)[i] }} />)}</i></span>{t.label}
          </button>
        ))}</div>
        <h5>整页配色</h5>
        <div className="des-opts">{[{ id: FOLLOW, label: '跟随外观' }, ...looks.palettes.filter(p => p.id !== FOLLOW)].map(p => (
          <PaletteOption key={p.id} label={p.label} colors={pageColors(looks, theme, p.id)} on={now.palette === p.id} off={off} peek={{ palette: p.id }} onPeek={onPeek} onPick={() => onEdit({ palette: p.id }, { stay: true, held: { palette: p.id } })} />
        ))}</div>
        {own > 0 && <p>有 {own} 张图单独换过颜色，不跟着变。</p>}
      </>)}
      {open === 'layout' && <div className="des-opts">{LAYOUTS.map(l => (
        <button key={l.id} type="button" className={`des-opt ${now.layout === l.id ? 'is-on' : ''}`} aria-pressed={now.layout === l.id} disabled={off} onClick={() => now.layout !== l.id && onEdit({ layout: l.id })}><span>{l.label}</span><small>{l.hint}</small></button>
      ))}{!now.layout && <p>有人在自助报表里排过；选一种会把整页重新排一遍。</p>}</div>}
      {open === 'days' && <>
        <div className="des-opts">{PERIODS.map(c => <button key={c.key} type="button" className={`des-opt ${now.days === c.label ? 'is-on' : ''}`} aria-pressed={now.days === c.label} disabled={off} onClick={() => now.days !== c.label && onEdit({ dateFilter: c.period })}><span>{c.label}</span></button>)}</div>
        <p>打开仪表盘时默认看这段，看的人还能自己改。</p>
      </>}
    </Popover>
  );
}
