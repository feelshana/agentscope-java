import { Fragment, useEffect, useState } from 'react';
import { getDimensions, sampleDimension, sampleDimensionChains, saveDimensions } from '../../api/calibers';
import type { CaliberTable, DimensionChain, DimensionColumn, DimensionRole, DimensionView } from '../../api/calibers';
import CaliberStepper from './CaliberStepper';
import { chainTree, defaultChoices, dimensionProblems, toDimensionSettings } from './caliberPresentation';
import type { ChainNode } from './caliberPresentation';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const split = (text: string) => text.split(/[,，、\s]+/).map(s => s.trim()).filter(Boolean);

const PROFILE_TEXT: Record<DimensionColumn['profile'], string> = {
  PROFILED: '已采样',
  TOO_MANY: '取值超过 500 个',
  FAILED: '采样失败',
  PENDING: '尚未采样',
  SKIPPED: '不采样',
};

const ROLE_TEXT: Record<DimensionRole, string> = {
  unset: '未设置',
  condition: '筛选条件',
  scope: '统计范围',
  off: '不使用',
};

/**
 * spec163 A4: the dimensions tab of one caliber list. Every column that can be a dimension is listed with
 * its role — filter column, scope dimension (with a total and a default) or not used. spec164: a person
 * samples each column on its own (one day); upper columns form hierarchies whose value combinations are
 * sampled on saving and shown as trees. Aliases and descriptions are given here and nowhere else.
 * Saving writes the draft (scope into the list, the rest into the dictionary); it takes effect on publish.
 */
