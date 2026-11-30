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
  | { kind: 'tool'; id: string; tool: TraceToolEntry; recovered: boolean }
  | { kind: 'retry_group'; id: string; toolName: string; input?: string; parentCallId?: string; tools: TraceToolEntry[]; recovered: boolean };

export interface TraceSummary {
  stepCount: number;
  recoveredRetryCount: number;
  unrecoveredErrorCount: number;
}

function canonicalToolKey(tool: TraceToolEntry): string {
  return officialToolName(tool.name, tool.input);
}

export function isToolError(tool: TraceToolEntry): boolean {
  return tool.result !== undefined && inspectResult(tool.name, tool.result).state === 'error';
}

export function isToolSuccess(tool: TraceToolEntry): boolean {
  return tool.result !== undefined && inspectResult(tool.name, tool.result).state !== 'error';
}

/**
 * Groups consecutive failed retries of the same tool into one collapsible row and marks
 * failed attempts that were superseded by a later successful call of the same tool in a
 * non-failed turn as recovered retries.
 */
export function groupTraceNodes(
  nodes: readonly TraceStepNode[],
  options: { turnFinished: boolean; turnFailed: boolean },
): GroupedTraceItem[] {
  const { turnFinished, turnFailed } = options;

  // Record the last index where each canonical tool succeeded so earlier failures can be
  // identified as self-healed retries when the turn itself did not fail.
  const lastSuccessIndex = new Map<string, number>();
  if (turnFinished && !turnFailed) {
    nodes.forEach((node, idx) => {
      if (node.kind === 'tool' && isToolSuccess(node.tool)) {
        lastSuccessIndex.set(canonicalToolKey(node.tool), idx);
      }
    });
  }

  const isRecoveredAt = (idx: number, tool: TraceToolEntry): boolean => {
    if (!turnFinished || turnFailed) return false;
    const lastOk = lastSuccessIndex.get(canonicalToolKey(tool));
    return lastOk !== undefined && lastOk > idx;
  };

  const out: GroupedTraceItem[] = [];
  let i = 0;
  while (i < nodes.length) {
    const node = nodes[i];
    if (node.kind === 'text') {
      out.push(node);
      i++;
      continue;
    }

    if (!isToolError(node.tool)) {
      out.push({ kind: 'tool', id: node.id, tool: node.tool, recovered: false });
      i++;
      continue;
    }

    const key = canonicalToolKey(node.tool);
    const parent = node.tool.parentCallId;
    const run: { idx: number; tool: TraceToolEntry }[] = [{ idx: i, tool: node.tool }];
    let j = i + 1;
    while (j < nodes.length) {
      const next = nodes[j];
      if (
        next.kind === 'tool'
        && isToolError(next.tool)
        && canonicalToolKey(next.tool) === key
        && next.tool.parentCallId === parent
      ) {
        run.push({ idx: j, tool: next.tool });
        j++;
      } else {
        break;
      }
    }

    const recovered = isRecoveredAt(run[run.length - 1].idx, run[run.length - 1].tool);
    if (run.length >= 2) {
      out.push({
        kind: 'retry_group',
        id: `${node.id}-retry-${run.length}`,
        toolName: node.tool.name,
        input: node.tool.input,
        parentCallId: parent,
        tools: run.map(item => item.tool),
        recovered,
      });
    } else {
      out.push({
        kind: 'tool',
        id: node.id,
        tool: node.tool,
        recovered,
      });
    }
    i = j;
  }

  return out;
}

/** Computes concise execution summary metrics for the collapsed TaskTrace header. */
export function summarizeTrace(
  nodes: readonly TraceStepNode[],
  options: { turnFinished: boolean; turnFailed: boolean },
): TraceSummary {
  const grouped = groupTraceNodes(nodes, options);
  let stepCount = 0;
  let recoveredRetryCount = 0;
  let unrecoveredErrorCount = 0;

  for (const item of grouped) {
    if (item.kind === 'text') continue;
    if (item.kind === 'retry_group') {
      stepCount += item.tools.length;
      if (item.recovered) recoveredRetryCount += item.tools.length;
      else unrecoveredErrorCount += item.tools.length;
    } else {
      stepCount += 1;
      if (isToolError(item.tool)) {
        if (item.recovered) recoveredRetryCount += 1;
        else unrecoveredErrorCount += 1;
      }
    }
  }

  return { stepCount, recoveredRetryCount, unrecoveredErrorCount };
}
