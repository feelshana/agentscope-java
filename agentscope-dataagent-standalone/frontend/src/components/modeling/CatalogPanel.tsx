import { useEffect, useState } from 'react';
import { getCatalogTable, getQueryCatalog } from '../../api/calibers';
import Icon from '../Icon';
import Markdown from '../Markdown';
import { splitCatalog } from './ruleText';
import type { CatalogTable } from './ruleText';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** One table: what the catalog says of it, and on demand what the model reads after choosing it. */
function TableEntry({ groupId, table }: { groupId: string; table: CatalogTable }) {
  const [text, setText] = useState('');
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const load = () => {
    if (text || loading) return;
    setLoading(true); setError('');
    getCatalogTable(groupId, table.name).then(r => setText(r.text), e => setError(message(e))).finally(() => setLoading(false));
  };
  return <section className="rw-catalog-table" aria-label={table.title || table.name}>
    <h4>{table.title || table.name} <code>{table.name}</code></h4>
    <Markdown readOnly>{table.body}</Markdown>
    <details onToggle={e => { if (e.currentTarget.open) load(); }}>
      <summary>选中这张表后读到的说明</summary>
      {error ? <p role="alert">{error}</p> : text ? <Markdown readOnly>{text}</Markdown> : <p role="status">正在读取表说明…</p>}
    </details>
  </section>;
}

/**
 * The published table catalog exactly as the model reads it. Not the draft: a draft has no name
 * catalogs yet, so its text would differ from what questions get.
 */
export default function CatalogPanel({ groupId }: { groupId: string }) {
  const [open, setOpen] = useState(false);
  const [catalog, setCatalog] = useState<{ version: number; text: string } | null>(null);
  const [error, setError] = useState('');
  useEffect(() => { setCatalog(null); setError(''); }, [groupId]);
  useEffect(() => {
    if (!open) return;
    let live = true;
    setError('');
    getQueryCatalog(groupId).then(c => { if (live) setCatalog(c); }, e => { if (live) setError(message(e)); });
    return () => { live = false; };
  }, [groupId, open]);
  const { tables, rest } = splitCatalog(catalog?.text ?? '');
  return <details className="rw-generated" onToggle={e => { if (e.target === e.currentTarget) setOpen(e.currentTarget.open); }}>
    <summary><Icon name="file" size="sm" /><strong>选表目录</strong><span>问数助手每次提问都会读到的内容，按已发布版本生成，只读。要改选表信息，请到「口径与维度」页修改后发布</span></summary>
    {open && <div className="rw-generated-body">
      {error ? <p role="alert">{error}</p> : !catalog ? <p role="status">正在读取选表目录…</p>
        : !catalog.text ? <p>还没有已发布的口径，发布后这里显示选表目录。</p> : <>
          <p className="rw-catalog-lead">已发布 v{catalog.version} · {tables.length} 张表。目录只写选表要看的内容；字段、取值和查询写法在选中表后才读。</p>
          {tables.map(table => <TableEntry key={`${catalog.version}:${table.name}`} groupId={groupId} table={table} />)}
          <details className="rw-catalog-rest">
            <summary>同时读到的查询步骤和通用规则</summary>
            <Markdown readOnly>{rest}</Markdown>
          </details>
        </>}
    </div>}
  </details>;
}
