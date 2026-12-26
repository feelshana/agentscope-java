import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { openAuthenticatedTab } from '../utils/openAuthenticatedTab';
import { DataEaseConversation, DataEaseStatus, dataEaseConversationName, dataEaseConversations, dataEaseStatus, dataEaseViewUrl } from '../api/dataease';
import { PageSketch } from '../components/dataease/ChartSketch';
import DataEaseDeleteDialog from '../components/dataease/DataEaseDeleteDialog';
import './DataEaseStudio.css';

function when(ms: number) {
  const d = new Date(ms);
  return Number.isNaN(d.getTime()) ? '' : d.toLocaleString('zh-CN', { year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

const STEPS = [
  { n: '1', t: '选择数据', d: '从有权限的自助报表数据集中选一个或多个' },
  { n: '2', t: '定大纲', d: '先看要画哪些图，用真实数据预览，点选或对话调整' },
  { n: '3', t: '生成并发布', d: '确认名称和目录后发布到自助报表，可继续修改' },
];

/** "数据集建仪表盘": the user's AI-built DataEase dashboards; building happens in the full-screen studio. */
export default function DataEaseDashboardsPage() {
  const navigate = useNavigate();
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [items, setItems] = useState<DataEaseConversation[] | null>(null);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [deleting, setDeleting] = useState<DataEaseConversation | null>(null);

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
    return (items ?? []).filter(c => !q || `${dataEaseConversationName(c)} ${c.datasets.map(d => d.name).join(' ')}`.toLowerCase().includes(q));
  }, [items, query]);
  const blocked = status && (!status.enabled || !status.allowed);
  const openStudio = (conversationId?: string) => {
    const path = conversationId ? `/dataease-studio?c=${encodeURIComponent(conversationId)}` : '/dataease-studio';
    if (!openAuthenticatedTab(path)) navigate(path);
  };

  return (
    <div className="des-lib">
      <header className="des-lib-head">
        <div>
          <h1>数据集建仪表盘</h1>
          <p>选自助报表的数据集，先定大纲、看预览，确认后再生成；仪表盘保存在自助报表里，可以继续用对话改，也能在自助报表中编辑。</p>
        </div>
        {!blocked && <button type="button" className="des-btn des-btn-primary des-btn-lg" onClick={() => openStudio()}>＋ 新建仪表盘</button>}
      </header>
      {blocked ? (
        <div className="des-lib-empty"><p>{!status!.enabled ? '未启用 DataEase 对接：请在服务端配置 dataagent.dataease.*。'
          : status!.selfReport ? (status!.reason || '请先登录自助报表，再从自助报表进入。') : '数据集建仪表盘目前仅对平台管理员开放。'}</p></div>
      ) : items === null ? (
        <div className="des-lib-grid">{Array.from({ length: 6 }, (_, i) => <div key={i} className="des-lib-card is-ghost" />)}</div>
      ) : items.length === 0 ? (
        <div className="des-lib-empty">
          <div className="des-lib-steps">
            {STEPS.map(s => <div key={s.n} className="des-lib-step"><i>{s.n}</i><b>{s.t}</b><span>{s.d}</span></div>)}
          </div>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" onClick={() => openStudio()}>开始搭建第一个仪表盘</button>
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
                <div className="des-lib-thumb" onClick={() => openStudio(c.conversationId)}><PageSketch types={c.types} theme={c.theme} /></div>
                <div className="des-lib-body">
                  <b title={dataEaseConversationName(c)}>{!c.dashboardId && <em className="des-lib-draft">草稿</em>}{dataEaseConversationName(c)}</b>
                  <span className="des-lib-meta">{c.datasets.map(d => d.name).join('、')}</span>
                  <span className="des-lib-meta">{c.directoryName ? `${c.directoryName} · ` : ''}{when(c.updatedAt)}</span>
                </div>
                <div className="des-lib-actions">
                  <button type="button" className="des-btn des-btn-sm" onClick={() => openStudio(c.conversationId)}>继续搭建</button>
                  {c.dashboardId && status?.editorRoot && <a className="des-btn des-btn-sm des-btn-ghost" href={dataEaseViewUrl(status.editorRoot, c.dashboardId)} target="_blank" rel="noreferrer">查看页 ↗</a>}
                  <button type="button" className="des-btn des-btn-sm des-btn-ghost des-btn-danger" aria-label={`删除${dataEaseConversationName(c)}`} onClick={() => setDeleting(c)}>删除</button>
                </div>
              </article>
            ))}
          </div>
        </>
      )}
      {deleting && <DataEaseDeleteDialog conversation={deleting} onClose={() => setDeleting(null)} onDeleted={() => {
        const id = deleting.conversationId;
        setItems(list => (list ?? []).filter(c => c.conversationId !== id));
        setDeleting(null);
      }} />}
    </div>
  );
}
