import type { Dataset } from '../../api/datasets';
import type { DraftChange } from '../../api/draftReview';
import type { TurnEntry } from '../../api/sessions';
import { summarizePlatformPrompt } from './modelingHistory';

function isStrictContextCheck(input: string) {
  try {
    const args = JSON.parse(input)?.arguments;
    return Array.isArray(args) && args[0] === 'context' && args[1] === 'validate' && args.includes('--strict');
  } catch { return false; }
}

/** Recover checked no-op turns from the tool event, rather than trusting the assistant's prose. */
export function latestCheckedAutoModeling(turns: readonly TurnEntry[]) {
  let completedAt: number | null = null;
  let automaticTurnAt: number | null = null;
  let checked = false;
  const validationCalls = new Set<string>();
  for (const turn of turns) {
    if (turn.role === 'USER') {
      const automatic = summarizePlatformPrompt(turn.content ?? '').purpose === 'auto';
      automaticTurnAt = automatic ? turn.timestampMs : null;
      if (automatic) completedAt = null;
      checked = false;
      validationCalls.clear();
    } else if (automaticTurnAt !== null && turn.role === 'TOOL' && turn.toolName === 'wren_cli' && turn.toolCallId) {
      if (turn.toolInput && isStrictContextCheck(turn.toolInput)) validationCalls.add(turn.toolCallId);
      if (turn.toolResult && validationCalls.has(turn.toolCallId)) {
        checked = /^退出码：0\s*$/m.test(turn.toolResult);
        if (!checked) completedAt = null;
      }
    } else if (automaticTurnAt !== null && turn.role === 'ASSISTANT' && checked && turn.content?.trim()) {
      completedAt = automaticTurnAt;
    }
  }
  return completedAt;
}

export function hasIncrementalModelingResult(datasets: readonly Pick<Dataset, 'createdAt'>[],
  changes: readonly DraftChange[], checkedAutoAt: number | null) {
  if (!datasets.length) return false;
  const timestamps = datasets.map(dataset => Date.parse(dataset.createdAt ?? ''));
  if (timestamps.some(time => !Number.isFinite(time))) return false;
  const latestImport = Math.max(...timestamps);
  if (checkedAutoAt !== null && checkedAutoAt >= latestImport) return true;
  return changes.some(change => change.kind === 'ADDED'
    && (change.path.startsWith('calibers/') || change.path.startsWith('models/') && change.sources.includes('auto'))
    && Date.parse(change.lastChangedAt ?? '') >= latestImport);
}
