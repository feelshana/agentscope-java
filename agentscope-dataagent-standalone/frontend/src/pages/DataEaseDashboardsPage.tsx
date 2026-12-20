import { FormEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import Markdown from '../components/Markdown';
import { stream } from '../api/chat';
import { turns } from '../api/sessions';
import {
  DATAEASE_AGENT_ID, DATAEASE_MAX_DATASETS, DataEaseChart, DataEaseConversation, DataEaseDataset, DataEaseDatasetSummary,
  DataEaseSession, DataEaseStatus, bindDataEaseSession, dataEaseCharts, dataEaseConversations, dataEaseDatasetSummary,
  dataEaseDatasets, dataEaseSession, dataEaseStatus, dataEaseViewUrl, undoDataEaseDashboard,
} from '../api/dataease';
import { CHART_ONLY, INSTRUCTIONS, replay, scoped, starterQuestions, unscoped } from '../utils/dataeaseAssist';

type Line =
  | { role: 'user' | 'assistant' | 'tool' | 'error' | 'note'; text: string }
  | { role: 'understood'; datasets: DataEaseDatasetSummary[] };

const TOOL_NAMES: Record<string, string> = {
  de_dataset_fields: '读取数据集字段',
  de_current_dashboard: '读取当前仪表盘',
  de_save_dashboard: '保存仪表盘',
};

const STEPS = ['选数据', '理解数据', '生成并发布', '对话修改'];
const BLUE = '#1664ff';
const MUTED = 'var(--da-text-secondary)';
const BORDER = 'var(--da-border)';

function datasetLabel(d: DataEaseDataset) { return d.path ? `${d.path} / ${d.name}` : d.name; }

function when(ms: number) {
  const d = new Date(ms);
  return Number.isNaN(d.getTime()) ? '' : d.toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

function Tags({ items, color, bg, limit = 10 }: { items: string[]; color: string; bg: string; limit?: number }) {
  return <>
    {items.slice(0, limit).map(x => (
      <span key={x} style={{ display: 'inline-block', fontSize: 12, padding: '0 6px', borderRadius: 4, margin: '2px 4px 2px 0', color, background: bg }}>{x}</span>
    ))}
    {items.length > limit && <span style={{ fontSize: 12, color: MUTED }}>等 {items.length} 个</span>}
  </>;
}

function Chip({ label, onClick, disabled, active }: { label: string; onClick: () => void; disabled?: boolean; active?: boolean }) {
  return (
    <button type="button" disabled={disabled} onClick={onClick}
      style={{ fontSize: 12, border: `1px solid ${active ? BLUE : BORDER}`, color: active ? BLUE : 'inherit', borderRadius: 12, padding: '1px 10px', background: '#fff', cursor: disabled ? 'default' : 'pointer', whiteSpace: 'nowrap' }}>
      {label}
    </button>
  );
}

function ConversationList({ items, current, onOpen }: { items: DataEaseConversation[]; current?: string; onOpen: (id: string) => void }) {
  if (items.length === 0) return <div style={{ fontSize: 13, color: MUTED, padding: 8 }}>还没有对话记录。</div>;
  return (
    <div style={{ display: 'grid', gap: 6 }}>
      {items.map(c => (
        <button key={c.conversationId} type="button" onClick={() => onOpen(c.conversationId)}
          style={{ textAlign: 'left', background: c.conversationId === current ? '#e8f3ff' : '#fff', border: `1px solid ${BORDER}`, borderRadius: 8, padding: '8px 10px', cursor: 'pointer', font: 'inherit', color: 'inherit' }}>
          <div style={{ fontWeight: 600, fontSize: 13, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{c.dashboardName || '（尚未生成仪表盘）'}</div>
          <div style={{ fontSize: 12, color: MUTED, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            {c.datasets.map(d => d.name).join('、')} · {when(c.updatedAt)}
          </div>
        </button>
      ))}
    </div>
  );
}

/** Chat on DataEase datasets to build a native dashboard that stays editable in DataEase. */
export default function DataEaseDashboardsPage() {
  const [params, setParams] = useSearchParams();
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [datasets, setDatasets] = useState<DataEaseDataset[]>([]);
  const [chosen, setChosen] = useState<string[]>([]);
  const [summaries, setSummaries] = useState<Record<string, DataEaseDatasetSummary | 'loading' | 'error'>>({});
  const [query, setQuery] = useState('');
  const [conversationId, setConversationId] = useState(() => params.get('c') || crypto.randomUUID());
  const [session, setSession] = useState<DataEaseSession | null>(null);
  const [history, setHistory] = useState<DataEaseConversation[]>([]);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [lines, setLines] = useState<Line[]>([]);
  const [input, setInput] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [frameKey, setFrameKey] = useState(0);
  const [charts, setCharts] = useState<DataEaseChart[]>([]);
  const [undoable, setUndoable] = useState(0);
  const [target, setTarget] = useState<DataEaseChart | null>(null);
  const [instructionsOpen, setInstructionsOpen] = useState(false);
  const abort = useRef<AbortController | null>(null);
  const bottom = useRef<HTMLDivElement | null>(null);

  const loadHistory = useCallback(() => {
    dataEaseConversations().then(setHistory).catch(() => undefined);
  }, []);

  const loadCharts = useCallback((id: string) => {
    dataEaseCharts(id).then(r => {
      setCharts(r.charts);
      setUndoable(r.undoable);
      setTarget(t => (t && r.charts.some(c => c.id === t.id) ? t : null));
    }).catch(() => undefined);
  }, []);

  /** Reopens a stored conversation: its datasets, dashboard and messages. */
  const open = useCallback(async (id: string) => {
    abort.current?.abort();
    setHistoryOpen(false);
    setError('');
    setConversationId(id);
    setParams({ c: id }, { replace: true });
    setTarget(null);
    setCharts([]);
    setUndoable(0);
    try {
      const s = await dataEaseSession(id);
      setSession(s);
      const stored = await turns(DATAEASE_AGENT_ID, id).catch(() => []);
      setLines(replay(stored, TOOL_NAMES));
      if (s?.dashboardId) loadCharts(id);
      setFrameKey(k => k + 1);
    } catch (e) {
      setError(String((e as Error).message));
    }
  }, [loadCharts, setParams]);

  useEffect(() => {
    const controller = new AbortController();
    dataEaseStatus(controller.signal).then(s => {
      setStatus(s);
      if (!s.enabled || !s.allowed) return;
      loadHistory();
      const c = params.get('c');
      if (c) void open(c);
      return dataEaseDatasets(controller.signal).then(setDatasets);
    }).catch(e => { if (!controller.signal.aborted) setError(String((e as Error).message)); });
    return () => controller.abort();
    // Load once; later conversation changes go through open().
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => { bottom.current?.scrollIntoView({ block: 'end' }); }, [lines]);

  const bound = session?.datasets?.length ? session.datasets : null;
  const asked = lines.filter(l => l.role === 'user').length;
  const step = !bound ? 0 : !session?.dashboardId ? 1 : asked > 1 ? 3 : 2;
  const visible = useMemo(() => {
    const q = query.trim().toLowerCase();
    const list = q ? datasets.filter(d => datasetLabel(d).toLowerCase().includes(q)) : datasets;
    return [...datasets.filter(d => chosen.includes(d.id)), ...list.filter(d => !chosen.includes(d.id))].slice(0, 60);
  }, [datasets, query, chosen]);
  // In production the page and the editor share a domain; elsewhere the editor uses its own login.
  const crossOrigin = useMemo(() => {
    try { return !!status?.editorRoot && new URL(status.editorRoot, location.href).origin !== location.origin; } catch { return false; }
  }, [status]);
  const viewUrl = session?.dashboardId && status?.editorRoot ? dataEaseViewUrl(status.editorRoot, session.dashboardId) : null;
  const understood = lines.find((l): l is Extract<Line, { role: 'understood' }> => l.role === 'understood');
  const starters = useMemo(() => starterQuestions(
    (understood?.datasets ?? []).map(d => ({ name: d.name, dimensions: d.dimensions, measures: d.measures, dateFields: d.dateFields })),
  ), [understood]);

  const loadSummary = (id: string) => {
    if (summaries[id] && summaries[id] !== 'error') return;
    setSummaries(prev => ({ ...prev, [id]: 'loading' }));
    dataEaseDatasetSummary(id)
      .then(s => setSummaries(prev => ({ ...prev, [id]: s })))
      .catch(() => setSummaries(prev => ({ ...prev, [id]: 'error' })));
  };

  const toggle = (id: string) => {
    if (chosen.includes(id)) { setChosen(prev => prev.filter(x => x !== id)); return; }
    if (chosen.length >= DATAEASE_MAX_DATASETS) return;
    setChosen(prev => [...prev, id]);
    loadSummary(id);
  };

  const newConversation = () => {
    abort.current?.abort();
    const id = crypto.randomUUID();
    setConversationId(id);
    setParams({}, { replace: true });
    setSession(null);
    setChosen([]);
    setLines([]);
    setCharts([]);
    setUndoable(0);
    setTarget(null);
    setError('');
    setHistoryOpen(false);
  };

  const next = async () => {
    if (chosen.length === 0 || busy) return;
    setError('');
    setBusy(true);
    try {
      const s = await bindDataEaseSession(conversationId, chosen);
      setSession(s);
      setParams({ c: conversationId }, { replace: true });
      const facts = await Promise.all(chosen.map(id => {
        const known = summaries[id];
        return typeof known === 'object' ? known : dataEaseDatasetSummary(id).catch(() => null);
      }));
      setLines([{ role: 'understood', datasets: facts.filter((x): x is DataEaseDatasetSummary => !!x) }]);
      loadHistory();
    } catch (e) {
      setError(String((e as Error).message));
    } finally {
      setBusy(false);
    }
  };

  const ask = async (words: string) => {
    if (!words || busy || !bound) return;
    const message = scoped(words, target?.title);
    setError('');
    setBusy(true);
    setInput('');
    setInstructionsOpen(false);
    setLines(prev => [...prev, { role: 'user', text: message }]);
    const controller = new AbortController();
    abort.current = controller;
    let saved = false;
    try {
      let answer = '';
      setLines(prev => [...prev, { role: 'assistant', text: '' }]);
      for await (const event of stream(DATAEASE_AGENT_ID, { message, sessionKey: conversationId, groupIds: [] }, controller.signal)) {
        if (event.type === 'token' && event.data) {
          answer += event.data;
          const text = answer;
          setLines(prev => { const n = [...prev]; const at = n.map(l => l.role).lastIndexOf('assistant'); if (at >= 0) n[at] = { role: 'assistant', text }; return n; });
        } else if (event.type === 'tool_call' && event.toolName) {
          const label = TOOL_NAMES[event.toolName] || event.toolName;
          setLines(prev => { const n = [...prev]; n.splice(n.length - 1, 0, { role: 'tool', text: label }); return n; });
        } else if (event.type === 'tool_result' && event.toolName === 'de_save_dashboard') {
          if (event.toolResult && !event.toolResult.startsWith('error')) {
            saved = true;
            dataEaseSession(conversationId).then(s => s && setSession(s)).catch(() => undefined);
            setFrameKey(k => k + 1);
          }
        } else if (event.type === 'error') {
          setLines(prev => [...prev, { role: 'error', text: event.error || event.message || '执行失败' }]);
        }
      }
    } catch (err) {
      if (!controller.signal.aborted) setLines(prev => [...prev, { role: 'error', text: String((err as Error).message) }]);
    } finally {
      setBusy(false);
      dataEaseSession(conversationId).then(s => s && setSession(s)).catch(() => undefined);
      if (saved) loadCharts(conversationId);
      loadHistory();
    }
  };

  const undo = async () => {
    if (busy || undoable === 0) return;
    setBusy(true);
    setError('');
    try {
      setSession(await undoDataEaseDashboard(conversationId));
      setLines(prev => [...prev, { role: 'note', text: '已撤销上一轮修改，仪表盘恢复到之前的版本。' }]);
      setFrameKey(k => k + 1);
      loadCharts(conversationId);
    } catch (e) {
      setError(String((e as Error).message));
    } finally {
      setBusy(false);
    }
  };

  const send = (e: FormEvent) => { e.preventDefault(); void ask(input.trim()); };

  if (status && (!status.enabled || !status.allowed)) {
    return (
      <div style={{ padding: 32, color: MUTED }}>
        {!status.enabled ? '未启用 DataEase 对接：请在服务端配置 dataagent.dataease.*。'
          : status.selfReport ? (status.reason || '请先登录自助报表，再从自助报表进入。')
            : 'DataEase 仪表盘演示仅对平台管理员开放。'}
      </div>
    );
  }

  const bubble = { background: 'var(--da-surface-muted, #f7f8fa)', padding: '10px 12px', borderRadius: '10px 10px 10px 2px', fontSize: 14 } as const;
  const hasDashboard = Boolean(session?.dashboardId);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%', minHeight: 0 }}>
      <header style={{ height: 48, flexShrink: 0, display: 'flex', alignItems: 'center', gap: 12, padding: '0 16px', borderBottom: `1px solid ${BORDER}`, position: 'relative' }}>
        <strong style={{ whiteSpace: 'nowrap' }}>数据集建仪表盘</strong>
        <span style={{ color: MUTED, fontSize: 13, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis', minWidth: 0 }}>
          选 DataEase 数据集，对话生成可在仪表盘配置中继续编辑的仪表盘
        </span>
        <div style={{ marginLeft: 'auto', display: 'flex', gap: 6 }}>
          {STEPS.map((s, i) => (
            <span key={s} style={{ whiteSpace: 'nowrap', padding: '2px 10px', borderRadius: 12, fontSize: 12, background: i <= step ? '#e8f3ff' : 'var(--da-surface-muted, #f2f3f5)', color: i <= step ? BLUE : MUTED }}>
              {'①②③④'[i]} {s}
            </span>
          ))}
        </div>
        <button type="button" className="btn btn-secondary" style={{ whiteSpace: 'nowrap' }} aria-expanded={historyOpen}
          onClick={() => { setHistoryOpen(v => !v); loadHistory(); }}>历史对话{history.length ? `（${history.length}）` : ''}</button>
        <button type="button" className="btn btn-secondary" style={{ whiteSpace: 'nowrap' }} onClick={newConversation} disabled={busy}>新对话</button>
        {historyOpen && (
          <div role="dialog" aria-label="历史对话" style={{ position: 'absolute', right: 16, top: 46, width: 360, maxHeight: 460, overflow: 'auto', background: '#fff', border: `1px solid ${BORDER}`, borderRadius: 8, boxShadow: '0 8px 24px rgba(0,0,0,.12)', padding: 10, zIndex: 20 }}>
            <div style={{ fontWeight: 600, marginBottom: 8 }}>历史对话</div>
            <ConversationList items={history} current={conversationId} onOpen={id => void open(id)} />
          </div>
        )}
      </header>
      <div style={{ display: 'flex', flex: 1, minHeight: 0 }}>
        <section style={{ width: 'clamp(320px, 32%, 440px)', flexShrink: 0, display: 'flex', flexDirection: 'column', borderRight: `1px solid ${BORDER}`, minHeight: 0 }}>
          <div style={{ flex: 1, overflow: 'auto', padding: 14, display: 'grid', gap: 10, alignContent: 'start' }}>
            {!bound && (
              <>
                <div style={bubble}>
                  你好，我会基于你有查看权限的数据集生成可在「仪表盘配置」里继续编辑的仪表盘。先在右侧选 1～{DATAEASE_MAX_DATASETS} 个数据集，再点“下一步”。
                </div>
                {history.length > 0 && (
                  <div>
                    <div style={{ fontSize: 12, color: MUTED, margin: '4px 0 6px' }}>最近的对话</div>
                    <ConversationList items={history.slice(0, 6)} onOpen={id => void open(id)} />
                  </div>
                )}
              </>
            )}
            {bound && <div style={{ fontSize: 12, color: MUTED }}>数据集：{bound.map(d => d.name).join('、')}</div>}
            {lines.map((line, i) => {
              if (line.role === 'understood') return (
                <div key={i} style={bubble}>
                  我看过了这 {bound?.length} 个数据集：
                  {line.datasets.map(d => (
                    <div key={d.id} style={{ background: '#fff', border: `1px solid ${BORDER}`, borderRadius: 8, padding: 10, marginTop: 8 }}>
                      <div style={{ fontWeight: 600, fontSize: 13, marginBottom: 4 }}>{d.name}</div>
                      <Tags items={d.dimensions} color={BLUE} bg="#e8f3ff" />
                      <Tags items={d.measures} color="#00a854" bg="#e8ffea" />
                      <div style={{ fontSize: 12, color: MUTED, marginTop: 4 }}>
                        {d.dateFields.length ? `日期字段：${d.dateFields.join('、')}` : '没有日期字段，不加日期筛选'}；
                        {d.dashboards ? `已有 ${d.dashboards} 个看板的口径可沿用` : '尚无看板使用，按数据集默认聚合'}
                      </div>
                    </div>
                  ))}
                  <div style={{ marginTop: 8 }}>一句话说想看什么，或点下面的建议直接开始。</div>
                </div>
              );
              if (line.role === 'tool') return <div key={i} style={{ fontSize: 12, color: MUTED }}>⚙ {line.text}</div>;
              if (line.role === 'note') return <div key={i} role="status" style={{ fontSize: 12, color: '#00a854' }}>✓ {line.text}</div>;
              if (line.role === 'error') return <div key={i} role="alert" style={{ color: 'var(--da-danger, #d4380d)', fontSize: 13 }}>{line.text}</div>;
              if (line.role === 'user') {
                const u = unscoped(line.text);
                return (
                  <div key={i} style={{ justifySelf: 'end', maxWidth: '90%', display: 'grid', justifyItems: 'end', gap: 2 }}>
                    {u.chart && <span style={{ fontSize: 11, color: MUTED }}>只改：{u.chart}</span>}
                    <div style={{ background: BLUE, color: '#fff', borderRadius: '10px 10px 2px 10px', padding: '8px 12px', whiteSpace: 'pre-wrap' }}>{u.text}</div>
                  </div>
                );
              }
              return <div key={i} style={bubble}>{line.text ? <Markdown>{line.text}</Markdown> : (busy ? '生成中…' : '')}</div>;
            })}
            {error && <div role="alert" style={{ color: 'var(--da-danger, #d4380d)', fontSize: 13 }}>{error}</div>}
            <div ref={bottom} />
          </div>

          {bound && !hasDashboard && starters.length > 0 && (
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', padding: '8px 14px 0' }}>
              {starters.map(c => <Chip key={c} label={c} disabled={busy} onClick={() => void ask(c)} />)}
            </div>
          )}
          {hasDashboard && (
            <div style={{ padding: '8px 14px 0', display: 'grid', gap: 6, position: 'relative' }}>
              <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap', fontSize: 12 }}>
                <span style={{ color: MUTED }}>修改范围</span>
                <select value={target?.id ?? ''} aria-label="修改范围" style={{ fontSize: 12, maxWidth: 200 }}
                  onChange={e => setTarget(charts.find(c => c.id === e.target.value) ?? null)}>
                  <option value="">整页</option>
                  {charts.map(c => <option key={c.id} value={c.id}>{c.title}</option>)}
                </select>
                <Chip label="指令中心 ▾" active={instructionsOpen} onClick={() => setInstructionsOpen(v => !v)} />
              </div>
              {instructionsOpen && (
                <div role="menu" aria-label="指令中心" style={{ border: `1px solid ${BORDER}`, borderRadius: 8, padding: 10, background: '#fff', display: 'grid', gap: 8 }}>
                  {INSTRUCTIONS.map(g => (
                    <div key={g.group} style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                      <span style={{ fontSize: 12, color: MUTED, width: 32 }}>{g.group}</span>
                      {g.items.map(item => (
                        <Chip key={item} label={item} disabled={busy || (CHART_ONLY.has(item) && !target)}
                          onClick={() => void ask(item)} />
                      ))}
                    </div>
                  ))}
                  <div style={{ fontSize: 12, color: MUTED }}>{target ? `图表类指令只作用于「${target.title}」。` : '先在“修改范围”里选一个图表，才能用图表类指令。'}</div>
                </div>
              )}
            </div>
          )}
          <form onSubmit={send} style={{ padding: '10px 14px 14px', display: 'flex', gap: 6 }}>
            <textarea value={input} onChange={e => setInput(e.target.value)} rows={3} style={{ flex: 1, resize: 'none' }} disabled={!bound}
              placeholder={!bound ? '先在右侧选择数据集' : target ? `说说「${target.title}」要怎么改` : '一句话说需求，如：帮我做个看板看平台使用情况'} aria-label="对话输入"
              onKeyDown={e => { if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); e.currentTarget.form?.requestSubmit(); } }} />
            <button type="submit" className="btn btn-primary" disabled={busy || !bound || !input.trim()}>{busy ? '生成中' : '发送'}</button>
          </form>
        </section>

        <section style={{ flex: 1, display: 'flex', flexDirection: 'column', minWidth: 0, background: 'var(--da-surface-muted, #f2f3f5)' }}>
          {!bound ? (
            <div style={{ flex: 1, overflow: 'auto', padding: 16 }}>
              <div style={{ maxWidth: 900, margin: '0 auto' }}>
                <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'space-between', alignItems: 'center', margin: '4px 0 10px', gap: 12 }}>
                  <strong>{status?.selfReport ? `选择有权限的数据集（${status.user || ''}）` : '选择 DataEase 中已建好的数据集'}</strong>
                  <input value={query} onChange={e => setQuery(e.target.value)} placeholder="搜索数据集" aria-label="搜索数据集" style={{ width: 240, maxWidth: '100%' }} />
                </div>
                <div role="group" aria-label="DataEase 数据集" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(200px, 1fr))', gap: 10 }}>
                  {visible.length === 0 && <div style={{ color: MUTED }}>{datasets.length ? '没有匹配的数据集' : '正在读取数据集…'}</div>}
                  {visible.map(d => {
                    const on = chosen.includes(d.id);
                    const full = !on && chosen.length >= DATAEASE_MAX_DATASETS;
                    const s = summaries[d.id];
                    return (
                      <button key={d.id} type="button" aria-pressed={on} disabled={full} onClick={() => toggle(d.id)}
                        style={{ textAlign: 'left', background: '#fff', border: `1px solid ${on ? BLUE : BORDER}`, boxShadow: on ? '0 0 0 2px #e8f3ff' : 'none', borderRadius: 8, padding: 10, cursor: full ? 'not-allowed' : 'pointer', opacity: full ? 0.5 : 1, font: 'inherit', color: 'inherit' }}>
                        <div style={{ fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={datasetLabel(d)}>{d.name}</div>
                        <small style={{ color: MUTED, display: 'block' }}>
                          {typeof s === 'object'
                            ? `维度 ${s.dimensions.length} · 指标 ${s.measures.length} · ${s.dashboards ? `被 ${s.dashboards} 个看板使用` : '尚无看板使用'}`
                            : s === 'loading' ? '正在读取字段…' : s === 'error' ? '字段读取失败' : (d.path || '点选后显示字段情况')}
                        </small>
                      </button>
                    );
                  })}
                </div>
                {datasets.length > visible.length && !query && <div style={{ fontSize: 12, color: MUTED, marginTop: 8 }}>共 {datasets.length} 个数据集，此处显示前 {visible.length} 个，可搜索查找。</div>}
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', margin: '12px 0' }}>
                  <span style={{ fontSize: 12, color: MUTED }}>已选 <b>{chosen.length}</b>/{DATAEASE_MAX_DATASETS} · 只读取字段定义和预览前 100 行，不做全量统计</span>
                  <button type="button" className="btn btn-primary" style={{ whiteSpace: 'nowrap' }} disabled={busy || chosen.length === 0} onClick={() => void next()}>下一步</button>
                </div>
              </div>
            </div>
          ) : viewUrl ? (
            <>
              <div style={{ padding: '8px 16px', display: 'flex', alignItems: 'center', gap: 10, background: 'var(--da-surface, #fff)', borderBottom: `1px solid ${BORDER}` }}>
                <strong style={{ flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{session?.dashboardName}</strong>
                <span style={{ fontSize: 12, color: '#00a854', background: '#e8ffea', padding: '1px 8px', borderRadius: 4, whiteSpace: 'nowrap' }}>已保存并发布 · {charts.length} 个图表</span>
                <button type="button" className="btn btn-secondary" disabled={busy || undoable === 0} title={undoable ? `可撤销 ${undoable} 步` : '本次打开后还没有可撤销的修改'} onClick={() => void undo()}>撤销上一步</button>
                <button type="button" className="btn btn-secondary" onClick={() => { setFrameKey(k => k + 1); loadCharts(conversationId); }}>刷新</button>
                {session?.editUrl && <a className="btn btn-primary" style={{ whiteSpace: 'nowrap' }} href={session.editUrl} target="_blank" rel="noreferrer">在仪表盘配置中打开 ↗</a>}
              </div>
              {crossOrigin && (
                <div style={{ fontSize: 12, color: '#d46b08', background: '#fff7e8', padding: '4px 16px' }}>
                  右侧使用本浏览器里自助报表的登录状态显示；如提示“登录过期”，请在本浏览器打开自助报表登录后点“刷新”。
                </div>
              )}
              <iframe key={frameKey} title="仪表盘查看" src={viewUrl} style={{ flex: 1, border: 0, width: '100%', background: '#fff' }} />
            </>
          ) : (
            <div style={{ flex: 1, display: 'grid', placeItems: 'center', color: MUTED, fontSize: 14, padding: 24, textAlign: 'center' }}>
              {busy ? '正在生成仪表盘…' : '说出需求后，生成的仪表盘会保存发布并显示在这里，可在仪表盘配置中继续编辑。'}
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
