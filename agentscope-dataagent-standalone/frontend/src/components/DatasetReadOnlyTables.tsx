import { Fragment, type ReactNode } from 'react';
import type { DatasetColumn } from '../api/datasets';
import Icon from './Icon';
import { readableColumnType } from './modeling/semanticSnapshot';

export function datasetColumnLabel(c: DatasetColumn): string {
  const raw = (c.displayName?.trim() || c.originalName || c.name).trim();
  if (!raw || !c.name) return raw || c.name;
  const escaped = c.name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const stripped = raw.replace(new RegExp(`^${escaped}[\\s:：·—-]+`, 'i'), '').trim();
  return stripped || raw;
}
export const isNumericColumn = (c: DatasetColumn | undefined) => /^(tinyint|smallint|int|bigint|decimal|float|double|numeric|real)/i.test(c?.sqlType ?? '');
export type ColumnGroup = 'time' | 'metric' | 'dimension';
export const COLUMN_GROUP_LABELS: Record<ColumnGroup, string> = { time: '时间', metric: '数值', dimension: '维度' };
export function columnGroupOf(c: DatasetColumn | undefined): ColumnGroup {
  if (!c) return 'dimension';
  if (/\b(date|time|timestamp|datetime)\b/i.test(c.sqlType ?? '')
    || /(^|_)(dt|date|day|month|year|time|period|stat_month|stat_date|register_date|order_date|created_at|updated_at)(_|$)/i.test(c.name)) {
    return 'time';
  }
  if (isNumericColumn(c) && !/(^|_)id$/i.test(c.name)) return 'metric';
  return 'dimension';
}
export interface DatasetPreviewRow { values: readonly (string | null)[]; index: number }

/** Shared presentation only; loading, permissions and optional editing stay with the caller. */
export function DatasetPreviewTable({ columns, rows, onFieldInfo, activeFieldName, showDescriptions = false, showColumnGroups = false }: {
  columns: DatasetColumn[]; rows: DatasetPreviewRow[];
  activeFieldName?: string;
  showDescriptions?: boolean;
  showColumnGroups?: boolean;
  onFieldInfo?: (column: DatasetColumn, anchor: HTMLButtonElement) => void;
}) {
  return <table className="kw-table kw-preview"><thead><tr><th className="rownum">#</th>{columns.map(c => {
    const group = columnGroupOf(c);
    return <th key={c.name} className={isNumericColumn(c) ? 'numeric' : ''} data-col-group={showColumnGroups ? group : undefined}><div className="kd-field-head"><div><strong>{showColumnGroups && <span className="kd-col-group-tag" data-group={group}>{COLUMN_GROUP_LABELS[group]}</span>}{datasetColumnLabel(c)}</strong><small>{c.name}</small>
      {showDescriptions && <span className="kd-header-description">{c.description?.trim() || '暂无说明'}</span>}</div>{onFieldInfo &&
      <button type="button" className="kd-info" aria-label={`查看 ${datasetColumnLabel(c)} 的字段说明`} aria-expanded={activeFieldName === c.name} aria-controls={activeFieldName === c.name ? 'kd-field-help' : undefined} onClick={e => onFieldInfo(c, e.currentTarget)}><Icon name="info" size="sm" /></button>}</div></th>;
  })}</tr></thead>
    <tbody>{rows.map(row => <tr key={row.index}><td className="rownum">{row.index + 1}</td>{row.values.map((v, j) =>
      <td key={j} className={isNumericColumn(columns[j]) ? 'numeric' : ''} title={v == null ? 'NULL' : String(v)}>{v == null ? <span className="kd-muted">NULL</span> : String(v)}</td>)}</tr>)}</tbody></table>;
}

export function DatasetFieldsTable({ columns, actions, afterRow, compact = false, onField, onEditSelected, selected }: {
  compact?: boolean;
  columns: DatasetColumn[]; actions?: (column: DatasetColumn) => ReactNode; afterRow?: (column: DatasetColumn) => ReactNode;
  onField?: (column: DatasetColumn) => void;
  onEditSelected?: () => void;
  selected?: string;
}) {
  return <table className={`kw-table kd-fields${compact ? ' is-compact' : ''}`}><thead><tr><th>{compact ? '字段' : '字段名称'}</th>{!compact && <th>原字段名称</th>}<th>数据类型</th><th>业务说明</th></tr></thead><tbody>{columns.map(c =>
    <Fragment key={c.name}><tr data-selected={selected === c.name || undefined} data-selectable={!!onField || undefined}
      onClick={onField ? () => onField(c) : undefined}><td>{compact && <strong>{datasetColumnLabel(c)}</strong>}
      {onField ? <button type="button" className="kbw-field-link" aria-pressed={selected === c.name}
        onClick={event => { event.stopPropagation(); onField(c); }}><code>{c.name}</code></button> : <code>{c.name}</code>}
      {onEditSelected && selected === c.name && <button type="button" className="kd-selected-pencil" aria-label="编辑选中字段"
        onClick={event => { event.stopPropagation(); onEditSelected(); }}><Icon name="edit" size="sm" /></button>}
    </td>{!compact && <td>{c.originalName || <span className="kd-muted">—</span>}</td>}<td><span className="kw-type" title={c.sqlType}>{readableColumnType(c.sqlType)}</span></td><td><div className="kd-field-description"><span>{c.description || <span className="kd-muted">待补充说明</span>}</span>{actions?.(c)}</div></td></tr>{afterRow?.(c)}</Fragment>)}</tbody></table>;
}
