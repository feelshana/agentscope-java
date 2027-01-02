import { ReactNode, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { BuildStage, DataEaseDirectory, OutlineItem, dataEaseBuildStage, dataEaseNaming } from '../../api/dataease';
import { copyText } from '../../utils/clipboard';
import Icon from './DesIcon';

const STAGES: { key: BuildStage; label: string }[] = [{ key: 'save', label: '存进自助报表' }, { key: 'publish', label: '整理成可以打开的页面' }];

/** What is about to be made, under which name and where: nothing is written before this is confirmed. */
export default function PublishDialog({ conversationId, title, dirs, required, directoryId, charts, datasets, period, waiting, doubtful, selfReport, busy, elapsed, failed, onLook, onClose, onPublish }: {
  conversationId: string; title: string;
  /** Null while they are being read. */
  dirs: DataEaseDirectory[] | null;
  /** Whether dashboards are filed in directories here at all. */
  required: boolean; directoryId: string;
  charts: number; datasets: string[]; period: string;
  /** Charts still waiting for their data. */
  waiting: number;
  /** Charts that may stay empty, each with what is wrong. */
  doubtful: { item: OutlineItem; why: string }[];
  /** Self-report decides who may see it; DataEase on its own does not. */
  selfReport: boolean;
  busy: boolean; elapsed: number;
  /** Why the last try did not work out, and how far it got. */
  failed: string;
  onLook: (id: string) => void; onClose: () => void; onPublish: (name: string, directoryId: string) => void;
}) {
  const box = useRef<HTMLDialogElement | null>(null);
  const [name, setName] = useState(title);
  const [dir, setDir] = useState(directoryId);
  const [saved, setSaved] = useState<{ name: string; savedAs: string } | null>(null);
  const [stage, setStage] = useState<BuildStage>('save');
  useLayoutEffect(() => {
    const node = box.current;
    const from = document.activeElement;
    node?.showModal();
    return () => { node?.close(); if (from instanceof HTMLElement && from.isConnected) from.focus(); };
  }, []);
  // The directories may arrive after the dialog has opened.
  useEffect(() => { setDir(cur => cur || directoryId); }, [directoryId]);
  const asked = name.trim();
  useEffect(() => {
    if (!asked || busy) return;
    const stop = new AbortController();
    const t = window.setTimeout(() => {
      // Only a hint: the name is checked again when the dashboard is saved.
      dataEaseNaming(conversationId, asked, stop.signal).then(setSaved).catch(() => undefined);
    }, 350);
    return () => { window.clearTimeout(t); stop.abort(); };
  }, [conversationId, asked, busy]);
  useEffect(() => {
    if (!busy) return;
    setStage('save');
    let on = true;
    const t = window.setInterval(() => { dataEaseBuildStage(conversationId).then(s => { if (on && s.stage) setStage(s.stage); }).catch(() => undefined); }, 1000);
    return () => { on = false; window.clearInterval(t); };
  }, [conversationId, busy]);
  const renamed = saved && saved.name === asked && saved.savedAs !== asked ? saved.savedAs : null;
  // Reading it back takes a moment after the last step.
  const at = stage === 'check' ? STAGES.length : STAGES.findIndex(s => s.key === stage);
  // One that was chosen before may be gone by now.
  const filed = dirs?.some(d => d.id === dir) ? dir : '';
  const missing = dirs === null || required && !filed;
  return (
    <dialog ref={box} className="des-publish" aria-labelledby="des-publish-title" onCancel={e => { e.preventDefault(); if (!busy) onClose(); }}
      onMouseDown={e => { if (e.target === e.currentTarget && !busy) onClose(); }}>
      <form onSubmit={e => { e.preventDefault(); if (asked && !missing && !busy) onPublish(asked, filed); }}>
        <h2 id="des-publish-title">{busy ? '正在保存' : '保存到自助报表'}{busy && <span>{elapsed}s</span>}</h2>
        {busy ? (
          <ol className="des-stages" role="status">
            {STAGES.map((s, i) => <li key={s.key} className={i < at ? 'is-done' : i === at ? 'is-active' : ''}><i>{i < at ? <Icon name="check" size={12} /> : i === at ? <span className="des-dot" /> : null}</i>{s.label}</li>)}
          </ol>
        ) : <>
          <label>名称
            <input type="text" value={name} maxLength={60} autoFocus onChange={e => setName(e.target.value)} />
            {!asked ? <small className="is-warn">先起个名字</small> : renamed && <small className="is-warn">已有同名的，会存成「{renamed}」</small>}
          </label>
          {(dirs === null || required) && <label>保存到
            <select value={filed} disabled={dirs === null} onChange={e => setDir(e.target.value)}>
              <option value="" disabled>{dirs === null ? '正在读取目录…' : '选择自助报表目录'}</option>
              {dirs?.map(d => <option key={d.id} value={d.id}>{d.path}</option>)}
            </select>
            {dirs?.length === 0 && <small className="is-warn">这个项目里没有你能保存的目录，请先在自助报表里新建一个</small>}
          </label>}
          <p>{charts} 张图，来自 {datasets.join('、')}；{period}。{waiting > 0 && `还有 ${waiting} 张图正在取数。`}</p>
          {doubtful.length > 0 && (
            <div className="des-doubtful">
              <b>这 {doubtful.length} 张图保存后可能是空的</b>
              <ul>{doubtful.map(({ item, why }) => <li key={item.id}><span title={item.title}>{item.title}</span><small>{why}</small><button type="button" className="des-link" onClick={() => onLook(item.id)}>去看看</button></li>)}</ul>
            </div>
          )}
          {failed && <p className="des-publish-failed" role="alert">{failed}</p>}
          <p className="des-muted">{selfReport ? '保存后状态是“待上线”，只有你能看；要给别人看，请到仪表盘列表里上线和授权。' : '保存后可以继续在这里改，每次修改都会存进去，可以撤销。'}</p>
          <footer>
            <button type="button" className="des-btn" onClick={onClose}>取消</button>
            <button type="submit" className="des-btn des-btn-primary" disabled={!asked || missing}>保存</button>
          </footer>
        </>}
      </form>
    </dialog>
  );
}

export interface Made { name: string; directory: string; problems: string[]; /** Its indicator trends are still being checked. */ checking: boolean }

/** The dashboard is there: where it is and what to do with it; stays until somebody closes it or goes on with a chart. */
export function MadeCard({ made, url, edit, list, selfReport, onClose }: {
  made: Made; url: string | null; edit: ReactNode;
  /** The self-report list people came from, where a dashboard goes online. */
  list: string | null; selfReport: boolean; onClose: () => void;
}) {
  const [copied, setCopied] = useState<'yes' | 'no' | null>(null);
  const copy = () => { copyText(url!).then(() => setCopied('yes'), () => setCopied('no')); };
  return (
    <section className="des-made" role="status" aria-label="已保存">
      <header><Icon name="check" size={16} /><h2>「{made.name}」已保存</h2><button type="button" className="des-icon-btn" aria-label="关闭" onClick={onClose}><Icon name="close" size={14} /></button></header>
      <p>{made.directory ? `在自助报表的「${made.directory}」里。` : '已经存进自助报表。'}{selfReport && '状态是“待上线”，目前只有你能看。'}在这里继续改会直接存进去，可以撤销。{made.checking && '指标趋势图还在后台核对，有问题会写在这里，不用等。'}</p>
      {made.problems.length > 0 && <ul>{made.problems.map(p => <li key={p}><Icon name="warn" size={13} /><span>{p}</span></li>)}</ul>}
      <div>
        {url && <a className="des-btn des-btn-primary" href={url} target="_blank" rel="noreferrer"><Icon name="eye" />打开看看</a>}
        {url && <button type="button" className="des-btn" onClick={copy}><Icon name="copy" />{copied === 'yes' ? '已复制' : '复制链接'}</button>}
        {list && <a className="des-btn" href={list}><Icon name="list" />回到列表去上线和授权</a>}
        {edit}
        <button type="button" className="des-btn des-btn-ghost" onClick={onClose}>继续修改</button>
      </div>
      {copied === 'no' && <p>没能复制，请手动复制：<span className="des-url">{url}</span></p>}
    </section>
  );
}
