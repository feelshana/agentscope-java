import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { AidName, OutlineBlock, OutlineEdit, OutlineItem, OutlineView, PageLayout, PageTheme, TrendCells } from '../../api/dataease';
import {
  CHART_TYPES, ChartState, LAYOUTS, PERIODS, STATE_TAG, STATE_TEXT, Scope, THEMES, chartIcon, dataText, dateRow, ownDays, periodChoice, rangeText, withoutRecent,
} from '../../utils/dataeaseOutline';
import ChartSettings, { Part } from './ChartSettings';
import { InlineText, Switch } from './controls';
import Icon, { DesIconName } from './DesIcon';

/** One chart in one line; what is wrong with it is said, what is fine is not. */
function Row({ item, state, unlinked, seen, onOpen }: { item: OutlineItem; state: ChartState; unlinked: string | null; seen: boolean; onOpen: () => void }) {
  const tag = STATE_TAG[state];
  return (
    <button type="button" className={`des-item ${seen ? 'is-seen' : ''}`} title={`${item.title}\n${item.question || dataText(item)}`} onClick={onOpen}>
      <Icon name={(chartIcon(item.type) ?? 'grid') as DesIconName} size={15} />
      <b>{item.title}</b>
      {unlinked && <i title={unlinked}><Icon name="unlinked" size={13} /></i>}
      {tag ? <em title={STATE_TEXT[state]}>{tag}</em> : state === 'pending' && <span className="des-mini-spin" role="img" aria-label={STATE_TEXT[state]} title={STATE_TEXT[state]} />}
    </button>
  );
}

/** Which field of each dataset the page's date filter goes by, and how many charts follow it. */
function Dates({ view, items, on, busy, built, onEdit }: { view: OutlineView; items: OutlineItem[]; on: boolean; busy: boolean; built: boolean; onEdit: (e: OutlineEdit) => void }) {
  const any = view.blocks.some(b => b.dateState !== 'NO_DATE_FIELD');
  return (
    <div className="des-dates" role="group" aria-label="日期筛选">
      <header><b>日期筛选</b>{!built && <Switch on={on} label="页面放日期筛选" disabled={busy || !any} onChange={dateFilterOn => onEdit({ dateFilterOn })} />}</header>
      {view.blocks.map(b => {
        const row = dateRow(b, items, on);
        return (
          <div key={b.id} className="des-date">
            <i className={`is-${row.mark}`}><Icon name={row.mark === 'on' ? 'check' : 'unlinked'} size={15} /></i>
            <span><b title={b.name}>{b.name}</b><small>{row.text}</small></span>
            {b.dates.length > 0 && on && !built ? (
              <span className="des-date-pick">
                <select value={b.dateField ?? ''} disabled={busy} aria-label={`${b.name}用哪个日期字段筛选`} onChange={e => onEdit({ datasets: [{ dataset: b.id, dateField: e.target.value }] })}>
                  {b.dates.map(d => <option key={d.field} value={d.field}>{d.field}</option>)}
                </select>
                {row.total > 0 && <button type="button" className="des-link" disabled={busy} onClick={() => onEdit({ datasets: [{ dataset: b.id, linked: row.linked < row.total }] })}>{row.linked < row.total ? '全部关联' : '全部取消'}</button>}
              </span>
            ) : <span className="des-muted">{b.dates.length ? b.dateField : '—'}</span>}
          </div>
        );
      })}
    </div>
  );
}

