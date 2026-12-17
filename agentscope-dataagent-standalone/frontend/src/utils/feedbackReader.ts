import type { AnswerFeedbackResult } from '../api/chat';

type ReadBatch = (ids: string[], signal: AbortSignal) => Promise<Record<string, AnswerFeedbackResult>>;
type Request = { id: string; resolve: (value: AnswerFeedbackResult) => void; reject: (e: unknown) => void };

// One reader per open conversation. Collect sibling effects, including newly paged answers.
export function createFeedbackReader(fetchBatch: ReadBatch) {
  let queue: Request[] = [];
  let controller: AbortController | undefined;

  async function drain(current: AbortController) {
    while (queue.length && !current.signal.aborted) {
      const batch = queue.splice(0, 50);
      try {
        const results = await fetchBatch([...new Set(batch.map(r => r.id))], current.signal);
        for (const r of batch) {
          if (Object.prototype.hasOwnProperty.call(results, r.id)) r.resolve(results[r.id]);
          else r.reject(new Error('未读取到反馈，请重试'));
        }
      } catch (e) { batch.forEach(r => r.reject(e)); }
    }
    if (controller === current) controller = undefined;
  }

  return {
    read: (id: string) => new Promise<AnswerFeedbackResult>((resolve, reject) => {
      queue.push({ id, resolve, reject });
      if (controller) return;
      const current = new AbortController();
      controller = current;
      queueMicrotask(() => void drain(current));
    }),
    cancel() {
      controller?.abort();
      controller = undefined;
      queue.forEach(r => r.reject(new DOMException('已切换会话', 'AbortError')));
      queue = [];
    },
  };
}
