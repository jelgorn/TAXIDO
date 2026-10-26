import { useEffect, useState } from 'react';
import { useLocation } from 'react-router';
import { useAuth } from './AuthProvider';
import { authMessage } from './session';
import { googleAvailable, methodError } from './google';

export function GoogleLoginButton({ disabled }: { disabled: boolean }) {
  const [enabled, setEnabled] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const { session } = useAuth();
  const location = useLocation();
  useEffect(() => {
    if (disabled) return;
    const controller = new AbortController();
    void googleAvailable(controller.signal).then(setEnabled).catch(() => {});
    return () => controller.abort();
  }, [disabled]);
  if (!enabled) return null;
  async function start() {
    setBusy(true); setError('');
    const from: unknown = location.state?.from;
    const returnTo = typeof from === 'string' && /^\/(?:jazda|ucet|profil|moje-jazdy|jazdy\/[A-Za-z0-9_-]+|vodic(?:\/(?:ponuky|aktivna-jazda))?|admin(?:\/dispecing)?)$/.test(from) ? from : '/prihlasenie';
    try { await session.startGoogle('login', undefined, returnTo); }
    catch (failure) { setError(methodError(failure) || authMessage(failure)); setBusy(false); }
  }
  return <div className="google-login">
    <p className="auth-note">Alebo použite svoj Google účet.</p>
    <button type="button" className="action action-secondary" disabled={disabled || busy} onClick={() => { void start(); }}>{busy ? 'Otvárame Google…' : 'Pokračovať cez Google'}</button>
    {error && <p className="auth-feedback" role="alert">{error}</p>}
  </div>;
}
