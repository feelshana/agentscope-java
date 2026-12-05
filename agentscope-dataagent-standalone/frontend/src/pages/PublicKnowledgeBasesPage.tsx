import React, { Fragment, useEffect, useState } from 'react';
import { KnowledgeBreadcrumb } from '../components/KnowledgeWorkspace';
import Icon from '../components/Icon';
import { knowledgeRequest } from '../api/knowledgeWorkspace';
import '../admin-help.css';
import './PublicKnowledgeBasesPage.css';

interface Item {
  id: string;
  name: string;
  publishedVersion: number;
  publicQuery: boolean;
  example: boolean;
  pinned: boolean;
}
interface Page { items: Item[]; total: number; page: number }
const UPDATE_PATHS = { publicQuery: '', example: '/example', pinned: '/pin' } as const;

export default function PublicKnowledgeBasesPage() {
  const [data, setData] = useState<Page | null>(null);
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(0);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [confirming, setConfirming] = useState<Item | null>(null);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    const abort = new AbortController();
    setData(null);
    const timer = setTimeout(() => {
      void knowledgeRequest<Page>(`/api/admin/public-knowledge-bases?${new URLSearchParams({ search, page: String(page) })}`, { signal: abort.signal })
        .then(value => { if (!abort.signal.aborted) { setData(value); setError(''); } })
        .catch(e => { if (!abort.signal.aborted) setError(e instanceof Error ? e.message : String(e)); });
    }, 180);
    return () => { clearTimeout(timer); abort.abort(); };
  }, [search, page, revision]);

  async function applyChange(item: Item, field: keyof typeof UPDATE_PATHS) {
    setBusy(true); setError(''); setNotice('');
    try {
      await knowledgeRequest<void>(`/api/admin/public-knowledge-bases/${encodeURIComponent(item.id)}${UPDATE_PATHS[field]}`, {
        method: 'PUT',
        body: JSON.stringify({ [field]: !item[field] }),
      });
      setConfirming(null);
      if (field === 'publicQuery') {
        setNotice(item.publicQuery ? `已取消「${item.name}」的全员使用权限。` : `已将「${item.name}」设为全员可使用。`);
      } else if (field === 'example') {
        setNotice(item.example ? `已取消「${item.name}」的示例标记。` : `已将「${item.name}」标为示例库。`);
      } else {
        setNotice(item.pinned ? `已取消「${item.name}」的置顶。` : `已置顶「${item.name}」，有问数权限的用户新建对话时会优先选中它。`);
      }
      setRevision(n => n + 1);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  }

  const total = data?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / 20));
  const loading = !data && !error;

  return <div className="kw-page am-page pkb-page">
    <KnowledgeBreadcrumb items={[{ label: '更多', to: '/more' }, { label: '公共分析主题' }]} />
    <div className="kw-scroll"><div className="am-content">
      <header className="am-page-head">
        <div>
          <h1>公共分析主题</h1>
          <p>设置全体已登录用户（包括未来新增用户）默认可使用的分析主题。</p>
          <p>示例库默认从管理员的问数选库和分析主题列表隐藏。可置顶一个已发布、可用的非示例库。有问数权限的用户新建对话时优先选中它，管理员的问数下拉将它排在首位。</p>
        </div>
      </header>
      {error && <p className="am-error" role="alert">{error} <button type="button" className="am-text" onClick={() => setRevision(n => n + 1)}>重试</button></p>}
      {notice && <p className="am-notice" role="status">{notice}</p>}
      <section className="am-card am-list-card" aria-label="公共分析主题列表" aria-busy={loading}>
        <div className="am-list-toolbar">
          <label className="am-search">
            <Icon name="search" size="sm" />
            <input
              type="search"
              aria-label="搜索分析主题"
              placeholder="搜索分析主题名称"
              disabled={busy}
              value={search}
              onChange={e => { setSearch(e.target.value); setPage(0); setConfirming(null); setError(''); }}
            />
          </label>
          <span className="am-count">{data ? `共 ${total} 个分析主题` : '—'}</span>
          <button
            type="button"
            className="am-close"
            disabled={loading || busy}
            aria-label="刷新分析主题列表"
            title="刷新分析主题列表"
            onClick={() => setRevision(n => n + 1)}
          >
            <Icon name="refresh" size="sm" />
          </button>
        </div>
        <div className="am-table-scroll">
          <table className="am-table pkb-table">
            <thead>
              <tr>
                <th>分析主题</th>
                <th>已发布版本</th>
                <th>开放范围</th>
                <th>问数展示</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {data?.items.map(item => {
                const isConfirming = confirming?.id === item.id;
                return <Fragment key={item.id}>
                  <tr className={isConfirming ? 'open' : undefined}>
                    <td>
                      <div className="pkb-name">
                        <span className="pkb-icon"><Icon name="book" size="sm" /></span>
                        <strong title={item.name}>{item.name}</strong>
                      </div>
                    </td>
                    <td>
                      {item.publishedVersion > 0
                        ? <span className="pkb-pill is-version">v{item.publishedVersion}</span>
                        : <span className="pkb-pill is-muted">未发布</span>}
                    </td>
                    <td>
                      <span className={`pkb-pill${item.publicQuery ? ' is-public' : ''}`}>
                        {item.publicQuery ? '全员可使用' : '按成员授权'}
                      </span>
                    </td>
                    <td>
                      <span className={`pkb-pill${item.pinned ? ' is-version' : ''}`}>
                        {item.example ? '示例库' : item.pinned ? '已置顶' : '按更新时间'}
                      </span>
                    </td>
                    <td><div className="pkb-actions">
                      <button
                        type="button"
                        className="am-btn small"
                        disabled={busy || (!item.publicQuery && !item.publishedVersion)}
                        title={!item.publicQuery && !item.publishedVersion ? '需先发布分析主题后再开放全员使用' : undefined}
                        onClick={() => { setError(''); setNotice(''); setConfirming(isConfirming ? null : item); }}
                      >
                        {item.publicQuery ? '取消全员使用' : '设为全员使用'}
                      </button>
                      <button type="button" className="am-btn small" disabled={busy}
                        title={item.pinned ? '标为示例库会取消置顶' : undefined}
                        onClick={() => void applyChange(item, 'example')}>
                        {item.example ? '取消示例标记' : '标为示例库'}
                      </button>
                      <button type="button" className="am-btn small"
                        disabled={busy || (!item.pinned && (item.example || !item.publishedVersion))}
                        onClick={() => void applyChange(item, 'pinned')}>
                        {item.pinned ? '取消置顶' : '置顶到问数'}
                      </button>
                    </div></td>
                  </tr>
                  {isConfirming && <tr className="am-confirm-row">
                    <td colSpan={5}>
                      <div className={`am-inline-confirm${item.publicQuery ? '' : ' pkb-inline-confirm'}`}>
                        <span className={item.publicQuery ? 'am-danger-icon' : 'pkb-confirm-icon'}>
                          <Icon name="book" size="sm" />
                        </span>
                        <div>
                          <strong>{item.publicQuery ? `取消「${item.name}」的全员使用？` : `启用「${item.name}」的全员使用？`}</strong>
                          <p>{item.publicQuery ? '取消后仍保留单独授予的成员权限，历史对话不受影响。' : '启用后全体已登录用户可基于此库问数与只读浏览，不开放管理权限。'}</p>
                        </div>
                        <div className="am-confirm-actions">
                          <button type="button" className="am-btn small" disabled={busy} onClick={() => setConfirming(null)}>取消</button>
                          <button
                            type="button"
                            className={`am-btn small ${item.publicQuery ? 'danger' : 'primary'}`}
                            disabled={busy}
                            onClick={() => void applyChange(item, 'publicQuery')}
                          >
                            {busy ? '处理中…' : item.publicQuery ? '确认取消' : '确认启用'}
                          </button>
                        </div>
                      </div>
                    </td>
                  </tr>}
                </Fragment>;
              })}
            </tbody>
          </table>
        </div>
        {loading && <div className="am-feedback" role="status">正在加载分析主题…</div>}
        {data && !data.items.length && <div className="am-feedback" role="status">{search.trim() ? '没有匹配的分析主题，试试其他关键词。' : '暂无可配置的分析主题。'}</div>}
        <footer className="am-list-foot pkb-foot">
          <span className="pkb-foot-note">
            <Icon name="info" size="sm" />
            <span>仅开放使用与只读浏览，不开放管理。请使用脱敏或合成样例；私人会话与分析文件仍归本人。</span>
          </span>
          {(pages > 1 || page > 0) && <div className="pkb-pager">
            <button type="button" className="am-btn small" disabled={busy || page === 0} onClick={() => setPage(p => p - 1)}>上一页</button>
            <span>{page + 1} / {pages}</span>
            <button type="button" className="am-btn small" disabled={busy || (page + 1) * 20 >= total} onClick={() => setPage(p => p + 1)}>下一页</button>
          </div>}
        </footer>
      </section>
    </div></div>
  </div>;
}
