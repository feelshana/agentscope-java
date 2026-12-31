import { inspectResult } from './toolInspectorPresentation';
import { officialToolName } from './wrenToolPresentation';

export interface TraceToolEntry {
  id: string;
  name: string;
  callId?: string;
  parentCallId?: string;
  requestId?: string;
  runId?: string;
  callSeq?: number;
  resultSeq?: number;
  input?: string;
  result?: string;
}

/** One ordered step of the execution trace: a narration/thinking text or a tool call. */
export type TraceStepNode =
  | { kind: 'text'; id: string; text: string }
  | { kind: 'tool'; id: string; tool: TraceToolEntry };

export type GroupedTraceItem =
  | { kind: 'text'; id: string; text: string }
  | { kind: 'tool'; id: string; tool: TraceToolEntry; failed: boolean }
  | { kind: 'error_group'; id: string; toolName: string; input?: string; parentCallId?: string; tools: TraceToolEntry[] };

export interface TraceSummary {
  stepCount: number;
  errorCount: number;
}

/** Collapse adjacent errors for display only. A matching tool name says nothing about recovery. */
export function groupTraceNodes(nodes: readonly TraceStepNode[]): GroupedTraceItem[] {
  const out: GroupedTraceItem[] = [];
  for (const node of nodes) {
    if (node.kind === 'text') {
      out.push(node);
      continue;
    }

    const tool = node.tool;
    const failed = inspectResult(tool.name, tool.result).state === 'error';
    const prev = out[out.length - 1];
    if (failed && prev && prev.kind !== 'text') {
      const first = prev.kind === 'error_group' ? prev.tools[0] : prev.tool;
      if ((prev.kind === 'error_group' || prev.failed)
        && first.parentCallId === tool.parentCallId
        && officialToolName(first.name, first.input) === officialToolName(tool.name, tool.input)) {
        if (prev.kind === 'error_group') {
          prev.tools.push(tool);
        } else {
          out[out.length - 1] = {
            kind: 'error_group', id: prev.id, toolName: first.name, input: first.input,
            parentCallId: first.parentCallId, tools: [first, tool],
          };
        }
        continue;
      }
    }
    out.push({ ...node, failed });
  }
  return out;
}

export function summarizeTrace(grouped: readonly GroupedTraceItem[]): TraceSummary {
  let stepCount = 0;
  let errorCount = 0;
  for (const item of grouped) {
    if (item.kind === 'error_group') {
      stepCount += item.tools.length;
      errorCount += item.tools.length;
    } else if (item.kind === 'tool') {
      stepCount++;
      if (item.failed) errorCount++;
    }
  }
  return { stepCount, errorCount };
}
