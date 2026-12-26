import { useCallback, useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { getCalibers } from '../../api/calibers';
import type { CaliberTable } from '../../api/calibers';
import CaliberDimensions from './CaliberDimensions';
import CaliberOverview from './CaliberOverview';
import CaliberPublishDrawer from './CaliberPublishDrawer';
import CaliberReview from './CaliberReview';
import CaliberRows from './CaliberRows';
import CaliberVerify from './CaliberVerify';
import { caliberLabel, caliberRequest, caliberStage, nextCaliberTable } from './caliberPresentation';
import type { CaliberStep, CheckItem } from './caliberPresentation';
import './ModelingOptimization.css';
import './CaliberPanel.css';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/**
 * spec153: the caliber page in steps. The overview shows each table's stage; a table is reviewed one
 * caliber at a time and then verified one question at a time; the publish check lists what blocks the
 * release. Review and verdicts are a person's own clicks (spec149), verification never runs a query.
 * Where the person is lives in the URL ({@code table}, {@code step}, {@code item}, {@code check}).
 */
export default function CaliberPanel({ groupId, assistantIdle, manualDraft, onDraft, onAsk, onPublish, onDocuments }: {
  groupId: string;
  assistantIdle: boolean;
  manualDraft: boolean;
  /** Queues a caliber turn that copies the documents; returns whether it was queued. */
  onDraft: (text: string, label: string) => boolean;
  /** Prefills the modeling conversation; the person finishes and sends the request. */
  onAsk: (text: string) => void;
  /** Opens the draft bar's release review, where the knowledge base is published. */
  onPublish: () => void;
  /** Opens the documents page, where business documents are uploaded. */
  onDocuments: () => void;
}) {
  const [params, setParams] = useSearchParams();
  const [tables, setTables] = useState<CaliberTable[] | null>(null);
  const [error, setError] = useState('');

  const refresh = useCallback(async () => setTables(await getCalibers(groupId)), [groupId]);
  // A finished turn may have drafted or changed a list; reload when the assistant becomes idle.
  useEffect(() => { if (assistantIdle) void refresh().catch(e => setError(message(e))); }, [refresh, assistantIdle]);
  useEffect(() => {
    const onUpdated = (event: Event) => {
      if ((event as CustomEvent<{ groupId: string }>).detail?.groupId === groupId) {
        void refresh().catch(e => setError(message(e)));
      }
    };
    window.addEventListener('modeling:updated', onUpdated);
    return () => window.removeEventListener('modeling:updated', onUpdated);
  }, [groupId, refresh]);

  const navigate = (next: { table?: string | null; step?: CaliberStep | null; item?: string | null; check?: boolean }) =>
    setParams(previous => {
      const out = new URLSearchParams(previous);
      for (const [key, value] of Object.entries({ table: next.table, step: next.step, item: next.item }))
        if (value === null) out.delete(key); else if (value !== undefined) out.set(key, value);
      if (next.check !== undefined) { if (next.check) out.set('check', '1'); else out.delete('check'); }
      return out;
    });
  const replace = (next: CaliberTable) => {
    setTables(previous => previous?.map(t => t.model === next.model ? next : t) ?? previous);
    window.dispatchEvent(new CustomEvent('modeling:updated', { detail: { groupId } }));
  };
  const draft = (t: CaliberTable) => { if (onDraft(caliberRequest(t), caliberLabel(t))) setError(''); };
  const go = (model: string | undefined, step: CheckItem['step']) => {
    if (step === 'document') { navigate({ check: false }); onDocuments(); return; }
    const t = tables?.find(x => x.model === model);
    if (!t || !step) { navigate({ check: false }); return; }
    if (step === 'draft') { navigate({ check: false }); draft(t); return; }
    navigate({ table: t.model, step, item: null, check: false });
  };

  const table = tables?.find(t => t.model === params.get('table')) ?? null;
  const rawStep = params.get('step');
  const step: CaliberStep | null = rawStep === 'verify' || rawStep === 'review' || rawStep === 'dimensions' || rawStep === 'calibers' ? rawStep : null;
  const openDimensions = () => navigate({ step: 'dimensions', item: null });
  const openCalibers = () => navigate({ step: 'calibers', item: null });
  const back = () => navigate({ table: null, step: null, item: null });
  const work = table && tables && caliberStage(table) === 'ready' ? nextCaliberTable(tables, table.model) : null;
  const next = work?.next;
  const canPublish = work?.blocked === false && table?.published !== 'CURRENT';
  const completionAction = !work ? null : next ? <>
    <button type="button" className="da-btn" onClick={back}>返回口径总览</button>
    <button type="button" className="da-btn da-btn-primary" onClick={() => go(next.table.model, next.step)}>
      {next.step === 'verify' ? '继续验证下一张表' : '继续核对下一张表'}</button>
  </> : <button type="button" className={`da-btn${canPublish ? ' da-btn-primary' : ''}`} onClick={canPublish ? onPublish : back}>
    {canPublish ? '去发布' : '返回口径总览'}</button>;
  const completionMessage = next ? `还有 ${work?.remaining} 张表待处理。接下来${next.step === 'verify' ? '验证' : '核对'}「${next.table.subject ?? next.table.model}」。`
    : work?.blocked ? '可回到口径总览查看剩余事项。'
    : canPublish ? '全库口径已就绪，可以进入发布检查。' : '';

  return <section className="sm-pane cw-pane" aria-label="口径与维度">
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {tables === null ? <div className="da-small">{error ? '读取失败' : '加载中…'}</div>
      : table && step === 'review' ? <CaliberReview key={table.model} groupId={groupId} table={table} item={params.get('item')}
        onItem={item => navigate({ item })} onReplace={replace} onBack={back} onVerify={() => navigate({ step: 'verify', item: null })}
        onAsk={onAsk} onDraft={() => draft(table)} assistantIdle={assistantIdle} onCheck={() => navigate({ check: true })}
        onPublish={canPublish ? onPublish : undefined} onDimensions={openDimensions} onCalibers={openCalibers} completionAction={completionAction} />
      : table && step === 'dimensions' ? <CaliberDimensions key={table.model} groupId={groupId} table={table}
        onBack={back} onCalibers={openCalibers}
        onSaved={() => window.dispatchEvent(new CustomEvent('modeling:updated', { detail: { groupId } }))} />
      : table && step === 'calibers' ? <CaliberRows key={table.model} groupId={groupId} table={table}
        onBack={back} onDimensions={openDimensions} onReplace={replace} />
      : table && step === 'verify' ? <CaliberVerify key={table.model} groupId={groupId} table={table} item={params.get('item')}
        onItem={item => navigate({ item })} onReplace={replace} onBack={back} onReview={item => navigate({ step: 'review', item })}
        onCheck={() => navigate({ check: true })} onPublish={canPublish ? onPublish : undefined} onDimensions={openDimensions} onCalibers={openCalibers}
        completionAction={completionAction} completionMessage={completionMessage} />
      : <CaliberOverview groupId={groupId} tables={tables} assistantIdle={assistantIdle} manualDraft={manualDraft} onGo={go}
        onReplace={replace} onReload={setTables}
        onOpen={(model, next) => navigate({ table: model, step: next, item: null })} onCheck={() => navigate({ check: true })} onPublish={onPublish} />}
    {tables !== null && params.get('check') === '1' && <CaliberPublishDrawer tables={tables} assistantIdle={assistantIdle}
      onGo={go} onClose={() => navigate({ check: false })}
      onPublish={() => { navigate({ check: false }); onPublish(); }} />}
  </section>;
}
