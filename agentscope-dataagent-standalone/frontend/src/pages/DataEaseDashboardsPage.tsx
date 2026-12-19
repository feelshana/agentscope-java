import { FormEvent, useEffect, useMemo, useRef, useState } from 'react';
import Markdown from '../components/Markdown';
import { stream } from '../api/chat';
import {
  DATAEASE_AGENT_ID, DATAEASE_MAX_DATASETS, DataEaseDataset, DataEaseDatasetSummary, DataEaseSession, DataEaseStatus,
  bindDataEaseSession, dataEaseDatasetSummary, dataEaseDatasets, dataEaseSession, dataEaseStatus, dataEaseViewUrl,
} from '../api/dataease';

type Line =
  | { role: 'user' | 'assistant' | 'tool' | 'error'; text: string }
  | { role: 'understood'; datasets: DataEaseDatasetSummary[] };

const TOOL_NAMES: Record<string, string> = {
  de_dataset_fields: '读取数据集字段',
  de_current_dashboard: '读取当前仪表盘',
  de_save_dashboard: '保存仪表盘',
};

const START_CHIPS = ['直接生成一版看板', '重点看每天的变化趋势', '看各类别的排行对比'];
const EDIT_CHIPS = ['趋势改成按月看', '排行只看前 5', '默认看上个月', '加一个明细表', '换个思路重新生成'];
const STEPS = ['选数据', '理解数据', '生成并发布', '对话修改'];
const BLUE = '#1664ff';
const MUTED = 'var(--da-text-secondary)';

function datasetLabel(d: DataEaseDataset) { return d.path ? `${d.path} / ${d.name}` : d.name; }

function Tags({ items, color, bg, limit = 10 }: { items: string[]; color: string; bg: string; limit?: number }) {
  return <>
    {items.slice(0, limit).map(x => (
      <span key={x} style={{ display: 'inline-block', fontSize: 12, padding: '0 6px', borderRadius: 4, margin: '2px 4px 2px 0', color, background: bg }}>{x}</span>
    ))}
    {items.length > limit && <span style={{ fontSize: 12, color: MUTED }}>等 {items.length} 个</span>}
  </>;
}

