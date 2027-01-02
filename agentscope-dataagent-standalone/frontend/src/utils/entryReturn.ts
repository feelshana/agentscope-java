import { APP_BASE } from '../api/paths';

/** Where people go who did not ask for a page of their own. */
const HOME = `${APP_BASE}/chat`;
/** Pages that only sign in: going back to one of them would go round in circles. */
const ENTRIES = ['/bi-entry', '/login'];

/**
 * An address on this site as a path, null for everything else. Only a path that starts with one
 * slash is taken: "//host" and "/\host" leave the site, and so does anything with a scheme.
 */
export function sitePath(address: string | null | undefined, origin: string = window.location.origin): string | null {
  const text = address?.trim() ?? '';
  if (!/^\/(?![/\\])/.test(text) || /[\u0000-\u001f\\]/.test(text)) return null;
  try {
    const url = new URL(text, origin);
    return url.origin === origin ? `${url.pathname}${url.search}${url.hash}` : null;
  } catch {
    return null;
  }
}

function ownPage(path: string | null): string | null {
  if (!path || !path.startsWith(`${APP_BASE}/`)) return null;
  const page = path.slice(APP_BASE.length).split(/[?#]/, 1)[0].replace(/\/+$/, '');
  return page && !ENTRIES.includes(page) ? path : null;
}

/** The page to open once somebody is signed in: the one they asked for, else the usual first one. */
export function afterSignIn(at: Pick<Location, 'origin' | 'pathname' | 'search' | 'hash'> = window.location): string {
  return ownPage(sitePath(`${at.pathname}${at.search}${at.hash}`, at.origin))
    ?? ownPage(sitePath(new URLSearchParams(at.search).get('returnTo'), at.origin))
    ?? HOME;
}

/** The sign-in page, which comes back to where somebody is now. */
export function signInAgain(at: Pick<Location, 'origin' | 'pathname' | 'search' | 'hash'> = window.location): string {
  const back = afterSignIn(at);
  return `${APP_BASE}/bi-entry${back === HOME ? '' : `?returnTo=${encodeURIComponent(back)}`}`;
}

/** Self-report's own list that somebody came from, null when they came another way. */
export function backAddress(search: string, origin: string = window.location.origin): string | null {
  return sitePath(new URLSearchParams(search).get('backUrl'), origin);
}

/** What the list page listens for to show a dashboard that was just saved or changed. */
export const DASHBOARD_SAVED = 'dataagent:dashboard-saved';

/** Tells other pages of this site, the self-report list among them; nobody has to listen. */
export function tellSaved(dashboardId: string, name: string): void {
  try {
    const channel = new BroadcastChannel('dataagent');
    channel.postMessage({ type: DASHBOARD_SAVED, dashboardId, name });
    channel.close();
  } catch { /* An old browser: the list shows it after a refresh. */ }
}
