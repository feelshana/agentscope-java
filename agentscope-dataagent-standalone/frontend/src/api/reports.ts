import { useEffect, useState } from 'react';
import { apiFetch, getToken } from './auth';

let loading: Promise<string> | undefined;

/** The configured report address, asked for once per page load; a failed request may be retried. */
export function reportUrlPrefix(): Promise<string> {
  const token = getToken();
  loading ??= apiFetch('/api/report-link', { headers: token ? { Authorization: `Bearer ${token}` } : {} }).then(async res => {
    if (!res.ok) throw new Error(String(res.status));
    const body: { urlPrefix?: string } = await res.json();
    return body.urlPrefix ?? '';
  }).catch(() => { loading = undefined; return ''; });
  return loading;
}

/** spec172: the address reports open at, once `needed`; empty until known. */
export function useReportUrlPrefix(needed: boolean): string {
  const [prefix, setPrefix] = useState('');
  useEffect(() => {
    if (!needed) return;
    let active = true;
    void reportUrlPrefix().then(value => { if (active) setPrefix(value); });
    return () => { active = false; };
  }, [needed]);
  return prefix;
}