/** Chat on DataEase datasets to build a native dashboard that stays editable in DataEase. */
export default function DataEaseDashboardsPage() {
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [datasets, setDatasets] = useState<DataEaseDataset[]>([]);
  const [chosen, setChosen] = useState<string[]>([]);
  const [summaries, setSummaries] = useState<Record<string, DataEaseDatasetSummary | 'loading' | 'error'>>({});
  const [query, setQuery] = useState('');
  const [conversationId, setConversationId] = useState(() => crypto.randomUUID());
  const [session, setSession] = useState<DataEaseSession | null>(null);
  const [lines, setLines] = useState<Line[]>([]);
  const [input, setInput] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [frameKey, setFrameKey] = useState(0);
  const abort = useRef<AbortController | null>(null);
  const bottom = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    dataEaseStatus(controller.signal).then(s => {
      setStatus(s);
      if (s.enabled && s.allowed) return dataEaseDatasets(controller.signal).then(setDatasets);
    }).catch(e => { if (!controller.signal.aborted) setError(String((e as Error).message)); });
    return () => controller.abort();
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
    setConversationId(crypto.randomUUID());
    setSession(null);
    setChosen([]);
    setLines([]);
    setError('');
  };

  const next = async () => {
    if (chosen.length === 0 || busy) return;
    setError('');
    setBusy(true);
    try {
      const s = await bindDataEaseSession(conversationId, chosen);
      setSession(s);
      const understood = chosen.map(id => summaries[id]).filter((x): x is DataEaseDatasetSummary => typeof x === 'object');
      setLines([{ role: 'understood', datasets: understood }]);
    } catch (e) {
      setError(String((e as Error).message));
    } finally {
      setBusy(false);
    }
  };

  const ask = async (message: string) => {
    if (!message || busy || !bound) return;
    setError('');
    setBusy(true);
    setInput('');
    setLines(prev => [...prev, { role: 'user', text: message }]);
    const controller = new AbortController();
    abort.current = controller;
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

  const chips = !bound ? [] : session?.dashboardId ? EDIT_CHIPS : START_CHIPS;
  const bubble = { background: 'var(--da-surface-muted, #f7f8fa)', padding: '10px 12px', borderRadius: '10px 10px 10px 2px', fontSize: 14 } as const;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%', minHeight: 0 }}>
      <header style={{ height: 48, flexShrink: 0, display: 'flex', alignItems: 'center', gap: 12, padding: '0 16px', borderBottom: '1px solid var(--da-border)' }}>
        <strong style={{ whiteSpace: 'nowrap' }}>{status?.selfReport ? 'AI 创建仪表盘' : 'DataEase 仪表盘助手'}</strong>
        <span style={{ color: MUTED, fontSize: 13, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis', minWidth: 0 }}>仪表盘配置 / AI 创建仪表盘</span>
        <div style={{ marginLeft: 'auto', display: 'flex', gap: 6 }}>
          {STEPS.map((s, i) => (
            <span key={s} style={{ whiteSpace: 'nowrap', padding: '2px 10px', borderRadius: 12, fontSize: 12, background: i <= step ? '#e8f3ff' : 'var(--da-surface-muted, #f2f3f5)', color: i <= step ? BLUE : MUTED }}>
              {'①②③④'[i]} {s}
            </span>
          ))}
        </div>
        <button type="button" className="btn btn-secondary" style={{ whiteSpace: 'nowrap' }} onClick={newConversation} disabled={busy}>新对话</button>
      </header>
      <div style={{ display: 'flex', flex: 1, minHeight: 0 }}>
        <section style={{ width: 'clamp(320px, 32%, 420px)', flexShrink: 0, display: 'flex', flexDirection: 'column', borderRight: '1px solid var(--da-border)', minHeight: 0 }}>
          <div style={{ flex: 1, overflow: 'auto', padding: 14, display: 'grid', gap: 10, alignContent: 'start' }}>
            {!bound && (
              <div style={bubble}>
                你好，我会基于你有查看权限的数据集生成可在「仪表盘配置」里继续编辑的仪表盘。先在右侧选 1～{DATAEASE_MAX_DATASETS} 个数据集，再点“下一步”。
              </div>
            )}
            {bound && <div style={{ fontSize: 12, color: MUTED }}>数据集：{bound.map(d => d.name).join('、')}</div>}
            {lines.map((line, i) => line.role === 'understood' ? (
              <div key={i} style={bubble}>
                我看过了这 {bound?.length} 个数据集：
                {line.datasets.map(d => (
                  <div key={d.id} style={{ background: '#fff', border: '1px solid var(--da-border)', borderRadius: 8, padding: 10, marginTop: 8 }}>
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
            ) : line.role === 'tool' ? (
              <div key={i} style={{ fontSize: 12, color: MUTED }}>⚙ {line.text}</div>
            ) : line.role === 'user' ? (
              <div key={i} style={{ justifySelf: 'end', background: BLUE, color: '#fff', borderRadius: '10px 10px 2px 10px', padding: '8px 12px', maxWidth: '90%', whiteSpace: 'pre-wrap' }}>{line.text}</div>
            ) : line.role === 'error' ? (
              <div key={i} role="alert" style={{ color: 'var(--da-danger, #d4380d)', fontSize: 13 }}>{line.text}</div>
            ) : (
              <div key={i} style={bubble}>{line.text ? <Markdown>{line.text}</Markdown> : (busy ? '生成中…' : '')}</div>
            ))}
            {error && <div role="alert" style={{ color: 'var(--da-danger, #d4380d)', fontSize: 13 }}>{error}</div>}
            <div ref={bottom} />
          </div>
          {chips.length > 0 && (
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', padding: '8px 14px 0' }}>
              {chips.map(c => (
                <button key={c} type="button" disabled={busy} onClick={() => void ask(c)}
                  style={{ fontSize: 12, border: '1px solid var(--da-border)', borderRadius: 12, padding: '1px 10px', background: '#fff', cursor: busy ? 'default' : 'pointer' }}>{c}</button>
              ))}
            </div>
          )}
          <form onSubmit={send} style={{ padding: '10px 14px 14px', display: 'flex', gap: 6 }}>
            <textarea value={input} onChange={e => setInput(e.target.value)} rows={3} style={{ flex: 1, resize: 'none' }} disabled={!bound}
              placeholder={bound ? '一句话说需求，如：帮我做个看板看平台使用情况' : '先在右侧选择数据集'} aria-label="对话输入"
              onKeyDown={e => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); e.currentTarget.form?.requestSubmit(); } }} />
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
                        style={{ textAlign: 'left', background: '#fff', border: `1px solid ${on ? BLUE : 'var(--da-border)'}`, boxShadow: on ? '0 0 0 2px #e8f3ff' : 'none', borderRadius: 8, padding: 10, cursor: full ? 'not-allowed' : 'pointer', opacity: full ? 0.5 : 1, font: 'inherit', color: 'inherit' }}>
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
                  <button type="button" className="btn btn-primary" disabled={busy || chosen.length === 0} style={{ whiteSpace: 'nowrap' }} onClick={() => void next()}>下一步</button>
                </div>
              </div>
            </div>
          ) : viewUrl ? (
            <>
              <div style={{ padding: '8px 16px', display: 'flex', alignItems: 'center', gap: 10, background: 'var(--da-surface, #fff)', borderBottom: '1px solid var(--da-border)' }}>
                <strong style={{ flex: 1 }}>{session?.dashboardName}</strong>
                <span style={{ fontSize: 12, color: '#00a854', background: '#e8ffea', padding: '1px 8px', borderRadius: 4 }}>已保存并发布</span>
                <button type="button" className="btn btn-secondary" onClick={() => setFrameKey(k => k + 1)}>刷新</button>
                {session?.editUrl && <a className="btn btn-primary" href={session.editUrl} target="_blank" rel="noreferrer">在仪表盘配置中打开 ↗</a>}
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
