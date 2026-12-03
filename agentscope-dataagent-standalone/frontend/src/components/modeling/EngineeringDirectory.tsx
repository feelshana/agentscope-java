import { useMemo, useState } from 'react';

export interface EngineeringGroupMeta {
  id: 'calibers' | 'models' | 'relationships' | 'views' | 'cubes' | 'knowledge' | 'other';
  label: string;
  prefix: string;
}

const GROUPS: readonly EngineeringGroupMeta[] = [
  { id: 'calibers', label: '口径清单 · calibers/', prefix: 'calibers/' },
  { id: 'models', label: '模型 · models/', prefix: 'models/' },
  { id: 'relationships', label: '模型关系', prefix: '' },
  { id: 'views', label: '公共视图 · views/', prefix: 'views/' },
  { id: 'cubes', label: '口径立方体 · cubes/', prefix: 'cubes/' },
  { id: 'knowledge', label: '业务知识 · knowledge/', prefix: 'knowledge/' },
  { id: 'other', label: '其他文件', prefix: '' },
];

export function engineeringGroupOf(path: string): EngineeringGroupMeta {
  if (path.startsWith('calibers/')) return GROUPS[0];
  if (path.startsWith('models/')) return GROUPS[1];
  if (path === 'relationships.yml') return GROUPS[2];
  if (path.startsWith('views/')) return GROUPS[3];
  if (path.startsWith('cubes/')) return GROUPS[4];
  if (path.startsWith('knowledge/')) return GROUPS[5];
  return GROUPS[6];
}

/** Path-first label for engineering files so repeated filenames like metadata.yml stay distinguishable. */
export function engineeringEntryDisplay(path: string): { primary: string; secondary: string } {
  const group = engineeringGroupOf(path);
  const rel = group.prefix && path.startsWith(group.prefix) ? path.slice(group.prefix.length) : path;
  const slash = rel.lastIndexOf('/');
  if (slash >= 0) {
    const dir = rel.slice(0, slash);
    const file = rel.slice(slash + 1);
    if (/^(metadata|model|index)\.ya?ml$/i.test(file)) {
      return { primary: dir, secondary: path };
    }
    return { primary: `${dir}/${file}`, secondary: path };
  }
  return { primary: rel, secondary: group.prefix ? path : '根目录' };
}

export default function EngineeringDirectory({ paths, current, onSelect, labels, statuses }: {
  paths: readonly string[]; current?: string; onSelect: (path: string) => void; labels?: ReadonlyMap<string, string>; statuses?: ReadonlyMap<string, string>;
}) {
  const [filter, setFilter] = useState('');
  const term = filter.trim().toLowerCase();
  const matches = useMemo(() => paths.filter(path => {
    const label = labels?.get(path);
    return path.toLowerCase().includes(term) || (label ? label.toLowerCase().includes(term) : false);
  }), [paths, labels, term]);

  const grouped = useMemo(() => {
    if (labels) return null;
    const buckets = new Map<EngineeringGroupMeta['id'], { meta: EngineeringGroupMeta; items: string[] }>();
    for (const path of matches) {
      const meta = engineeringGroupOf(path);
      const bucket = buckets.get(meta.id);
      if (bucket) bucket.items.push(path);
      else buckets.set(meta.id, { meta, items: [path] });
    }
    return GROUPS.map(g => buckets.get(g.id)).filter((b): b is { meta: EngineeringGroupMeta; items: string[] } => !!b && b.items.length > 0);
  }, [labels, matches]);

  const renderItem = (path: string) => {
    if (labels) {
      return <button key={path} type="button" aria-current={current === path} title={path} onClick={() => onSelect(path)}>
        <span><strong>{labels.get(path) ?? path}</strong></span>{statuses?.get(path) && <b className="eng-status">{statuses.get(path)}</b>}
      </button>;
    }
    const group = engineeringGroupOf(path);
    const { primary, secondary } = engineeringEntryDisplay(path);
    const redundant = !!group.prefix && secondary === `${group.prefix}${primary}`;
    const compactSecondary = redundant ? '' : (group.prefix && secondary.startsWith(`${group.prefix}${primary}/`)
      ? secondary.slice(group.prefix.length + primary.length + 1)
      : secondary);
    return <button key={path} type="button" aria-current={current === path} title={path} onClick={() => onSelect(path)}>
      <span><strong>{primary}</strong>{compactSecondary && <small>{compactSecondary}</small>}</span>{statuses?.get(path) && <b className="eng-status">{statuses.get(path)}</b>}
    </button>;
  };

  return <aside className="eng-directory" aria-label={labels ? '示例目录' : '文件目录'}>
    <input type="search" className="da-input" aria-label={labels ? '搜索示例' : '搜索文件'} placeholder={labels ? '搜索示例' : '搜索路径或文件名'} value={filter} onChange={event => setFilter(event.target.value)} />
    <div className="am-file-list">{matches.length ? (grouped ? grouped.map(({ meta, items }) => (
      <div key={meta.id} className="eng-dir-section">
        <div className="eng-dir-group"><span>{meta.label}</span><small>{items.length}</small></div>
        {items.map(renderItem)}
      </div>
    )) : matches.map(renderItem)) : <p className="am-empty">没有匹配的内容。</p>}</div>
  </aside>;
}
