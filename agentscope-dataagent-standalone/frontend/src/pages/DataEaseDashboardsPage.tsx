import { useEffect, useMemo, useState } from 'react';
import { useHref } from 'react-router-dom';
import { DataEaseConversation, DataEaseStatus, dataEaseConversations, dataEaseStatus, dataEaseViewUrl } from '../api/dataease';
import './DataEaseStudio.css';

function when(ms: number) {
  const d = new Date(ms);
  return Number.isNaN(d.getTime()) ? '' : d.toLocaleString('zh-CN', { year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

const STEPS = [
  { n: '1', t: '选择数据', d: '从有权限的自助报表数据集中选 1～3 个' },
  { n: '2', t: 'AI 读懂数据', d: '识别维度、指标、日期，沿用已有看板口径' },
  { n: '3', t: '生成可编辑的仪表盘', d: '保存发布到自助报表，可继续对话或手动调整' },
];

/** "数据集建仪表盘": the user's AI-built DataEase dashboards; building happens in the full-screen studio. */
export default function DataEaseDashboardsPage() {
  const studio = useHref('/dataease-studio');
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [items, setItems] = useState<DataEaseConversation[] | null>(null);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    dataEaseStatus(controller.signal).then(s => {
      setStatus(s);
      if (s.enabled && s.allowed) return dataEaseConversations(controller.signal).then(setItems);
      setItems([]);
    }).catch(e => { if (!controller.signal.aborted) { setError(String((e as Error).message)); setItems([]); } });
    return () => controller.abort();
  }, []);

  const shown = useMemo(() => {
    const q = query.trim().toLowerCase();
    return (items ?? []).filter(c => !q || `${c.dashboardName ?? ''} ${c.datasets.map(d => d.name).join(' ')}`.toLowerCase().includes(q));
  }, [items, query]);
  const blocked = status && (!status.enabled || !status.allowed);
  const open = (c?: string) => `${studio}${c ? `?c=${encodeURIComponent(c)}` : ''}`;

  return (
    <div className="des-lib">
      <header className="des-lib-head">
        <div>
          <h1>数据集建仪表盘</h1>
          <p>选自助报表的数据集，用对话让 AI 搭建仪表盘；生成的仪表盘保存在自助报表里，可以继续对话调整或手动编辑。</p>
        </div>
        {!blocked && <a className="des-btn des-btn-primary des-btn-lg" href={open()} target="_blank" rel="noreferrer">＋ 新建仪表盘</a>}
      </header>
      {blocked ? (
        <div className="des-lib-empty"><p>{!status!.enabled ? '未启用 DataEase 对接：请在服务端配置 dataagent.dataease.*。'
          : status!.selfReport ? (status!.reason || '请先登录自助报表，再从自助报表进入。') : '数据集建仪表盘目前仅对平台管理员开放。'}</p></div>
      ) : items === null ? (
        <div className="des-lib-grid">{Array.from({ length: 6 }, (_, i) => <div key={i} className="des-ds is-ghost" style={{ minHeight: 150 }} />)}</div>
      ) : items.length === 0 ? (
        <div className="des-lib-empty">
          <div className="des-lib-steps">
            {STEPS.map(s => <div key={s.n} className="des-lib-step"><i>{s.n}</i><b>{s.t}</b><span>{s.d}</span></div>)}
          </div>
          <a className="des-btn des-btn-primary des-btn-lg" href={open()} target="_blank" rel="noreferrer">开始搭建第一个仪表盘</a>
          {error && <p className="des-error-inline">{error}</p>}
        </div>
      ) : (
        <>
          <div className="des-lib-tools">
            <span>共 {items.length} 个</span>
            <input value={query} onChange={e => setQuery(e.target.value)} placeholder="搜索仪表盘或数据集" aria-label="搜索" />
          </div>
          <div className="des-lib-grid">
            {shown.map(c => (
              <article key={c.conversationId} className="des-lib-card">
                <div className="des-lib-thumb" aria-hidden="true"><i /><i /><i /><i /></div>
                <div className="des-lib-body">
                  <b title={c.dashboardName ?? ''}>{c.dashboardName || '尚未生成仪表盘'}</b>
                  <span className="des-lib-meta">{c.datasets.map(d => d.name).join('、')}</span>
                  <span className="des-lib-meta">{c.directoryName ? `${c.directoryName} · ` : ''}{when(c.updatedAt)}</span>
                </div>
                <div className="des-lib-actions">
                  <a className="des-btn des-btn-sm" href={open(c.conversationId)} target="_blank" rel="noreferrer">继续搭建</a>
                  {c.dashboardId && status?.editorRoot && <a className="des-btn des-btn-sm des-btn-ghost" href={dataEaseViewUrl(status.editorRoot, c.dashboardId)} target="_blank" rel="noreferrer">查看页 ↗</a>}
                  {c.editUrl && <a className="des-btn des-btn-sm des-btn-ghost" href={c.editUrl} target="_blank" rel="noreferrer">编辑 ↗</a>}
                </div>
              </article>
            ))}
          </div>
        </>
      )}
    </div>
  );
}
