import { useEffect, useState } from 'react';
import { getPlaybooks, type PlaybookItem, type PlaybookMapped } from '../../api/playbooks';

function mappedText(m: PlaybookMapped): string {
  const where = m.kind === '汇总指标表' || m.kind === '对象统计表' ? '' : `（${m.table}）`;
  return `${m.kind} ${m.name}${m.label ? ` · ${m.label}` : ''}${where}`;
}

/**
 * spec171 P3: the draft's analysis playbooks and what each step maps to in the published tables.
 * Read-only: playbooks are written in the modeling chat from the user's own words; a finding is a
 * hint and never blocks publishing.
 */
export default function PlaybookPanel({ groupId }: { groupId: string }) {
  const [items, setItems] = useState<PlaybookItem[] | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let live = true;
    setItems(null); setError('');
    getPlaybooks(groupId).then(list => { if (live) setItems(list); }, e => { if (live) setError(e instanceof Error ? e.message : String(e)); });
    return () => { live = false; };
  }, [groupId]);
  if (error) return <p className="am-empty" role="alert">{error}</p>;
  if (!items) return <p className="am-empty" role="status">正在读取分析思路…</p>;
  if (items.length === 0) return <p className="am-empty">还没有分析思路。在建模对话中描述分析流程（如“活跃变化先按省份拆，再按渠道”），助手会整理写入，这里显示平台核对结果。</p>;
  return <div className="eng-document">
    {items.map(item => <section key={item.title} aria-label={`分析思路：${item.title}`} style={{ marginBottom: 20 }}>
      <h3>{item.title} <span className="da-small">{item.published ? '已发布' : '草稿，发布后问数生效'}</span></h3>
      {item.applies && <p className="da-small">适用：{item.applies}</p>}
      <table className="pb-check-table">
        <thead><tr><th>步骤</th><th>对到（按已发布的表核对）</th><th>核对</th></tr></thead>
        <tbody>{item.steps.map(step => <tr key={step.number}>
          <td>{step.number}. {step.text}</td>
          <td>{step.mapped.length === 0 ? '—' : step.mapped.map(m => <div key={m.name}>{mappedText(m)}{m.note && <div className="da-small">{m.note}</div>}</div>)}</td>
          <td>{step.ok ? '可用' : step.findings.map(f => <div key={f} className="pb-warn">{f}</div>)}</td>
        </tr>)}</tbody>
      </table>
      {item.findings.map(f => <p key={f} className="da-small">{f}</p>)}
      {item.conclusion && <p className="da-small">结论要求：{item.conclusion}</p>}
    </section>)}
  </div>;
}
