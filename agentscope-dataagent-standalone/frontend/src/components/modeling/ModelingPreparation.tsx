import { useEffect, useRef, useState } from 'react';
import Icon from '../Icon';
import BusinessDocumentsPanel from './BusinessDocumentsPanel';
import { confirmTableRole, getFactQueryWindowCandidates, saveFactQueryWindow } from '../../api/modelingWorkflow';
import type { FactQueryWindowCandidate } from '../../api/modelingWorkflow';
import type { ScreeningStatus } from '../../api/fieldScreening';
import { factWindowDraft, factWindowSetup } from '../../utils/factWindowSetup';

const DAYS = [7, 14, 31, 90];
type WindowDraft = { mode: 'LIMITED' | 'UNLIMITED'; days: number; timeColumn: string };
const draftOf = factWindowDraft;
const message = (e: unknown) => e instanceof Error ? e.message : '准备信息保存失败';

/** The preparation checklist reuses existing policies and persists defaults before starting. */
export default function ModelingPreparation({ groupId, mode = 'NORMAL', tables, onEditFields, onReady, onStart, onDocumentsChanged, confirmWindow = false, startSignal = 0, manualCaliberDraft = false, startBlockedReason }: {
  groupId: string;
  mode?: 'NORMAL' | 'CALIBER';
  tables: ScreeningStatus[];
  onEditFields: () => void;
  onReady: (ready: boolean) => void;
  onStart: () => void | Promise<void>;
  onDocumentsChanged: (summary: string) => void;
  confirmWindow?: boolean;
  startSignal?: number;
  manualCaliberDraft?: boolean;
  startBlockedReason?: string;
}) {
  const isCaliber = mode === 'CALIBER';
  const [candidates, setCandidates] = useState<FactQueryWindowCandidate[]>([]);
  const [drafts, setDrafts] = useState<Record<string, WindowDraft>>({});
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [documentsReady, setDocumentsReady] = useState(false);
  const active = useRef(true);
  const generation = useRef(0);
  const operation = useRef(false);
  const readyCallback = useRef(onReady); readyCallback.current = onReady;
  const setup = factWindowSetup(candidates, false);
  const included = tables.reduce((sum, table) => sum + table.included, 0);

  async function load() {
    const current = ++generation.current;
    const isCurrent = () => active.current && current === generation.current;
    setLoading(true); setError('');
    try {
      const values = await getFactQueryWindowCandidates(groupId);
      if (!isCurrent()) return;
      setCandidates(values);
      setDrafts(Object.fromEntries(values.map(table => [table.datasetId, draftOf(table)])));
      readyCallback.current(factWindowSetup(values, true).ready);
    } catch (e) { if (isCurrent()) { setError(message(e)); readyCallback.current(false); } }
    finally { if (isCurrent()) setLoading(false); }
  }
  useEffect(() => { active.current = true; void load(); return () => { active.current = false; generation.current++; }; }, [groupId]);

  async function changeWindow(table: FactQueryWindowCandidate, change: Partial<WindowDraft>) {
    if (operation.current) return;
    operation.current = true; setBusy(true); setError('');
    const value = { ...drafts[table.datasetId], ...change };
    setDrafts(previous => ({ ...previous, [table.datasetId]: value }));
    readyCallback.current(false);
    try {
      const saved = await saveFactQueryWindow(groupId, { datasetId: table.datasetId, ...value, days: value.mode === 'LIMITED' ? value.days : undefined });
      if (!active.current) return;
      const next = candidates.map(item => item.datasetId === table.datasetId ? saved : item);
      setCandidates(next);
      readyCallback.current(factWindowSetup(next, true).ready);
    } catch (e) { if (active.current) setError(message(e)); }
    finally { operation.current = false; if (active.current) setBusy(false); }
  }
  async function role(table: FactQueryWindowCandidate, value: 'FACT' | 'DIMENSION') {
    if (operation.current) return;
    operation.current = true; setBusy(true); setError(''); readyCallback.current(false);
    try { await confirmTableRole(groupId, table.datasetId, value); if (active.current) await load(); }
    catch (e) { if (active.current) setError(message(e)); }
    finally { operation.current = false; if (active.current) setBusy(false); }
  }
  async function proceed(startModeling: boolean) {
    if (operation.current || loading || !tables.length || (startModeling && !documentsReady) || setup.unknown.length) return;
    operation.current = true; setBusy(true); setError('');
    try {
      // Persist unsaved defaults or retry failed edits; never start against an unconfigured policy.
      const savedPolicies = new Map<string, FactQueryWindowCandidate>();
      for (const table of setup.facts) {
        const value = drafts[table.datasetId];
        if (!table.mode || table.mode !== value.mode || table.timeColumn !== value.timeColumn || (value.mode === 'LIMITED' && table.windowDays !== value.days)) {
          const saved = await saveFactQueryWindow(groupId, { datasetId: table.datasetId, ...value, days: value.mode === 'LIMITED' ? value.days : undefined });
          savedPolicies.set(table.datasetId, saved);
        }
        if (!active.current) return;
      }
      setCandidates(previous => previous.map(table => savedPolicies.get(table.datasetId) ?? table));
      readyCallback.current(true);
      if (startModeling) await onStart();
    } catch (e) { if (active.current) { readyCallback.current(false); setError(message(e)); } }
    finally { operation.current = false; if (active.current) setBusy(false); }
  }

  const preparationBlock = busy ? '正在保存准备信息…'
    : loading ? '正在读取查询时间范围…'
    : !tables.length ? '请先关联数据表。'
    : setup.unknown.length > 0 ? '请先确认上方待处理数据表的类型。'
    : error && candidates.length === 0 ? '请重新读取查询时间范围。'
    : !documentsReady ? '请等业务文档加载或保存完成。如有错误，可在上方重试。'
    : startBlockedReason;
  const start = () => {
    if (!preparationBlock) void proceed(true);
  };
  const startRef = useRef(start); startRef.current = start;
  const handledSignal = useRef(startSignal);
  useEffect(() => {
    if (handledSignal.current === startSignal) return;
    handledSignal.current = startSignal;
    startRef.current();
  }, [startSignal]);

  return <div className="mp-wrap"><section className="mp-card" aria-label="建模准备清单">
    <header className="mp-heading"><span className="mp-complete"><Icon name="check" size="sm" /></span><div>
      <h2>{!tables.length ? '请先准备数据' : `字段整理完成${loading ? '' : setup.facts.length || setup.unknown.length ? '，请核对查询范围' : isCaliber ? '，请准备业务口径文档' : '，可以开始了'}`}</h2>
      <p>{!tables.length ? '返回分析主题上传文件或关联数据表，再来整理字段。' : <>{tables.length} 张表 · {included} 个字段已确认。{loading ? '正在读取准备信息…' : isCaliber
        ? (setup.facts.length || setup.unknown.length ? '请核对查询范围，并在下方为数据表绑定上传口径文档。' : '口径问数依据业务文档起草口径清单，建议先在下方绑定上传。')
        : (setup.facts.length || setup.unknown.length ? '查询范围已按默认填好，业务文档可选。' : '没有需要配置的查询范围，业务文档可选。')}</>}</p>
    </div></header>
    <div className="mp-row"><span className="mp-row-icon mp-row-icon-ok"><Icon name="table" size="sm" /></span>
      <div className="mp-row-text"><strong>字段</strong><small>{tables.map(t => `${t.name} ${t.included} 纳入`).join(' · ')}</small></div>
      <button type="button" className="mp-button" disabled={busy} onClick={onEditFields}>修改</button>
    </div>
    {loading && <div className="mp-loading" role="status">正在确认查询时间范围…</div>}
    {!loading && (setup.unknown.length > 0 || setup.facts.length > 0) && <div data-tour="window-modal">
    {setup.unknown.map(table => <div key={table.datasetId} className="mp-row mp-role-row">
      <span className="mp-row-icon"><Icon name="clock" size="sm" /></span>
      <div className="mp-row-text"><strong>{table.tableName} 是事实表还是维度表？</strong><small>事实表需要设置查询范围；用户、商品等维度表不需要。</small></div>
      <div className="mp-role-actions"><button type="button" className="mp-button" disabled={busy} onClick={() => void role(table, 'FACT')}>事实表</button><button type="button" className="mp-button" disabled={busy} onClick={() => void role(table, 'DIMENSION')}>维度表</button></div>
    </div>)}
    {setup.facts.map(table => {
      const value = drafts[table.datasetId];
      const unsaved = table.mode !== value.mode || table.timeColumn !== value.timeColumn || (value.mode === 'LIMITED' && table.windowDays !== value.days);
      return <section key={table.datasetId} className="mp-window" aria-label={`${table.tableName} 查询时间范围`}>
        <div className="mp-row"><span className="mp-row-icon mp-row-icon-ok"><Icon name="clock" size="sm" /></span>
          <div className="mp-row-text"><strong>查询时间范围</strong><small>{table.tableName} · 事实表 · {value.mode === 'LIMITED' ? `单次最多 ${value.days} 天` : '不限制'}，按 <code>{value.timeColumn}</code></small></div>
          <span className="mp-quiet">{busy ? '保存中…' : unsaved ? !table.mode && value.mode === 'UNLIMITED' ? '默认不限制，开始前保存' : '改动未保存，开始前重试' : '改动即生效'}</span>
        </div>
        <div className="mp-window-fields"><label><span>按哪个时间字段限定</span><select aria-label={`${table.tableName} 时间字段`} disabled={busy} value={value.timeColumn} onChange={e => void changeWindow(table, { timeColumn: e.target.value })}>{table.temporalColumns.map(column => <option key={column} value={column}>{column}</option>)}</select></label>
          <div><span className="mp-field-label">单次查询最多覆盖</span><div className="mp-chips" role="group" aria-label={`${table.tableName} 查询天数`}>{DAYS.map(days => <button type="button" key={days} disabled={busy} aria-pressed={value.mode === 'LIMITED' && value.days === days} onClick={() => void changeWindow(table, { mode: 'LIMITED', days })}>{days} 天</button>)}<button type="button" disabled={busy} aria-pressed={value.mode === 'UNLIMITED'} onClick={() => void changeWindow(table, { mode: 'UNLIMITED' })}>不限制</button></div></div>
          <p className="mp-window-note"><span>{value.mode === 'LIMITED' ? `问数时 ${value.timeColumn} 的范围不能超过 ${value.days} 天，超出时会请用户缩小范围。` : '不限制查询范围，适合数据量较小的表。'}</span><button type="button" className="mp-text-button" disabled={busy} onClick={() => void role(table, 'DIMENSION')}>不是事实表？标为维度表</button></p>
        </div>
      </section>;
    })}
    {confirmWindow && setup.unknown.length === 0 && <div className="mp-tour-window"><button type="button" className="mp-button mp-primary" disabled={busy} onClick={() => void proceed(false)}>确认范围，继续</button></div>}
    </div>}
    <BusinessDocumentsPanel groupId={groupId} variant="setup" caliberMode={isCaliber} tableNames={tables.map(t => t.name)} onChanged={onDocumentsChanged} onReadyChange={setDocumentsReady} />
    {error && <div className="mp-error" role="alert">{error} <button type="button" className="mp-text-button" disabled={busy} onClick={() => void load()}>重新读取</button></div>}
    <footer className="mp-footer"><p id="modeling-start-description" role="status">{preparationBlock || (manualCaliberDraft
      ? '自动建模会补充新表和字段说明。完成后可到口径页按业务文档逐表起草。'
      : isCaliber
      ? <><strong>开始后会自动建模并起草口径清单</strong>。已绑定文档的表将直接进入核对阶段，未传文档的表稍后也可在「资料」页补充。</>
      : <><strong>不传文档也能开始</strong>。助手会读取资料、建模、写草稿并校验。</>)}</p>
      <button type="button" className="mp-button mp-primary" data-tour="model-start" aria-describedby="modeling-start-description" disabled={!!preparationBlock} onClick={start}>{busy ? '正在保存…' : '开始自动建模'}</button>
    </footer>
  </section></div>;
}
