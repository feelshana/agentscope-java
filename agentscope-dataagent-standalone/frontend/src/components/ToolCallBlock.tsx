import React, { useState } from 'react';
import Icon, { IconName } from './Icon';
import { officialToolName, wrenToolLabel } from '../utils/wrenToolPresentation';
import { inspectResult } from '../utils/toolInspectorPresentation';
import type { TraceToolEntry } from '../utils/chatTrace';

export interface ToolInspectPayload {
  id: string;
  name: string;
  input?: string;
  result?: string;
  pythonTools?: { input?: string; result?: string }[];
}

interface Props {
  finished?: boolean;
  /** True when this failed call was superseded by a later successful call in a non-failed turn. */
  recovered?: boolean;
  toolName: string;
  toolCallId: string;
  input?: string;
  result?: string;
  onInspect?: (t: ToolInspectPayload) => void;
}

const INPUT_LIMIT = 2000;

function truncate(text: string): string {
  return text.length <= INPUT_LIMIT ? text : `${text.slice(0, INPUT_LIMIT)}\n…（已截断）`;
}

export function prettyInput(text: string): string {
  try {
    const parsed = JSON.parse(text);
    if (typeof parsed === 'object' && parsed !== null) {
      return truncate(JSON.stringify(parsed, null, 2));
    }
  } catch { /* not JSON */ }
  return truncate(text);
}

function unescapeText(s: string): string {
  const slash = String.fromCharCode(92);
  const lineFeed = String.fromCharCode(10);
  return s
    .split(`${slash}r${slash}n`).join(lineFeed)
    .split(`${slash}n`).join(lineFeed)
    .split(`${slash}t`).join('  ')
    .split(`${slash}"`).join('"');
}

export function formatResult(text: string): string {
  try {
    const parsed = JSON.parse(text);
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return Object.entries(parsed as Record<string, unknown>)
        .map(([k, v]) => {
          const val = typeof v === 'string' ? unescapeText(v) : JSON.stringify(v, null, 2);
          return `**${k}**\n\n${val}`;
        })
        .join('\n\n---\n\n');
    }
    if (Array.isArray(parsed)) return `\`\`\`json\n${JSON.stringify(parsed, null, 2)}\n\`\`\``;
  } catch { /* not JSON */ }
  return unescapeText(text);
}

const TC_TOOL_LABELS: Record<string, string> = {
  wren_run_sql: '查询语义模型',
  wren_query_cube: '查询业务指标',
  wren_describe_model: '查看语义模型',
  retrieve_evidence: '检索业务规则',
  read_knowledge: '读取业务规则',
  fetch_query_result: '复用查询结果',
  render_chart: '生成图表',
  run_python: '沙箱中执行 Python',
  web_search: '联网搜索',
  propose_analysis: '确认分析参数',
  suggest_dashboard: '生成仪表盘创建卡片',
  suggest_modeling_update: '生成口径维护引导',
  check_query_dimension: '核查范围取值',
  open_table: '读取表说明',
  find_names: '查找名称',
  compute: '计算',
  open_playbook: '打开分析思路',
  playbook_step: '记录分析步骤',
};

const TC_TOOL_ICONS: Record<string, IconName> = {
  run_sql: 'database',
  describe_model: 'model',
  list_models: 'list',
  get_instructions: 'file',
  recall_queries: 'search',
  load_skill_through_path: 'file',
  read_file: 'file',
  write_file: 'edit',
  edit_file: 'edit',
  list_files: 'folder',
  wren_run_sql: 'database',
  wren_query_cube: 'database',
  wren_describe_model: 'search',
  retrieve_evidence: 'file',
  read_knowledge: 'file',
  fetch_query_result: 'search',
  render_chart: 'chart',
  run_python: 'code',
  web_search: 'search',
  propose_analysis: 'chart',
  suggest_dashboard: 'chart',
  suggest_modeling_update: 'model',
  open_table: 'file',
  find_names: 'search',
  compute: 'code',
  open_playbook: 'list',
  playbook_step: 'list',
};

function toolLabel(name: string): string {
  return TC_TOOL_LABELS[name] ?? name;
}

export function toolIcon(name: string, input?: string): IconName {
  return TC_TOOL_ICONS[officialToolName(name, input)] ?? TC_TOOL_ICONS[name] ?? 'settings';
}

export default function ToolCallBlock({
  finished = false,
  recovered = false,
  toolName,
  toolCallId,
  input,
  result,
  onInspect,
}: Props) {
  const unconfirmed = finished && result === undefined;
  const running = !finished && result === undefined;
  const failed = !running && inspectResult(toolName, result).state === 'error';
  const label = wrenToolLabel(toolName, input) ?? toolLabel(toolName);
  const statusClass = failed ? (recovered ? ' recovered' : ' failed') : '';

  return (
    <div className="da-toolcall">
      <button
        type="button"
        className="da-toolcall-head"
        onClick={() => onInspect?.({ id: toolCallId, name: toolName, input, result })}
        title="在侧栏查看输入与结果"
        aria-label={`查看 ${label} 工具详情`}
      >
        <span style={{ color: 'var(--da-text-muted)', display: 'inline-flex' }}>
          <Icon name={toolIcon(toolName, input)} size="sm" />
        </span>
        <span className="da-toolcall-name">{label}</span>
        <span className={`da-toolcall-status${statusClass}`}>
          {unconfirmed ? '结果未确认' : running ? (
            <>
              <span className="da-dot" />运行中
            </>
          ) : failed ? (
            recovered ? '已重试' : (
              <>
                <Icon name="close" size="sm" />失败
              </>
            )
          ) : (
            <Icon name="check" size="sm" />
          )}
        </span>
        <span className="da-trace-chevron">
          <Icon name="chevron" size="sm" />
        </span>
      </button>
    </div>
  );
}

/** Collapsible group for consecutive failed attempts of the same tool to prevent trace flooding. */
export function ToolRetryGroup({
  toolName,
  input,
  tools,
  recovered = false,
  finished = true,
  onInspect,
}: {
  toolName: string;
  input?: string;
  tools: TraceToolEntry[];
  recovered?: boolean;
  finished?: boolean;
  onInspect?: (t: ToolInspectPayload) => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const label = wrenToolLabel(toolName, input) ?? toolLabel(toolName);

  return (
    <div className="da-toolcall da-retry-group">
      <button
        type="button"
        className="da-toolcall-head"
        aria-expanded={expanded}
        onClick={() => setExpanded(v => !v)}
        title={expanded ? '收起重复尝试明细' : '展开查看每次尝试明细'}
      >
        <span style={{ color: 'var(--da-text-muted)', display: 'inline-flex' }}>
          <Icon name={toolIcon(toolName, input)} size="sm" />
        </span>
        <span className="da-toolcall-name">{label}</span>
        <span className={`da-toolcall-status${recovered ? ' recovered' : ' failed'}`}>
          {recovered ? `已重试 ${tools.length} 次` : `连续失败 ${tools.length} 次`}
        </span>
        <span className={`da-trace-chevron${expanded ? ' open' : ''}`} aria-hidden="true">
          <Icon name="chevron" size="sm" />
        </span>
      </button>
      {expanded && (
        <div className="da-retry-group-list">
          {tools.map((t, index) => (
            <div key={t.id} className="da-retry-group-item">
              <span className="da-retry-group-idx">#{index + 1}</span>
              <ToolCallBlock
                toolName={t.name}
                toolCallId={t.id}
                input={t.input}
                result={t.result}
                finished={finished}
                recovered={recovered}
                onInspect={onInspect}
              />
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
