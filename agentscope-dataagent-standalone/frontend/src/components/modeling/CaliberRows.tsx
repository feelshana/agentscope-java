import { useEffect, useState } from 'react';
import { getDimensions, saveCaliberRows } from '../../api/calibers';
import type { CaliberColumn, CaliberTable } from '../../api/calibers';
import CaliberLookupCard from './CaliberLookupCard';
import CaliberRowForm from './CaliberRowForm';
import CaliberStepper from './CaliberStepper';
import { batchRows, columnText, conditionColumns, emptyRowEdit } from './caliberPresentation';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const REVIEW_TEXT: Record<string, string> = { REVIEW_PENDING: '待核对', VERIFY_PENDING: '待验证', PROBLEM: '有问题', PASSED: '已通过' };

/**
 * spec163 A4: the calibers tab of one caliber list. A person creates, edits, renames and deletes calibers
 * here, or creates one caliber per sampled value of a condition column; documents and the assistant never
 * write them. Saved rows count as reviewed by that person and still need verification.
 */
export default function CaliberRows({ groupId, table, onBack, onDimensions, onReplace }: {
  groupId: string;
  table: CaliberTable;
  onBack: () => void;
  onDimensions: () => void;
  onReplace: (table: CaliberTable) => void;
}) {
  const listPath = table.listPath ?? '';
  const [columns, setColumns] = useState<CaliberColumn[] | null>(null);
  const [editing, setEditing] = useState<string | null | undefined>(undefined);
  const [batch, setBatch] = useState(false);
  const [deleting, setDeleting] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!listPath) return;
    getDimensions(groupId, listPath).then(v => setColumns(conditionColumns(v.columns))).catch(e => setError(message(e)));
  }, [groupId, listPath]);

  const rows = table.rows.filter(r => r.name !== '整表');
  const remove = async (name: string) => {
    setBusy(true); setError('');
    try { onReplace(await saveCaliberRows(groupId, listPath, [{ original: name, name: null, row: null, delete: true }])); setDeleting(null); }
    catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  const saved = (next: CaliberTable) => { onReplace(next); setEditing(undefined); setBatch(false); };

  if (editing !== undefined && columns)
    return <div className="cw-step-page"><CaliberRowForm groupId={groupId} table={table} columns={columns}
      row={editing === null ? null : rows.find(r => r.name === editing) ?? null} onSaved={saved} onCancel={() => setEditing(undefined)} /></div>;

  return <div className="cw-step-page">
    <CaliberStepper table={table} step="calibers" onBack={onBack}
      hint="口径只在本页配置：名称、条件、别名由人填写，建模助手不会改动。保存后记为你已核对，仍需验证。"
      actions={<>
        <button type="button" className="da-btn da-btn-sm" disabled={!columns?.some(c => c.values?.length)} onClick={() => setBatch(b => !b)}
          title="按某一列的取值，每个取值建一个口径">批量新建</button>
        <button type="button" className="da-btn da-btn-sm da-btn-primary" disabled={!columns || !listPath} onClick={() => setEditing(null)}>新建口径</button>
      </>} />
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {columns && table.rows.length > 0 && <CaliberLookupCard groupId={groupId} table={table} columns={columns} onSaved={onReplace} />}
    {columns && !columns.length && <div className="da-alert" role="status">还没有可用作口径条件的列：先到“维度”把相应列的用途设为“口径条件”。</div>}
    {batch && columns && <BatchForm columns={columns} existing={rows.map(r => r.name)} busy={busy}
      onCancel={() => setBatch(false)}
      onSubmit={async changes => {
        setBusy(true); setError('');
        try { saved(await saveCaliberRows(groupId, listPath, changes)); }
        catch (e) { setError(message(e)); } finally { setBusy(false); }
      }} />}
    {!rows.length ? <div className="da-card sm-empty">这张表还没有口径，问数按整表统计。需要按口径区分时点“新建口径”。</div>
      : <div className="cw-table-wrap"><table className="da-table" aria-label="口径">
        <thead><tr><th>口径</th><th>取数条件</th><th>也叫</th><th>状态</th><th /></tr></thead>
        <tbody>{rows.map(r => <tr key={r.name}>
          <td><strong>{r.name}</strong>{r.group && <div className="da-small">{r.group}</div>}</td>
          <td className="da-small">{Object.entries(r.where).map(([c, v]) => `${columnText(columns ?? table.columns, c)} = ${v.join('、')}`).join('；')}</td>
          <td className="da-small">{r.synonyms.filter(s => s !== r.name).join('、') || '—'}</td>
          <td className="da-small">{REVIEW_TEXT[r.review] ?? r.review}</td>
          <td>{deleting === r.name
            ? <><button type="button" className="da-btn da-btn-sm da-btn-danger" disabled={busy} onClick={() => void remove(r.name)}>确认删除</button>
              <button type="button" className="da-btn da-btn-sm" onClick={() => setDeleting(null)}>取消</button></>
            : <><button type="button" className="da-btn da-btn-sm" disabled={!columns} onClick={() => setEditing(r.name)}>编辑</button>
              <button type="button" className="da-btn da-btn-sm" onClick={() => setDeleting(r.name)}>删除</button></>}</td>
        </tr>)}</tbody>
      </table></div>}
  </div>;
}

/** Picks a condition column and some of its sampled values; one caliber per value. */
function BatchForm({ columns, existing, busy, onSubmit, onCancel }: {
  columns: CaliberColumn[]; existing: string[]; busy: boolean;
  onSubmit: (changes: ReturnType<typeof batchRows>) => void; onCancel: () => void;
}) {
  const usable = columns.filter(c => c.values?.length);
  const [column, setColumn] = useState(usable[0]?.name ?? '');
  const [picked, setPicked] = useState<string[]>([]);
  const [template, setTemplate] = useState('{取值}');
  const values = usable.find(c => c.name === column)?.values ?? [];
  const changes = batchRows(column, picked, template, emptyRowEdit(), existing);
  return <section className="da-card" aria-label="批量新建口径" style={{ marginBottom: 12 }}>
    <div className="cw-form-grid">
      <label htmlFor="cw-batch-column">按列</label>
      <select id="cw-batch-column" className="da-input" value={column} onChange={e => { setColumn(e.target.value); setPicked([]); }}>
        {usable.map(c => <option key={c.name} value={c.name}>{columnText(columns, c.name)}</option>)}
      </select>
      <label htmlFor="cw-batch-template">命名</label>
      <div><input id="cw-batch-template" className="da-input" value={template} onChange={e => setTemplate(e.target.value)} />
        <span className="da-small">{'{取值}'} 会换成每个取值，例如“{'{取值}'}会员”</span></div>
    </div>
    <fieldset className="cw-batch-values"><legend className="da-small">选择取值（已有同名口径的会跳过）</legend>
      <label className="cw-check-line"><input type="checkbox" checked={picked.length === values.length && values.length > 0}
        onChange={e => setPicked(e.target.checked ? [...values] : [])} />全选</label>
      {values.map(v => <label key={v} className="cw-check-line"><input type="checkbox" checked={picked.includes(v)}
        onChange={e => setPicked(p => e.target.checked ? [...p, v] : p.filter(x => x !== v))} />{v}</label>)}
    </fieldset>
    <div className="cw-form-actions">
      <button type="button" className="da-btn" disabled={busy} onClick={onCancel}>取消</button>
      <button type="button" className="da-btn da-btn-primary" disabled={busy || !changes.length} onClick={() => onSubmit(changes)}>
        {busy ? '保存中…' : `新建 ${changes.length} 个口径`}</button>
    </div>
  </section>;
}
