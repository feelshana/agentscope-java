import { useState } from 'react';
import { saveCaliberLookup } from '../../api/calibers';
import type { CaliberColumn, CaliberLookup, CaliberTable } from '../../api/calibers';
import { columnText, lookupDraft, namedRows } from './caliberPresentation';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/**
 * spec165: the switch that lets a table answer words no caliber was configured for. Saving is a draft:
 * queries change only after the knowledge base is verified and published again.
 */
export default function CaliberLookupCard({ groupId, table, columns, onSaved }: {
  groupId: string; table: CaliberTable; columns: CaliberColumn[]; onSaved: (table: CaliberTable) => void;
}) {
  const on = !!table.lookup;
  const defaults = Object.entries(table.lookup?.defaults ?? {});
  const [draft, setDraft] = useState<CaliberLookup | null>(null);
  const [closing, setClosing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const save = async (lookup: Parameters<typeof saveCaliberLookup>[2]) => {
    setBusy(true); setError('');
    try { onSaved(await saveCaliberLookup(groupId, table.listPath ?? '', lookup)); setDraft(null); setClosing(false); }
    catch (e) { setError(message(e)); } finally { setBusy(false); }
  };

  return <section className="da-card" aria-label="按原词取数" style={{ marginBottom: 12 }}>
    <div><strong>按原词取数：{on ? '已打开' : '未打开'}</strong>
      <span className="da-small" style={{ marginLeft: 8 }}>打开后，没配过口径的词只要数据里有也能查；已有口径继续有效。保存后要重新验证并发布才生效。</span></div>
    {on && <div className="da-small">用户没说时取：{defaults.length ? defaults.map(([c, v]) => `${columnText(columns, c)} = ${v}`).join('；') : '各列的汇总值'}。在“维度”页修改。</div>}
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {draft ? <>
      <div className="cw-form-grid">
        <label htmlFor="cw-lookup-totals">汇总值</label>
        <div><input id="cw-lookup-totals" className="da-input" value={draft.totals.join('、')}
          onChange={e => setDraft({ ...draft, totals: e.target.value.split(/[、,，]/).map(v => v.trim()) })} />
          <span className="da-small">表示“不区分”的取值，例如“全部”，多个用顿号分隔</span></div>
      </div>
      <label className="cw-check-line"><input type="checkbox" checked={draft.read === 'full'}
        onChange={e => setDraft({ ...draft, read: e.target.checked ? 'full' : null })} />
        发布时读全表的名称（只适合数据量小的表）。不勾选时，外部数据源的日表只读前天、月表只读上个月</label>
      <div className="cw-form-actions">
        <button type="button" className="da-btn" disabled={busy} onClick={() => setDraft(null)}>取消</button>
        <button type="button" className="da-btn da-btn-primary" disabled={busy}
          onClick={() => void save({ ...draft, defaults: undefined, totals: [...new Set(draft.totals.filter(Boolean))] })}>{busy ? '保存中…' : on ? '保存' : '打开'}</button>
      </div></>
      : <div className="cw-form-actions">
        {closing ? <><span className="da-small">{namedRows(table).length ? '关闭后恢复为只按口径查询' : '这张表没有口径，关闭后按整表查询，汇总行和明细行可能混在一起'}，这里的设置会清除。</span>
          <button type="button" className="da-btn da-btn-sm" onClick={() => setClosing(false)}>取消</button>
          <button type="button" className="da-btn da-btn-sm da-btn-danger" disabled={busy} onClick={() => void save(null)}>确认关闭</button></>
          : <>{on && <button type="button" className="da-btn da-btn-sm" onClick={() => setClosing(true)}>关闭</button>}
            <button type="button" className="da-btn da-btn-sm" onClick={() => setDraft(lookupDraft(table))}>{on ? '修改设置' : '打开'}</button></>}
      </div>}
  </section>;
}
