import React, { useEffect, useState } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { AUTH_EXPIRED_EVENT, getEntryOptions, getToken, me, clearToken, watchSessionExpiry } from '../api/auth';
import { signInAgain } from '../utils/entryReturn';
import { readBiAccount } from '../utils/biAccount';
import BiEntryPage from '../pages/BiEntryPage';

/** Validate cached credentials before mounting protected pages or fetching their data. */
export default function SessionGate({ children }: { children: React.ReactElement }) {
  const location = useLocation();
  const [hadToken] = useState(() => Boolean(getToken()));
  const [state, setState] = useState<'checking' | 'ready' | 'expired' | 'error'>(
    () => getToken() ? 'checking' : 'expired',
  );
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let active = true;
    const expire = () => { if (active) setState('expired'); };
    window.addEventListener(AUTH_EXPIRED_EVENT, expire);
    if (getToken()) {
      setState('checking');
      void me().then(profile => {
        if (active && getEntryOptions().biAccountLoginEnabled) {
          let account: string;
          try { account = readBiAccount(localStorage); } catch { clearToken(); setState('expired'); return; }
          if (account.toLowerCase() !== profile.username.toLowerCase()) {
            clearToken(); window.location.replace(signInAgain()); return;
          }
        }
        if (active) setState(getToken() ? 'ready' : 'expired');
      }).catch(() => {
        if (active) setState(getToken() ? 'error' : 'expired');
      });
    } else expire();
    return () => { active = false; window.removeEventListener(AUTH_EXPIRED_EVENT, expire); };
  }, [attempt]);
  useEffect(() => state === 'ready' ? watchSessionExpiry() : undefined, [state]);
  if (state === 'expired') return getEntryOptions().passwordLoginEnabled
    ? <Navigate to="/login" replace state={{ sessionExpired: hadToken, from: location }} />
    : <BiEntryPage receive={!hadToken && Boolean(getEntryOptions().biAccountLoginEnabled)} onAgain={() => window.location.replace(signInAgain())} />;
  if (state === 'ready') return children;
  if (state === 'checking') return null;
  return <div role="status" style={{ padding: 32 }}>
    暂时无法验证登录状态，请检查服务连接后重试。
    <button className="da-btn" onClick={() => setAttempt(value => value + 1)}>重试</button>
  </div>;
}
