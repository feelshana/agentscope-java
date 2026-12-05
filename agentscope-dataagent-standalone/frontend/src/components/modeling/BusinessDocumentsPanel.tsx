import { useCallback, useEffect, useId, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { deleteDocument, listDocuments, uploadDocument } from '../../api/draftReview';
import type { BusinessDocument } from '../../api/draftReview';
import Icon from '../Icon';
import { WorkspaceMenu } from '../KnowledgeWorkspace';
import BusinessDocumentReader from './BusinessDocumentReader';
import { MaterialsCatalog, WorkspaceEmpty, WorkspaceObjectTools } from './ModelingWorkspace';
import { ensureCaliberModelHeader } from './caliberPresentation';
import './ModelingOptimization.css';

const STATUS: Record<BusinessDocument['status'], { label: string; color?: string }> = {
  ADDED: { label: '新增 · 未发布', color: 'var(--da-warn)' },
  MODIFIED: { label: '已替换 · 未发布', color: 'var(--da-warn)' },
  UNCHANGED: { label: '已发布', color: 'var(--da-success)' },
  DELETED: { label: '已删除 · 未发布', color: 'var(--da-warn)' },
};
const PENDING_HINT = {
  ADDED: '这份文档已加入草稿，可在建模对话中引用。',
  MODIFIED: '当前阅读的是替换后的草稿版本。',
  DELETED: '发布后，这份文档将从分析主题快照移除。',
};

/**
 * spec092: several business documents per knowledge base. Adding, replacing and deleting are
 * draft changes; {@code onChanged} lets the page hand the change to the assistant.
 */
export default function BusinessDocumentsPanel({ groupId, onChanged, variant = 'default', caliberMode = false, tableNames, onReadyChange, onCountChange, workspace }: {
  groupId: string;
  onChanged: (summary: string, removedName?: string) => void;
  variant?: 'default' | 'setup';
  caliberMode?: boolean;
  tableNames?: string[];
  onReadyChange?: (ready: boolean) => void;
  onCountChange?: (count: number) => void;
  workspace?: {
    selected?: string; onSelect: (name: string) => void; paired: boolean; idle: boolean;
    toolbar: (objectActions: ReactNode, actions: ReactNode, context: string | undefined, count: number) => ReactNode;
    onReference: (name: string, quote?: string) => void; onPublish: () => void;
    catalogOpen: boolean; toggleCatalog: () => void;
  };
}) {
  const [documents, setDocuments] = useState<BusinessDocument[]>([]);
  const [boundTable, setBoundTable] = useState<string>(() => (caliberMode && tableNames?.length === 1 ? tableNames[0] : ''));
  useEffect(() => {
    if (caliberMode && tableNames?.length === 1 && !boundTable) setBoundTable(tableNames[0]);
  }, [caliberMode, tableNames, boundTable]);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [reading, setReading] = useState<BusinessDocument | null>(null);
  const [removal, setRemoval] = useState<BusinessDocument>();
  const [readerToolbar, setReaderToolbar] = useState<HTMLDivElement | null>(null);
  const [readerSearch, setReaderSearch] = useState<HTMLDivElement | null>(null);
  const removalDialog = useRef<HTMLDialogElement>(null);
  const removalTitle = useId();
  const [term, setTerm] = useState('');
  const [status, setStatus] = useState<BusinessDocument['status'] | ''>('');
  const picker = useRef<HTMLInputElement>(null);
  const target = useRef<string | null>(null);
  const active = useRef(groupId); active.current = groupId;

  const refresh = useCallback(async () => {
    try {
      const list = await listDocuments(groupId);
      if (active.current === groupId) { setDocuments(list); setLoaded(true); setError(null); }
    } catch (e) { if (active.current === groupId) { setLoaded(false); setError(e instanceof Error ? e.message : '读取失败'); } }
  }, [groupId]);
  useEffect(() => { setDocuments([]); setLoaded(false); setError(null); setReading(null); void refresh(); }, [refresh]);
  const inWorkspace = !!workspace;
  useEffect(() => {
    if (!inWorkspace) return;
    const updated = (event: Event) => {
      if ((event as CustomEvent<{ groupId: string }>).detail?.groupId === groupId) void refresh();
    };
    window.addEventListener('modeling:updated', updated);
    return () => window.removeEventListener('modeling:updated', updated);
  }, [inWorkspace, groupId, refresh]);
  useEffect(() => { onReadyChange?.(loaded && busy === null && !error); }, [loaded, busy, error, onReadyChange]);
  useEffect(() => {
    if (removal && !removalDialog.current?.open) removalDialog.current?.showModal();
  }, [removal]);

  const pick = (replacing: string | null) => { target.current = replacing; picker.current?.click(); };
  const upload = async (file: File) => {
    const replacing = target.current;
    setBusy(replacing ?? 'new'); setError(null);
    try {
      // Replacing keeps the document's name whatever the picked file is called; the original
      // extension stays so .docx text extraction still applies.
      const extension = file.name.includes('.') ? file.name.slice(file.name.lastIndexOf('.')) : '';
      let source: File = file;
      if (caliberMode && !replacing && boundTable && /\.(md|txt)$/i.test(file.name)) {
        const original = await file.text();
        const patched = ensureCaliberModelHeader(original, boundTable);
        if (patched !== original) {
          source = new File([patched], file.name, { type: file.type || 'text/markdown' });
        }
      }
      const named = replacing ? new File([source], replacing.replace(/\.md$/, '') + extension, { type: source.type }) : source;
      const saved = await uploadDocument(groupId, named);
      if (active.current !== groupId) return;
      await refresh();
      if (workspace) {
        setTerm(''); setStatus(''); workspace.onSelect(saved.name);
      }
      onChanged(replacing || saved.status === 'MODIFIED' ? `替换了业务文档 ${saved.name}` : `新增了业务文档 ${saved.name}`);
    } catch (e) { if (active.current === groupId) setError(e instanceof Error ? e.message : '上传失败'); }
    finally { if (active.current === groupId) setBusy(null); }
  };
  const remove = async (name: string) => {
    setBusy(name); setError(null);
    try {
      await deleteDocument(groupId, name);
      if (active.current !== groupId) return;
      await refresh();
      onChanged(`删除了业务文档 ${name}`, name);
      removalDialog.current?.close();
    } catch (e) { if (active.current === groupId) setError(e instanceof Error ? e.message : '删除失败'); }
    finally { if (active.current === groupId) setBusy(null); }
  };

  const setup = variant === 'setup';
  const currentDocuments = documents.filter(doc => doc.status !== 'DELETED');
  useEffect(() => { if (loaded) onCountChange?.(currentDocuments.length); }, [loaded, currentDocuments.length, onCountChange]);
  const filePicker = <input ref={picker} type="file" hidden accept=".md,.txt,.docx"
    onChange={e => { const file = e.target.files?.[0]; e.target.value = ''; if (file) void upload(file); }} />;
  if (workspace) {
    const matching = documents.filter(doc => (!status || doc.status === status) && doc.name.toLowerCase().includes(term.trim().toLowerCase()));
    const catalog = workspace.paired ? documents : matching;
    const current = catalog.find(doc => doc.name === workspace.selected) ?? catalog[0];
    const mutationBlocked = busy !== null || !workspace.idle;
    const addPrimary = <button type="button" className="da-btn da-btn-primary" disabled={busy !== null || !workspace.idle} onClick={() => pick(null)}>
      <Icon name="upload" size="sm" />{busy === 'new' ? '上传中…' : '新增文档'}</button>;
    const addSecondary = <button type="button" className="da-btn" disabled={busy !== null || !workspace.idle} onClick={() => pick(null)}>
      <Icon name="upload" size="sm" />{busy === 'new' ? '上传中…' : '新增文档'}</button>;
    const showCatalogFilters = documents.length > 3 || !!term || !!status;
    const readerControls = current && <div className="mo-reader-tools-slot" ref={setReaderToolbar} />;
    return <>
      {filePicker}
      {workspace.paired ? <WorkspaceObjectTools compact context={current?.name}>{readerControls}</WorkspaceObjectTools>
        : workspace.toolbar(undefined, addSecondary, undefined, currentDocuments.length)}
      {!workspace.paired && caliberMode && !!tableNames?.length && <div className="mo-caliber-bind-bar">
        <strong><Icon name="shield" size="sm" />口径文档绑定</strong>
        <label htmlFor="mo-caliber-table">
          适用数据表
          <select id="mo-caliber-table" className="da-input" value={boundTable} disabled={busy !== null}
            onChange={e => setBoundTable(e.target.value)}>
            <option value="">文档首行自行声明 / 通用文档</option>
            {tableNames.map(tableName => <option key={tableName} value={tableName}>{tableName}</option>)}
          </select>
        </label>
        <span>{boundTable ? `新增 .md / .txt 时自动声明适用表「${boundTable}」` : '选择适用表后再点「新增文档」，系统自动补齐首行模型声明'}</span>
      </div>}
      {error && !removal && <div className="mo-notice mo-error" role="alert">{error}<button type="button" className="da-btn" onClick={() => void refresh()}>重试</button></div>}
      <dialog ref={removalDialog} className="mo-form-dialog" aria-labelledby={removalTitle} onClose={() => setRemoval(undefined)}
        onCancel={event => { if (busy) event.preventDefault(); }}>
        <header className="mo-dialog-head"><strong id={removalTitle}>移除业务文档</strong></header>
        {removal && <div className="mo-dialog-body"><strong className="mo-removal-name">{removal.name}</strong>
          <p>{removal.status === 'ADDED' ? '这份文档将从当前草稿移除。' : '这份文档将从草稿移除。下一次发布后，分析主题快照才会更新。'}</p>
          {error && <p className="mo-error" role="alert">{error}</p>}
        </div>}
        <footer className="mo-dialog-footer"><button type="button" className="da-btn" autoFocus disabled={!!busy}
          onClick={() => removalDialog.current?.close()}>取消</button>
          <button type="button" className="da-btn da-btn-danger" disabled={mutationBlocked || !removal}
            onClick={() => { if (removal) void remove(removal.name); }}>{busy ? '移除中…' : '确认移除'}</button></footer>
      </dialog>
      {!loaded ? !error && <p className="mo-work-loading" role="status">正在读取业务文档…</p>
        : !documents.length ? <WorkspaceEmpty icon="file" title="还没有业务文档" description="上传口径手册或业务说明，可在建模对话中引用原文。支持 .md、.txt 和 .docx。">{addPrimary}</WorkspaceEmpty>
        : <div className="mo-work-grid mo-material-grid" data-catalog-open={workspace.catalogOpen}>
          {!workspace.paired && <MaterialsCatalog title="文档目录" count={`${matching.length} 份`} open={workspace.catalogOpen} onToggle={workspace.toggleCatalog}
            filters={showCatalogFilters ? <>
              <input type="search" className="da-input" placeholder="搜索文档" aria-label="搜索文档" value={term} onChange={e => setTerm(e.target.value)} />
              <div className="mo-doc-status-pills" role="group" aria-label="筛选文档状态">
                {([['', '全部'], ['UNCHANGED', '已发布'], ['ADDED', '新增'], ['MODIFIED', '已替换']] as const).map(([value, label]) => (
                  <button key={value || 'all'} type="button" aria-pressed={status === value} onClick={() => setStatus(value)}>{label}</button>
                ))}
              </div>
            </> : undefined}>
            {matching.map(doc => <li key={doc.name} className={current?.name === doc.name ? 'qc-queue-selected' : ''}>
              <button type="button" aria-current={current?.name === doc.name || undefined} onClick={() => workspace.onSelect(doc.name)}>
                <Icon name="file" size="sm" /><span className="mo-catalog-name"><strong>{doc.name}</strong>
                  <span className="mo-item-meta">
                    <span className={`qc-status-pill qc-status-${doc.status === 'UNCHANGED' ? 'done' : doc.status === 'DELETED' ? 'removal' : 'sql'}`}>
                      {STATUS[doc.status].label}</span>
                    {doc.updatedAt && <time dateTime={doc.updatedAt}>{new Date(doc.updatedAt).toLocaleDateString('zh-CN')}</time>}
                  </span></span>
              </button></li>)}
          </MaterialsCatalog>}
          <div className="mo-work-detail mo-material-detail mo-document-detail" key={current?.name}>
            {!current ? <WorkspaceEmpty icon="search" title="没有匹配的文档"><button type="button" className="da-btn" onClick={() => { setStatus(''); setTerm(''); }}>清除筛选</button></WorkspaceEmpty>
              : <>
                {!workspace.paired && <header className="mo-object-heading">
                  <span className="mo-object-icon"><Icon name="file" size="sm" /></span>
                  <div><h3 translate="no">{current.name}</h3><p>{STATUS[current.status].label}</p></div>
                  <div className="mo-reader-search-slot mo-reader-search-inline" ref={setReaderSearch} />
                  {readerControls}
                </header>}
                <BusinessDocumentReader key={`${current.name}:${current.status}:${current.updatedAt}`} groupId={groupId} document={current}
                toolbarTarget={readerToolbar} searchTarget={readerSearch}
                onQuote={quote => { workspace.onSelect(current.name); workspace.onReference(current.name, quote); }}
                actions={<>
                  {current.status !== 'UNCHANGED' && <button type="button" className="da-btn da-btn-sm"
                    title={PENDING_HINT[current.status]} onClick={workspace.onPublish}>检查草稿</button>}
                  {current.status !== 'DELETED' && <WorkspaceMenu label="文档更多操作" triggerLabel="更多" triggerIcon="moreHorizontal" items={[
                    { label: '替换文档', icon: 'upload', disabled: mutationBlocked, onClick: () => pick(current.name) },
                    { label: '从草稿移除', icon: 'trash', danger: true, disabled: mutationBlocked, onClick: () => { setError(null); setRemoval(current); } },
                  ]} />}
                </>} />
              </>}
          </div>
        </div>}
    </>;
  }
  return <div className={setup ? 'mp-documents' : 'da-card mo-documents'}>
    {filePicker}
    {setup ? <>
      <div className="mp-row">
        <span className="mp-row-icon"><Icon name="file" size="sm" /></span>
        <div className="mp-row-text">
          <strong>业务文档 {caliberMode ? <span className="mp-caliber-badge">口径必备</span> : <span className="mp-optional">可选</span>}</strong>
          <small>{!loaded && !error ? '正在读取业务文档…'
            : currentDocuments.length ? `已上传 ${currentDocuments.length} 份 · 可以继续添加或替换`
            : caliberMode ? '口径问数依据文档起草口径清单。选择适用表后上传 .md / .txt，系统会自动补齐表声明；.docx 请在正文首行注明适用表。'
            : '未上传 · .md / .txt / .docx，写了指标口径会更准，不传也能开始'}</small>
        </div>
        <button type="button" className="mp-button" disabled={busy !== null || !loaded} onClick={() => pick(null)}>{busy === 'new' ? '上传中…' : '上传'}</button>
      </div>
      {caliberMode && !!tableNames?.length && <div className="mp-caliber-bind">
        <label htmlFor="mp-caliber-table">本次上传适用数据表</label>
        <select id="mp-caliber-table" value={boundTable} disabled={busy !== null} onChange={e => setBoundTable(e.target.value)}>
          <option value="">文档内自行声明 / 通用说明</option>
          {tableNames.map(tableName => <option key={tableName} value={tableName}>{tableName}</option>)}
        </select>
        <span>{boundTable ? `上传 .md / .txt 时自动声明适用表「${boundTable}」` : '若文档首行未写适用模型，可在此直接指定数据表'}</span>
      </div>}
    </> : <div className="mo-section-head">
      <span className="mo-section-icon mo-section-icon-doc"><Icon name="file" /></span><div className="mo-section-heading"><h3>业务文档 <span className="mo-resource-count">{loaded ? `${currentDocuments.length} 份` : error ? '未能读取' : '读取中…'}</span></h3><p>补充指标定义、过滤规则与术语说明</p></div>
      <button className="da-btn da-btn-primary" disabled={busy !== null} onClick={() => pick(null)}>
        <Icon name="upload" size="sm" />{busy === 'new' ? '上传中…' : '新增文档'}
      </button>
    </div>}
    {error && <p role="alert" className={setup ? 'mp-error' : 'mo-documents-error'} style={{ color: 'var(--da-danger)' }}>{error} <button type="button" className={setup ? 'mp-text-button' : 'da-btn'} onClick={() => { setError(null); void refresh(); }}>重试</button></p>}
    {!setup && !loaded && !error && <p className="mo-section-description" role="status">正在读取业务文档…</p>}
    {!setup && loaded && !documents.length && <div className="mo-documents-empty"><Icon name="file" /><strong>还没有业务文档</strong><p>可补充字段含义、指标口径和过滤规则，也可以稍后添加。</p></div>}
    <div className={setup ? undefined : 'mo-document-list'}>{documents.map(doc => <div key={doc.name} className={setup ? 'mp-document' : `mo-document-row ${doc.status === 'DELETED' ? 'is-deleted' : ''}`}>
      {!setup && <span className="mo-document-icon"><Icon name="file" size="sm" /></span>}
      <div className="mo-grow">
        {doc.status === 'DELETED' ? <del>{doc.name}</del>
          : <button type="button" className="mo-document-title" disabled={busy !== null} onClick={() => setReading(doc)} title="阅读文档内容">{doc.name}</button>}
        <div className={setup ? undefined : 'mo-document-meta'}><span className={`da-badge${setup ? '' : ` mo-document-status mo-document-status-${doc.status.toLowerCase()}`}`} style={{ color: STATUS[doc.status].color }}>{STATUS[doc.status].label}</span>
        {!setup && <span className="mo-document-size">{doc.chars.toLocaleString('zh-CN')} 字符</span>}
        {doc.previousVersions > 0 && <span className="da-small">历史版本 {doc.previousVersions}</span>}</div>
      </div>
      {doc.status !== 'DELETED' && <span className={setup ? 'mo-setup-document-actions' : 'mo-document-actions'}>
        <button type="button" className={setup ? 'da-btn da-btn-sm mo-setup-document-read' : 'da-btn mo-document-read'}
          disabled={busy !== null} aria-label={`阅读业务文档 ${doc.name}`} onClick={() => setReading(doc)}><Icon name="book" size="sm" />阅读</button>
        <button type="button" className={setup ? 'da-btn da-btn-sm' : 'mo-document-tool'} disabled={busy !== null} aria-label={setup ? undefined : `替换文档：${doc.name}`} title={setup ? undefined : busy === doc.name ? '处理中…' : '替换文档'} onClick={() => pick(doc.name)}>{setup ? busy === doc.name ? '处理中…' : '替换' : <Icon name="refresh" size="sm" />}</button>
        <button type="button" className={setup ? 'da-btn da-btn-sm' : 'mo-document-tool mo-document-delete'} disabled={busy !== null} aria-label={setup ? undefined : `删除文档：${doc.name}`} title={setup ? undefined : '删除文档'} onClick={() => void remove(doc.name)}>{setup ? '删除' : <Icon name="trash" size="sm" />}</button>
      </span>}
    </div>)}</div>
    {!setup && <footer className="mo-table-footer"><Icon name="info" size="sm" /><span>可选，支持 .md / .txt / .docx；发布后对问数生效</span></footer>}
    {reading && <BusinessDocumentReader key={`${groupId}:${reading.name}`} groupId={groupId} document={reading}
      onClose={() => setReading(current => current === reading ? null : current)} />}
  </div>;
}