export default function CaliberDimensions({ groupId, table, onBack, onCalibers, onSaved }: {
  groupId: string;
  table: CaliberTable;
  onBack: () => void;
  /** Opens the calibers tab of the same table. */
  onCalibers?: () => void;
  onSaved: () => void;
}) {
  const listPath = table.listPath ?? '';
  const [columns, setColumns] = useState<DimensionColumn[] | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [chains, setChains] = useState<DimensionChain[]>([]);
  // The column being sampled, so only its button shows progress.
  const [sampling, setSampling] = useState<string | null>(null);

  useEffect(() => {
    if (!listPath) return;
    getDimensions(groupId, listPath).then(v => { setColumns(v.columns); setChains(v.chains ?? []); setDirty(false); })
      .catch(e => setError(message(e)));
  }, [groupId, listPath]);

  // Unsaved settings are lost on leaving: warn on closing the page and on going back to the list.
  useEffect(() => {
    if (!dirty) return;
    const warn = (e: BeforeUnloadEvent) => { e.preventDefault(); e.returnValue = ''; };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);
  const leave = () => { if (!dirty || window.confirm('维度设置还没保存，离开后这些修改会丢失。确定离开吗？')) onBack(); };

  const updateColumn = (column: string, change: Partial<DimensionColumn>) => {
    setColumns(prev => prev?.map(c => c.column === column ? { ...c, ...change } : c) ?? prev);
    setDirty(true);
  };
  const updateValue = (column: string, value: string, change: Partial<DimensionColumn['values'][number]>) => {
    setColumns(prev => prev?.map(c => c.column !== column ? c
      : { ...c, values: c.values.map(v => v.value === value ? { ...v, ...change } : v) }) ?? prev);
    setDirty(true);
  };
  const setRole = (c: DimensionColumn, role: DimensionRole) => {
    const guess = c.values.find(v => /^(全部|全国|合计|汇总)$/.test(v.value))?.value ?? null;
    const total = role === 'scope' ? c.total ?? guess : c.total;
    updateColumn(c.column, { role, total, defaultValue: role === 'scope' ? c.defaultValue ?? total : null });
  };
  /** Samples one column; the other columns keep what is being edited. */
  const sample = async (c: DimensionColumn) => {
    setSampling(c.column); setError(''); setNotice('');
    try {
      const view = await sampleDimension(groupId, listPath, c.column);
      const fresh = view.columns.find(x => x.column === c.column);
      setColumns(prev => prev?.map(x => x.column === c.column && fresh
        ? { ...fresh, role: x.role, label: x.label, words: x.words, total: x.total, defaultValue: x.defaultValue, parent: x.parent } : x) ?? prev);
      setNotice(fresh?.profile === 'FAILED' ? `${c.column} 采样失败` : `${c.column} 已采样${fresh?.sampledOn ? `（${fresh.sampledOn}）` : ''}`);
    } catch (e) { setError(message(e)); } finally { setSampling(null); }
  };
  const run = async (action: () => Promise<DimensionView>, done: string) => {
    setBusy(true); setError(''); setNotice('');
    try {
      const view = await action();
      setColumns(view.columns); setChains(view.chains ?? []); setDirty(false); setNotice(done); onSaved();
    } catch (e) { setError(message(e)); } finally { setBusy(false); }
  };

  const problems = columns ? dimensionProblems(columns) : [];
  const scopeColumns = columns?.filter(c => c.role === 'scope') ?? [];

  return <div className="cw-step-page">
    <CaliberStepper table={table} step="dimensions" onBack={leave} lockedReason={dirty ? '先保存维度设置' : undefined}
      hint="逐列点“采样”读取取值（日表取前天一天，月表取最新一期），再设定用途、上级和取值别名。给已采样的统计范围维度选好上级后，保存时平台读取这条层级的取值组合。保存进入草稿，发布后问数生效。"
      actions={<>
        <button type="button" className="da-btn da-btn-sm da-btn-primary" disabled={busy || !dirty || !columns || problems.length > 0}
          onClick={() => columns && void run(() => saveDimensions(groupId, listPath, toDimensionSettings(columns)), '已保存到草稿')}>保存</button>
      </>} />
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {notice && <div role="status" className="da-alert">{notice}</div>}
    {problems.length > 0 && <ul className="cw-problems" role="status">{problems.map(p => <li key={p}>{p}</li>)}</ul>}
    {!listPath ? <div className="da-card sm-empty">还没有口径清单，先起草表说明与指标，再设置维度。</div>
      : columns === null ? <div className="da-small">{error ? '读取失败' : '加载中…'}</div>
      : <div className="cw-table-wrap"><table className="da-table cw-dim-table" aria-label="维度">
        <thead><tr><th>列</th><th>显示名</th><th>用途</th><th>用户叫法</th><th>汇总值</th><th>用户没说时取</th><th>上级维度</th><th>取值</th><th /></tr></thead>
        <tbody>{columns.map(c => {
          const used = c.usedBy.length > 0;
          const values = c.values.map(v => v.value);
          return <Fragment key={c.column}>
            <tr>
              <td className="cw-dim-col"><code>{c.column}</code>{used && <div className="da-small" title={c.usedBy.join('、')}>{c.usedBy.length} 个口径使用</div>}</td>
              <td><input className="da-input" aria-label={`${c.column}的显示名`} value={c.label}
                onChange={e => updateColumn(c.column, { label: e.target.value })} /></td>
              <td><select className="da-input" aria-label={`${c.column}的用途`} value={c.role}
                onChange={e => setRole(c, e.target.value as DimensionRole)}>
                {(Object.keys(ROLE_TEXT) as DimensionRole[]).map(r => <option key={r} value={r}
                  disabled={(r === 'off' || r === 'scope') && used}>{ROLE_TEXT[r]}</option>)}
              </select></td>
              <td><input className="da-input" aria-label={`${c.column}的叫法`} value={c.words.join('、')} placeholder="例如：渠道"
                disabled={c.role === 'off'} onChange={e => updateColumn(c.column, { words: split(e.target.value) })} /></td>
              <td>{c.role === 'scope' ? <ValuePick label={`${c.column}的汇总值`} value={c.total} values={values}
                onChange={total => updateColumn(c.column, { total })} /> : <span className="da-small">—</span>}</td>
              <td>{c.role === 'scope' ? <ValuePick label={`${c.column}的默认值`} value={c.defaultValue} values={values}
                onChange={defaultValue => updateColumn(c.column, { defaultValue })} />
                : c.role === 'condition' && table.lookup ? <DefaultPick column={c}
                  onChange={defaultValue => updateColumn(c.column, { defaultValue })} /> : <span className="da-small">—</span>}</td>
              <td>{c.role === 'scope' ? <select className="da-input" aria-label={`${c.column}的上级维度`} value={c.parent ?? ''}
                onChange={e => updateColumn(c.column, { parent: e.target.value || null })}>
                <option value="">无</option>
                {scopeColumns.filter(x => x.column !== c.column && (x.profile === 'PROFILED' || x.column === c.parent)).map(x => <option key={x.column} value={x.column}>{x.label}</option>)}
              </select> : <span className="da-small">—</span>}</td>
              <td className="da-small">{c.profile === 'SKIPPED' ? `不采样：${c.skipReason}`
                : <>{c.profile === 'FAILED' ? <span title={c.skipReason ?? ''} className="cw-dim-failed">{`采样失败：${c.skipReason ?? ''}`}</span>
                  : c.profile === 'PENDING' ? null
                  : `${PROFILE_TEXT[c.profile]}${c.values.length ? ` · ${c.values.length} 个` : ''}${c.sampledOn ? ` · ${c.sampledOn}` : ''}`}
                  {' '}<button type="button" className="da-btn da-btn-sm" disabled={busy || sampling !== null}
                    title="只读这一列在前天（月表最新一期）的取值" onClick={() => void sample(c)}>
                    {sampling === c.column ? '采样中…' : c.profile === 'PENDING' ? '采样' : '重新采样'}</button></>}</td>
              <td><button type="button" className="da-btn da-btn-sm" aria-expanded={open === c.column}
                disabled={!c.values.length} onClick={() => setOpen(open === c.column ? null : c.column)}>取值与别名</button></td>
            </tr>
            {open === c.column && <tr><td colSpan={9}>
              <table className="da-table" aria-label={`${c.label}的取值`}>
                <thead><tr><th>取值</th><th>使用处</th><th>采样中</th><th>别名</th><th>说明</th><th>隐藏</th><th>保留</th></tr></thead>
                <tbody>{c.values.map(v => <tr key={v.value}>
                  <td>{v.value}{v.total && <span className="da-small">（汇总值）</span>}</td>
                  <td className="da-small">{v.writtenIn.join('、') || '—'}</td>
                  <td>{v.inData === null ? (v.writtenIn.length ? <span className="da-small" title="来自表说明或文档，未经采样">来自文档</span> : '—')
                    : v.inData ? '有' : <strong>无</strong>}</td>
                  <td><input className="da-input" aria-label={`${v.value}的别名`} value={v.aliases.join('、')}
                    onChange={e => updateValue(c.column, v.value, { aliases: split(e.target.value) })} /></td>
                  <td><input className="da-input" aria-label={`${v.value}的说明`} value={v.description ?? ''}
                    onChange={e => updateValue(c.column, v.value, { description: e.target.value || null })} /></td>
                  <td><input type="checkbox" aria-label={`隐藏${v.value}`} checked={v.hidden}
                    onChange={e => updateValue(c.column, v.value, { hidden: e.target.checked })} /></td>
                  <td><input type="checkbox" aria-label={`保留${v.value}`} title="采样中没有这个取值但仍要保留" checked={v.keep}
                    onChange={e => updateValue(c.column, v.value, { keep: e.target.checked })} /></td>
                </tr>)}</tbody>
              </table>
            </td></tr>}
          </Fragment>;
        })}</tbody>
      </table></div>}
    {columns && chains.length > 0 && <section className="cw-dim-chains" aria-label="层级">
      <div className="cw-dim-chains-head"><h3>层级</h3>
        <button type="button" className="da-btn da-btn-sm" disabled={busy || dirty} title={dirty ? '先保存再重新采样' : '按前天一天重新读取各层级的取值组合'}
          onClick={() => void run(() => sampleDimensionChains(groupId, listPath), '层级组合已重新采样')}>重新采样层级</button></div>
      {chains.map(chain => {
        const totals = chain.columns.map(col => columns.find(c => c.column.toLowerCase() === col.toLowerCase())?.total ?? null);
        return <details key={chain.columns.join('>')} className="cw-dim-chain">
          <summary>{chain.labels.join(' → ')}<span className="da-small">{` · ${chain.rows.length} 个组合${chain.day ? ` · ${chain.day}` : ''}`}</span></summary>
          <ChainTree nodes={chainTree(chain, totals)} />
        </details>;
      })}
    </section>}
  </div>;
}

function ChainTree({ nodes }: { nodes: ChainNode[] }) {
  if (!nodes.length) return null;
  return <ul className="cw-dim-tree">{nodes.map(n => <li key={n.value}>{n.value}
    {n.marks.map(m => <span key={m} className="cw-dim-mark">{m}</span>)}
    <ChainTree nodes={n.children} /></li>)}</ul>;
}

/** What a filter column of a combination table takes when the question does not say. */
function DefaultPick({ column, onChange }: { column: DimensionColumn; onChange: (v: string | null) => void }) {
  const { total, options } = defaultChoices(column);
  if (!options.length) return <span className="da-small">{column.profile === 'PENDING' ? '采样后可选' : '—'}</span>;
  return <select className="da-input" aria-label={`${column.column}的默认值`} value={column.defaultValue ?? ''} onChange={e => onChange(e.target.value || null)}>
    <option value="">{total ? `汇总值（${total}）` : '不设'}</option>
    {options.map(v => <option key={v} value={v}>{v}</option>)}
  </select>;
}

/** A sampled value, or one typed when the column was not sampled. */
function ValuePick({ label, value, values, onChange }: { label: string; value: string | null; values: string[]; onChange: (v: string | null) => void }) {
  if (!values.length) return <input className="da-input" aria-label={label} value={value ?? ''} placeholder="输入取值"
    onChange={e => onChange(e.target.value.trim() || null)} />;
  return <select className="da-input" aria-label={label} value={value ?? ''} onChange={e => onChange(e.target.value || null)}>
    <option value="">请选择</option>
    {value && !values.includes(value) && <option value={value}>{value}（采样中没有）</option>}
    {values.map(v => <option key={v} value={v}>{v}</option>)}
  </select>;
}
