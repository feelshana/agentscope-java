import { RefObject, useEffect, useRef } from 'react';
import { DatasetNames, dataEaseDatasetNames } from '../../api/dataease';

/** Datasets in one request, and requests at a time: the rows people look at get their answer bit by bit. */
const AT_ONCE = 8;
const REQUESTS = 2;
/** Rows that only fly by while somebody scrolls are not worth asking for. */
const REST_MS = 250;

/**
 * Looks up, for the rows on screen, whether their datasets can be picked. Only names of fields are
 * read, and every dataset once.
 *
 * @param box holds the rows, each with its dataset's id in data-id
 * @param drawn changes whenever other rows are drawn
 */
export default function useListedNames(box: RefObject<HTMLElement>, drawn: unknown, known: (id: string) => boolean, onNames: (found: DatasetNames[]) => void) {
  const live = useRef({ known, onNames });
  live.current = { known, onNames };
  const seen = useRef(new Set<string>());
  const asked = useRef(new Set<string>());
  const running = useRef(0);
  const stop = useRef<AbortController | null>(null);
  const run = useRef(() => undefined as void);
  run.current = () => {
    const signal = stop.current?.signal;
    while (signal && !signal.aborted && running.current < REQUESTS) {
      const ids = [...seen.current].filter(id => !asked.current.has(id) && !live.current.known(id)).slice(0, AT_ONCE);
      if (!ids.length) return;
      ids.forEach(id => asked.current.add(id));
      running.current++;
      dataEaseDatasetNames(ids, false, signal)
        .then(found => { if (!signal.aborted) live.current.onNames(found); })
        // Only a look ahead: the dataset is looked at again when somebody picks it.
        .catch(() => undefined)
        .finally(() => { if (signal.aborted) return; running.current--; run.current(); });
    }
  };

  useEffect(() => {
    const controller = new AbortController();
    stop.current = controller;
    running.current = 0;
    asked.current.clear();
    return () => controller.abort();
  }, []);

  useEffect(() => {
    if (!box.current || typeof IntersectionObserver === 'undefined') return;
    let timer = 0;
    seen.current.clear();
    const watcher = new IntersectionObserver(entries => {
      for (const e of entries) {
        const { id } = (e.target as HTMLElement).dataset;
        if (!id) continue;
        if (e.isIntersecting) seen.current.add(id); else seen.current.delete(id);
      }
      window.clearTimeout(timer);
      timer = window.setTimeout(() => run.current(), REST_MS);
    });
    box.current.querySelectorAll<HTMLElement>('[data-id]').forEach(row => watcher.observe(row));
    return () => { window.clearTimeout(timer); watcher.disconnect(); };
  }, [box, drawn]);
}