/** The page as a list: before the dashboard exists its outline, afterwards the charts that are on it. */
export default function OutlinePanel({ view, items, built, reading, title, range, shown, look, states, scope, aids, cells, turn, busy, onScope, onEdit, onFill, onDatasets }: {
  view: OutlineView; items: OutlineItem[]; built: boolean; title: string;
  /** The dashboard's charts are not known yet. */
  reading: boolean;
  /** Afterwards: the period the page opens with. */
  range: { from: string; to: string } | null;
  /** The period the page shows right now, in words. */
  shown: string;
  /** Afterwards: the page's look and arrangement; null inside when somebody made their own. */
  look: { theme: PageTheme | null; layout: PageLayout | null } | null;
  states: Record<string, ChartState>; scope: Scope; busy: boolean;
  aids: Record<AidName, string | null> | null; cells: TrendCells | null;
  /** Counts the changes made here, refused ones too. */
  turn: number;
  onScope: (s: Scope) => void; onEdit: (e: OutlineEdit) => void; onFill: (datasetId: string) => void; onDatasets: () => void;
}) {
  const outline = view.outline;
  const [settings, setSettings] = useState(false);
  const [part, setPart] = useState<Part | null>('data');
  const filterOn = built ? items.some(i => i.dateFilter) || !!range : !!outline?.dateFilter.enabled;
  const period = outline && !built ? periodChoice(outline.dateFilter) : null;
  const theme = look ? look.theme : outline?.theme ?? null;
  const layout = look ? look.layout : outline?.layout ?? null;
  const picked = scope.kind === 'chart' ? items.find(i => i.id === scope.id) : undefined;
  const at = scope.kind === 'dataset' ? scope.id : null;
  const next = view.blocks.find(b => b.id !== at && !items.some(i => i.dataset === b.id));
  const elsewhere = items.filter(i => !view.blocks.some(b => b.id === i.dataset));
  const linked = items.filter(i => i.dateFilter && filterOn).length;

  // Back from a chart, the list is where it was left, with that chart marked.
  const list = useRef<HTMLDivElement | null>(null);
  const top = useRef(0);
  const [seen, setSeen] = useState<string | null>(null);
  const one = picked?.id ?? null;
  useEffect(() => { if (one) setSeen(one); }, [one]);
  useLayoutEffect(() => { if (list.current) list.current.scrollTop = one ? 0 : top.current; }, [one]);
  useEffect(() => { if (at) list.current?.querySelector('.des-group.is-current')?.scrollIntoView({ block: 'nearest' }); }, [at]);

  const summary = reading ? '正在读取仪表盘…' : [
    filterOn ? period?.label ?? (range ? rangeText(range) : '') : '全部时间',
    THEMES.find(t => t.id === theme)?.label ?? '外观自定义', LAYOUTS.find(l => l.id === layout)?.label ?? '版式自定义',
    items.length ? `${linked}/${items.length} 张随日期变化` : '',
  ].filter(Boolean).join(' · ');
  const row = (item: OutlineItem) => (
    <Row key={item.id} item={item} state={states[item.id] ?? 'pending'} seen={seen === item.id} onOpen={() => onScope({ kind: 'chart', id: item.id })}
      unlinked={item.dateFilter && filterOn ? null : ownDays(item) ? `固定看近 ${ownDays(item)} 天` : '不随日期筛选变化'} />
  );
  const suggest = (b: OutlineBlock) => b.suggestions.length > 0 && (
    <div className="des-suggest">{b.suggestions.map(s => <button key={s.title} type="button" disabled={busy} onClick={() => onEdit({ add: [s.add] })} title={`加一张${CHART_TYPES.find(t => t.type === s.add.type)?.label ?? '图'}`}><Icon name={((s.add.type && chartIcon(s.add.type)) || 'plus') as DesIconName} size={12} />{s.title}</button>)}</div>
  );
  return (
    <div className="des-outline">
      <InlineText className="des-outline-title" value={title} label="仪表盘名称" max={60} disabled={busy} onSave={t => t && onEdit({ title: t })} />
      <button type="button" className="des-summary" aria-expanded={settings} onClick={() => setSettings(v => !v)}><span title={summary}>{summary}</span><em>{settings ? '收起' : '页面设置'}</em></button>
      <div className="des-plan-scroll" ref={list} onScroll={e => { if (!one) top.current = e.currentTarget.scrollTop; }}>
        {settings && (
          <section className="des-settings" aria-label="页面设置">
            {(period || range) && (
              <label>默认时间
                <select value={period?.key ?? (range && PERIODS.find(c => c.label === rangeText(range))?.key) ?? 'now'} disabled={busy || !filterOn} onChange={e => { const c = PERIODS.find(x => x.key === e.target.value); if (c) onEdit({ dateFilter: c.period }); }}>
                  {period?.key === 'other' && <option value="other">{period.label}</option>}
                  {!period && range && !PERIODS.some(c => c.label === rangeText(range)) && <option value="now">{rangeText(range)}</option>}
                  {PERIODS.map(c => <option key={c.key} value={c.key}>{c.label}</option>)}
                </select>
              </label>
            )}
            <label>外观
              <select value={theme ?? ''} disabled={busy} onChange={e => onEdit({ theme: e.target.value as PageTheme })}>
                {!theme && <option value="" disabled>自定义</option>}
                {THEMES.map(t => <option key={t.id} value={t.id}>{t.label}</option>)}
              </select>
            </label>
            <label title={LAYOUTS.find(l => l.id === layout)?.hint ?? '有人在自助报表里排过；选一种会把整页重新排一遍'}>版式
              <select value={layout ?? ''} disabled={busy} onChange={e => onEdit({ layout: e.target.value as PageLayout })}>
                {!layout && <option value="" disabled>自定义</option>}
                {LAYOUTS.map(l => <option key={l.id} value={l.id} title={l.hint}>{l.label}</option>)}
              </select>
            </label>
            {!built && <label>给谁看<InlineText value={outline?.audience ?? ''} label="给谁看" max={60} placeholder="如 平台运营" disabled={busy} onSave={audience => onEdit({ audience })} /></label>}
            <Dates view={view} items={items} on={filterOn} busy={busy} built={built} onEdit={onEdit} />
          </section>
        )}
        {picked ? (
          <ChartSettings item={picked} block={view.blocks.find(b => b.id === picked.dataset)} items={items} state={states[picked.id] ?? 'pending'} aids={aids} cells={cells} turn={turn}
            busy={busy} built={built} filterOn={filterOn} part={part} onPart={setPart} onBack={() => onScope({ kind: 'page' })} onEdit={onEdit} />
        ) : <>
          {!!outline?.notes.length && !built && <details className="des-notes"><summary>平台做了 {outline.notes.length} 处调整</summary><ul>{outline.notes.map(n => <li key={n}>{n}</li>)}</ul></details>}
          {view.blocks.map((b, n) => {
            const mine = items.filter(i => i.dataset === b.id);
            const section = outline?.datasets.find(p => p.id === b.id)?.section;
            const here = at === b.id;
            const old = withoutRecent(b, items, states, filterOn);
            return (
              <section key={b.id} className={`des-group ${here ? 'is-current' : ''}`} aria-label={b.name}>
                <header>
                  <span>{n + 1}.</span>
                  {section !== undefined && !built ? <InlineText className="des-section" value={section} label={`${b.name}的区块名`} max={30} disabled={busy} onSave={s => s && onEdit({ datasets: [{ dataset: b.id, section: s }] })} /> : <b title={b.name}>{section ?? b.name}</b>}
                  {section !== undefined && b.name !== section && <small title={b.name}>{b.name}</small>}
                  {(mine.length > 0 || built) && <button type="button" className="des-link" disabled={busy} aria-expanded={here} onClick={() => onScope(here ? { kind: 'page' } : { kind: 'dataset', id: b.id })}>{here ? '收起' : '＋ 加图'}</button>}
                </header>
                {reading ? [68, 52, 60].map(w => <span key={w} className="des-row-wait" style={{ width: `${w}%` }} />) : mine.map(row)}
                {old && (
                  <div className="des-group-note" role="status">
                    <span>{shown || '所选时间'}没有数据，随日期变化的 {old.length} 张图是空的。</span>
                    <button type="button" className="des-link" disabled={busy} onClick={() => onEdit(built ? { update: old.map(i => ({ id: i.id, dateFilter: false })) } : { datasets: [{ dataset: b.id, linked: false }] })}>看全部数据</button>
                    <button type="button" className="des-link" disabled={busy} onClick={() => onEdit({ remove: old.map(i => i.id) })}>去掉这 {old.length} 张图</button>
                  </div>
                )}
                {mine.length > 0 || built ? here && (
                  <div className="des-group-foot">
                    {suggest(b) || <small className="des-muted">在下面说要加什么图。</small>}
                    {next && !built && <button type="button" className="des-link" disabled={busy} onClick={() => onScope({ kind: 'dataset', id: next.id })}>接着做：{outline?.datasets.find(p => p.id === next.id)?.section ?? next.name}</button>}
                  </div>
                ) : (
                  <div className="des-empty-block">
                    {here && <span>在下面说想看什么，或点一个直接加：</span>}
                    {here && suggest(b)}
                    <div>
                      {!here && <button type="button" className="des-btn des-btn-sm" disabled={busy} onClick={() => onScope({ kind: 'dataset', id: b.id })}>开始做这块</button>}
                      <button type="button" className="des-btn des-btn-sm" disabled={busy} onClick={() => onFill(b.id)}><Icon name="spark" size={12} />让 AI 填这块</button>
                    </div>
                  </div>
                )}
              </section>
            );
          })}
          {elsewhere.length > 0 && <section className="des-group" aria-label="其他图表"><header><b>其他图表</b></header>{elsewhere.map(row)}</section>}
          {!built && <button type="button" className="des-link des-more" disabled={busy} onClick={onDatasets}><Icon name="plus" size={12} />加减数据集</button>}
        </>}
      </div>
    </div>
  );
}
