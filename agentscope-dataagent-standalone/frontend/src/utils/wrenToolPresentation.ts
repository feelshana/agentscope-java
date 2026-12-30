export function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

export const WREN_LABELS: Record<string, string> = {
  run_sql: '查询语义模型', query_cube: '查询业务指标', recall_queries: '召回相似问答',
  get_context: '检索相关模型', get_instructions: '读取业务规则',
  list_models: '查看模型目录', describe_model: '查看模型结构',
  list_cubes: '查看指标目录', describe_cube: '查看指标定义',
  list_knowledge: '查看知识目录', list_stored_queries: '查看已存问答',
  describe_schema: '查看语义结构', get_mdl: '查看语义模型',
  get_data_source: '查看数据源类型', list_functions: '查看可用函数',
  dry_plan: '查看查询计划', dry_run: '校验查询',
};

export function officialToolName(name: string, input?: string): string {
  if (name !== 'wren_call_tool') return name;
  try {
    const parsed: unknown = JSON.parse(input ?? '{}');
    return record(parsed) && typeof parsed.tool_name === 'string' ? parsed.tool_name : name;
  } catch { return name; }
}

export function wrenToolLabel(name: string, input?: string): string | undefined {
  if (name === 'wren_list_tools') return '查看可用工具';
  if (name === 'wren_read_knowledge') return '读取知识内容';
  if (name !== 'wren_call_tool') return WREN_LABELS[name];
  const actual = officialToolName(name, input);
  return WREN_LABELS[actual] ?? (actual === name ? '调用分析主题工具' : `分析主题工具 · ${actual}`);
}

export function isWrenTool(name: string): boolean {
  return Object.prototype.hasOwnProperty.call(WREN_LABELS, name)
    || ['wren_call_tool', 'wren_list_tools', 'wren_read_knowledge'].includes(name);
}

// Parse JSON strings without replacing escapes inside SQL or other source text.
function unwrap(text: string): string {
  for (let i = 0; i < 3; i++) {
    try {
      const parsed: unknown = JSON.parse(text);
      if (typeof parsed !== 'string') break;
      text = parsed;
    } catch { break; }
  }
  return text;
}

export interface WrenDisplayResult {
  data?: unknown;
  receipt?: Record<string, unknown>;
  note: string;
  error: boolean;
}

/** Analysis receipts may carry a five-row sample. row_count is the returned count, never a total. */
export function returnedRows(data: unknown): number {
  if (!record(data) || !Array.isArray(data.rows)) return 0;
  const count = data.row_count;
  return typeof count === 'number' && Number.isSafeInteger(count) && count >= data.rows.length
    ? count : data.rows.length;
}

export function limitedRowsText(count: number): string {
  return count > 0 ? `仅返回前 ${count.toLocaleString('zh-CN')} 行` : '未返回数据行';
}

export function parseWrenResult(raw: string): WrenDisplayResult {
  let text = unwrap(raw).trim();
  let receipt: Record<string, unknown> | undefined;
  const prefix = '[WREN_QUERY_RECEIPT]';
  if (text.startsWith(prefix)) {
    const end = text.indexOf('\n');
    try {
      const parsed: unknown = JSON.parse(text.slice(prefix.length, end < 0 ? undefined : end));
      if (record(parsed)) {
        receipt = parsed;
        text = end < 0 ? '' : text.slice(end + 1).trim();
      }
    } catch { /* Preserve malformed receipts in the original text. */ }
  }
  text = unwrap(text).trim();
  if (/^(?:error:|\[error\])/i.test(text))
    return { receipt, note: text.replace(/^(?:error:|\[error\])/i, '').trim(), error: true };
  try { return { receipt, data: JSON.parse(text) as unknown, note: '', error: false }; }
  catch { /* A query can append an artifact note after its JSON payload. */ }
  if (text.startsWith('{') || text.startsWith('[')) {
    let depth = 0;
    let quoted = false;
    let escaped = false;
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (quoted) {
        if (escaped) escaped = false;
        else if (c === '\\') escaped = true;
        else if (c === '"') quoted = false;
      } else if (c === '"') quoted = true;
      else if (c === '{' || c === '[') depth++;
      else if (c === '}' || c === ']') {
        if (--depth === 0) {
          try {
            return { receipt, data: JSON.parse(text.slice(0, i + 1)) as unknown,
              note: text.slice(i + 1).trim(), error: false };
          } catch { break; }
        }
      }
    }
  }
  return { receipt, note: text, error: false };
}

/** Confirmation-card view of a wren_cli call; only memory store/index ever ask for approval. */
export interface WrenCliProposal {
  kind: 'store' | 'index' | 'other';
  title: string;
  question: string;
  sql: string;
}

export function wrenCliProposal(args: string[]): WrenCliProposal {
  const valueOf = (flag: string) => {
    const at = args.indexOf(flag);
    return at >= 0 && at + 1 < args.length ? args[at + 1] : '';
  };
  if (args[0] === 'memory' && args[1] === 'store') {
    return { kind: 'store', title: '保存 Wren 问题与 SQL 示例', question: valueOf('--nl'), sql: valueOf('--sql') };
  }
  if (args[0] === 'memory' && args[1] === 'index') {
    return { kind: 'index', title: '重建 Wren 索引（含自动生成的种子示例）', question: '', sql: '' };
  }
  return { kind: 'other', title: '执行 Wren 命令', question: '', sql: '' };
}
