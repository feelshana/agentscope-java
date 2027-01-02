const KEY = 'dataagent-stale-reload';
const AGAIN_MS = 30_000;

/**
 * A tab that was open while a new version came out asks for page files that are gone. Loading the
 * tab anew gets the new ones; when that did not help a moment ago, it is something else.
 */
export function reloadOnce(now: number, store: Pick<Storage, 'getItem' | 'setItem'>): boolean {
  const last = Number(store.getItem(KEY)) || 0;
  if (now - last < AGAIN_MS) return false;
  store.setItem(KEY, String(now));
  return true;
}

export function onStaleVersion() {
  window.addEventListener('vite:preloadError', () => {
    try {
      if (reloadOnce(Date.now(), sessionStorage)) window.location.reload();
    } catch { /* No storage: what is missing is said on the page. */ }
  });
}

/** What browsers say when a part of the application does not arrive. */
export const isLoadFailure = (e: unknown): boolean =>
  /dynamically imported module|importing a module script|unable to preload/i.test(String((e as Error)?.message ?? e));
