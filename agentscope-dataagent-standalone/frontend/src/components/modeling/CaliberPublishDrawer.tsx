import { useEffect } from 'react';
import type { CaliberTable } from '../../api/calibers';
import { caliberStage, publishCheck, selectionDirectory } from './caliberPresentation';
import type { CheckItem } from './caliberPresentation';
import Icon from '../Icon';
import './CaliberPanel.css';

const ACTION: Record<NonNullable<CheckItem['step']>, string> = { draft: '去起草', review: '去核对', verify: '去验证', dimensions: '去维度', calibers: '去口径', document: '去上传' };

/**
 * spec153 publish check: blocking items keep the knowledge base from publishing (the draft bar's
 * publish button stays disabled); hints never block. Each item jumps to its table and step.
 */
export default function CaliberPublishDrawer({ tables, assistantIdle, onGo, onClose, onPublish }: {
  tables: CaliberTable[];
  assistantIdle: boolean;
  onGo: (model: string | undefined, step: CheckItem['step']) => void;
  onClose: () => void;
  onPublish: () => void;
}) {
  const { blocking, hints, ready } = publishCheck(tables);
  const directory = selectionDirectory(tables);
  const readyTables = tables.filter(t => caliberStage(t) === 'ready').length;
  const hasOverlap = hints.some(h => h.title.startsWith('选表目录重叠'));
  const allPublished = tables.length > 0 && tables.every(t => t.published === 'CURRENT');
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  const group = (title: string, tone: string, items: CheckItem[], empty: string) => <section className={`cw-check cw-check-${tone}`}>
    <h3><span className="cw-check-dot" aria-hidden="true" />{title} ({items.length})</h3>
    {items.length === 0 ? <p className="da-small">{empty}</p> : items.map(i => <div key={i.title} className="cw-check-item">
      <div className="mo-grow"><strong>{i.title}</strong><div className="da-small">{i.detail}</div></div>
      {i.model && i.step && <button type="button" className="da-btn da-btn-sm cw-check-go" disabled={i.step === 'draft' && !assistantIdle}
        onClick={() => onGo(i.model, i.step)}>{ACTION[i.step]}<Icon name="chevron" size="sm" /></button>}
    </div>)}
  </section>;
  return <div className="cw-drawer-layer" onClick={onClose}>
    <aside className="cw-release-modal" role="dialog" aria-modal="true" aria-label="口径发布检查与审阅台" onClick={event => event.stopPropagation()}>
      <header className="cw-drawer-head">
        <div className="mo-grow"><h2>口径发布检查与审阅台</h2>
          <p className="da-small">口径门禁与发布状态合一 · 阻断项全部解除后方可发布，提示仅供核对参考。</p></div>
        <button type="button" className="cw-close" aria-label="关闭" onClick={onClose}><Icon name="close" size="sm" /></button>
      </header>
      <div className="cw-release-body">
        <div className="cw-drawer-body">
          {group('阻断发布', 'block', blocking, '没有阻断项，所有表均已满足发布条件。')}
          {group('提示 · 不影响发布', 'hint', hints, '没有取值或目录提示。')}
          {group('已就绪', 'ok', ready, '还没有完成的表。')}
        </div>
        <aside className="cw-release-summary" aria-label="发布前检查摘要">
          <h3><Icon name="shield" size="sm" />发布前检查</h3>
          <ul>
            <li><strong>口径完成度</strong><span>{readyTables} / {tables.length} 张表就绪</span></li>
            <li><strong>阻断项</strong><span className={blocking.length ? 'cw-danger-text' : 'cw-ok-text'}>{blocking.length} 项</span></li>
            <li><strong>取值提示</strong><span>{hints.length} 条（不阻断）</span></li>
            <li><strong>选表目录</strong><span>{hasOverlap ? '存在重叠' : directory.length ? `${directory.length} 组映射无重叠` : '待生成'}</span></li>
          </ul>
          <p className="cw-release-note">发布后问数将严格按已验证的口径清单精准取数，不会越界拼接自由查询。</p>
        </aside>
      </div>
      <footer className="cw-drawer-foot">
        <span className={blocking.length ? 'cw-danger-text' : 'cw-ok-text'} role="status">
          {blocking.length ? `还有 ${blocking.length} 项阻断，处理完后才能发布`
            : allPublished ? '全部口径已发布生效，无需重复发布' : '口径已就绪，可以发布分析主题'}</span>
        <span className="mo-grow" />
        <button type="button" className="da-btn" onClick={onClose}>关闭</button>
        {!blocking.length && !allPublished && <button type="button" className="da-btn da-btn-primary" onClick={onPublish}>去发布</button>}
      </footer>
    </aside>
  </div>;
}
