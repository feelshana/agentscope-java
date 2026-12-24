import { appPath } from '../api/paths';

export function openAuthenticatedTab(path: string): boolean {
  // Inherit a copy of sessionStorage before detaching the opener and loading the app route.
  const tab = window.open('about:blank', '_blank');
  if (!tab) return false;
  tab.opener = null;
  tab.location.replace(appPath(path));
  return true;
}
