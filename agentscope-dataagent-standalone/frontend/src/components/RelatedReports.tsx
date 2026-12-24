import { reportHref } from '../utils/reportLink';
import type { SourceTable } from '../utils/answerSources';

export function ReportLink({ name, id, prefix }: { name: string; id?: string; prefix: string }) {
  const href = reportHref(prefix, id);
  return href
    ? <a href={href} target="_blank" rel="noopener noreferrer" title="在新标签页打开报表">{name} ↗</a>
    : <span>{name}</span>;
}

/** The report of one source table, on its own line so it is seen and clicked easily. */
export function ReportLine({ table, prefix }: { table: SourceTable; prefix: string }) {
  if (!table.reportName) return null;
  return <div className="da-report-line">相关报表：<ReportLink name={table.reportName} id={table.reportId} prefix={prefix} /></div>;
}

/** spec172: the source tables behind an answer, each with its BI report when one is configured. */
export default function RelatedReports({ tables, offline, prefix }: {
  tables: SourceTable[]; offline: number; prefix: string;
}) {
  if (tables.length === 0) return offline > 0 ? <div className="da-related-reports"><small>线下填报，无原始表</small></div> : null;
  return <div className="da-related-reports">
    <span>原始表：</span>
    <ul>{tables.map(t => <li key={`${t.table}#${t.reportId ?? ''}`}>
      {t.table}{t.calibers.length > 0 && <small>（{t.calibers.length} 项）</small>}
      <ReportLine table={t} prefix={prefix} />
    </li>)}</ul>
    {offline > 0 && <small>另有 {offline} 项线下填报，无原始表</small>}
  </div>;
}
