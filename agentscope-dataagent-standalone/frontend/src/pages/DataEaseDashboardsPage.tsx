import { FormEvent, useEffect, useMemo, useRef, useState } from 'react';
import Markdown from '../components/Markdown';
import { stream } from '../api/chat';
import {
  DATAEASE_AGENT_ID, DATAEASE_MAX_DATASETS, DataEaseDataset, DataEaseSession, DataEaseStatus,
  bindDataEaseSession, dataEaseDatasets, dataEaseSession, dataEaseStatus,
} from '../api/dataease';

interface Line { role: 'user' | 'assistant' | 'tool' | 'error'; text: string }

const TOOL_NAMES: Record<string, string> = {
  de_dataset_fields: '读取数据集字段',
  de_current_dashboard: '读取当前仪表盘',
  de_save_dashboard: '保存到 DataEase',
};

/** Demo: chat on an existing DataEase dataset to build a native, editable DataEase dashboard. */
export default function DataEaseDashboardsPage() {
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [datasets, setDatasets] = useState<DataEaseDataset[]>([]);
  const [chosen, setChosen] = useState<string[]>([]);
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
  const visible = useMemo(() => {
    const q = query.trim().toLowerCase();
    const label = (d: DataEaseDataset) => (d.path ? `${d.path} / ${d.name}` : d.name);
    const list = q ? datasets.filter(d => label(d).toLowerCase().includes(q)) : datasets;
    // Chosen ones stay on top so they can be unticked while searching.
    return [...datasets.filter(d => chosen.includes(d.id)), ...list.filter(d => !chosen.includes(d.id))].slice(0, 200);
  }, [datasets, query, chosen]);
  const toggle = (id: string) => setChosen(prev => prev.includes(id)
    ? prev.filter(x => x !== id)
    : prev.length >= DATAEASE_MAX_DATASETS ? prev : [...prev, id]);

  const newConversation = () => {
    abort.current?.abort();
    setConversationId(crypto.randomUUID());
    setSession(null);
    setChosen([]);
    setLines([]);
    setError('');
  };

  const send = async (e: FormEvent) => {
    e.preventDefault();
    const message = input.trim();
    if (!message || busy) return;
    if (!bound && chosen.length === 0) { setError('请先选择至少一个数据集'); return; }
    setError('');
    setBusy(true);
    setInput('');
    setLines(prev => [...prev, { role: 'user', text: message }]);
    const controller = new AbortController();
    abort.current = controller;
    try {
      if (!bound) setSession(await bindDataEaseSession(conversationId, chosen));
      let answer = '';
      setLines(prev => [...prev, { role: 'assistant', text: '' }]);
      for await (const event of stream(DATAEASE_AGENT_ID, { message, sessionKey: conversationId, groupIds: [] }, controller.signal)) {
        if (event.type === 'token' && event.data) {
          answer += event.data;
          const text = answer;
          setLines(prev => { const next = [...prev]; const at = next.map(l => l.role).lastIndexOf('assistant'); if (at >= 0) next[at] = { role: 'assistant', text }; return next; });
        } else if (event.type === 'tool_call' && event.toolName) {
          const label = TOOL_NAMES[event.toolName] || event.toolName;
          setLines(prev => { const next = [...prev]; next.splice(next.length - 1, 0, { role: 'tool', text: label }); return next; });
        } else if (event.type === 'tool_result' && event.toolName === 'de_save_dashboard') {
          if (event.toolResult && !event.toolResult.startsWith('error')) setFrameKey(k => k + 1);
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

  if (status && (!status.enabled || !status.allowed)) {
    return (
      <div style={{ padding: 32, color: 'var(--da-text-secondary)' }}>
        {!status.enabled ? '未启用 DataEase 对接：请在服务端配置 dataagent.dataease.*。'
          : status.selfReport ? (status.reason || '请先登录自助报表，再从自助报表进入。')
            : 'DataEase 仪表盘演示仅对平台管理员开放。'}
      </div>
    );
  }

  return (
    <div style={{ display: 'flex', height: '100%', minHeight: 0 }}>
      <section style={{ width: 440, flexShrink: 0, display: 'flex', flexDirection: 'column', borderRight: '1px solid var(--da-border)', minHeight: 0 }}>
        <header style={{ padding: '14px 16px', borderBottom: '1px solid var(--da-border)', display: 'grid', gap: 8 }}>
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
            <strong>{status?.selfReport ? 'AI 创建仪表盘' : 'DataEase 仪表盘助手（演示）'}</strong>
            <button type="button" className="btn btn-secondary" onClick={newConversation} disabled={busy}>新对话</button>
          </div>
          {bound ? (
            <div style={{ fontSize: 13, color: 'var(--da-text-secondary)' }}>数据集：{bound.map(d => d.name).join('、')}</div>
          ) : (
            <div style={{ display: 'grid', gap: 6, fontSize: 13 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                <span>{status?.selfReport ? `选择有权限的数据集（${status.user || ''}）` : '选择 DataEase 中已建好的数据集'}</span>
                <span style={{ color: 'var(--da-text-secondary)' }}>已选 {chosen.length}/{DATAEASE_MAX_DATASETS}</span>
              </div>
              <input value={query} onChange={e => setQuery(e.target.value)} placeholder="搜索数据集" aria-label="搜索数据集" />
              <div role="group" aria-label="DataEase 数据集" style={{ maxHeight: 180, overflow: 'auto', border: '1px solid var(--da-border)', borderRadius: 6, padding: '4px 8px' }}>
                {visible.length === 0 && <div style={{ color: 'var(--da-text-secondary)', padding: 4 }}>没有匹配的数据集</div>}
                {visible.map(d => {
                  const on = chosen.includes(d.id);
                  const full = !on && chosen.length >= DATAEASE_MAX_DATASETS;
                  return (
                    <label key={d.id} style={{ display: 'flex', gap: 6, alignItems: 'center', padding: '2px 0', opacity: full ? 0.5 : 1 }}>
                      <input type="checkbox" checked={on} disabled={full} onChange={() => toggle(d.id)} />
                      <span>{d.path ? `${d.path} / ${d.name}` : d.name}</span>
                    </label>
                  );
                })}
              </div>
              {chosen.length > 1 && <div style={{ color: 'var(--da-text-secondary)' }}>多个数据集会按“核心指标 → 各数据集 → 明细”分区展示，日期筛选按各自的日期字段关联。</div>}
            </div>
          )}
          {error && <div role="alert" style={{ color: 'var(--da-danger, #d4380d)', fontSize: 13 }}>{error}</div>}
        </header>
        <div style={{ flex: 1, overflow: 'auto', padding: 16, display: 'grid', gap: 10, alignContent: 'start' }}>
          {lines.length === 0 && (
            <div style={{ color: 'var(--da-text-secondary)', fontSize: 13, lineHeight: 1.7 }}>
              例：“帮我做个看板看平台使用情况”，或“顶部放活跃人数、点击次数，下面看每天的趋势和各模块排行，默认看近 30 天”。
            </div>
          )}
          {lines.map((line, i) => line.role === 'tool' ? (
            <div key={i} style={{ fontSize: 12, color: 'var(--da-text-secondary)' }}>⚙ {line.text}</div>
          ) : line.role === 'user' ? (
            <div key={i} style={{ justifySelf: 'end', background: 'var(--da-surface-muted, #f2f3f5)', borderRadius: 8, padding: '8px 12px', maxWidth: '90%', whiteSpace: 'pre-wrap' }}>{line.text}</div>
          ) : line.role === 'error' ? (
            <div key={i} role="alert" style={{ color: 'var(--da-danger, #d4380d)', fontSize: 13 }}>{line.text}</div>
          ) : (
            <div key={i} style={{ fontSize: 14 }}>{line.text ? <Markdown>{line.text}</Markdown> : (busy ? '思考中…' : '')}</div>
          ))}
          <div ref={bottom} />
        </div>
        <form onSubmit={send} style={{ padding: 12, borderTop: '1px solid var(--da-border)', display: 'flex', gap: 8 }}>
          <textarea value={input} onChange={e => setInput(e.target.value)} rows={3} style={{ flex: 1, resize: 'none' }}
            placeholder="描述想要的仪表盘，或要修改的地方" aria-label="对话输入"
            onKeyDown={e => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); e.currentTarget.form?.requestSubmit(); } }} />
          <button type="submit" className="btn btn-primary" disabled={busy || !input.trim()}>{busy ? '生成中' : '发送'}</button>
        </form>
      </section>
      <section style={{ flex: 1, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <header style={{ padding: '14px 16px', borderBottom: '1px solid var(--da-border)', display: 'flex', alignItems: 'center', gap: 12 }}>
          <strong style={{ flex: 1 }}>{session?.dashboardName || '尚未生成仪表盘'}</strong>
          {session?.editUrl && <>
            <button type="button" className="btn btn-secondary" onClick={() => setFrameKey(k => k + 1)}>刷新</button>
            <a className="btn btn-primary" href={session.editUrl} target="_blank" rel="noreferrer">在 DataEase 中编辑 ↗</a>
          </>}
        </header>
        {session?.editUrl ? (
          <iframe key={frameKey} title="DataEase 仪表盘" src={session.editUrl} style={{ flex: 1, border: 0, width: '100%' }} />
        ) : (
          <div style={{ flex: 1, display: 'grid', placeItems: 'center', color: 'var(--da-text-secondary)', fontSize: 14, padding: 24, textAlign: 'center' }}>
            生成后在这里打开仪表盘编辑页（需在同一浏览器登录）。<br />生成的仪表盘可在仪表盘配置中继续编辑。
          </div>
        )}
      </section>
    </div>
  );
}
