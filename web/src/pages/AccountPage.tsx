import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router';
import { useAuth } from '../features/auth/AuthProvider';
import { authMessage } from '../features/auth/session';
import { googleAvailable, googleMessage, methodError } from '../features/auth/google';
import { TransportError } from '../shared/api/http';

type Methods = { password: boolean; google: boolean };

export function AccountPage() {
  const { session, identity } = useAuth();
  const [params] = useSearchParams();
  const [methods, setMethods] = useState<Methods | null>(null);
  const [enabled, setEnabled] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [intent, setIntent] = useState<'link' | 'unlink' | null>(null);
  const [reload, setReload] = useState(0);
  const password = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const controller = new AbortController();
    void googleAvailable(controller.signal).then(setEnabled).catch(() => {});
    void session.request('/web/auth/methods', { signal: controller.signal }).then(result => {
      if (typeof result !== 'object' || result === null || !('password' in result) || !('google' in result)
        || typeof result.password !== 'boolean' || typeof result.google !== 'boolean') throw new TransportError('protocol', 'Neplatné metódy prihlásenia.');
      setMethods({ password: result.password, google: result.google }); setError('');
    }).catch(failure => { if (!controller.signal.aborted) setError(authMessage(failure)); });
    return () => controller.abort();
  }, [session, reload]);

  async function confirm(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const proof = password.current!.value;
    password.current!.value = '';
    if (!proof.trim()) { setError('Zadajte aktuálne heslo.'); password.current?.focus(); return; }
    setBusy(true); setError('');
    try {
      if (intent === 'link') await session.startGoogle('link', proof);
      else await session.unlinkGoogle(proof);
    } catch (failure) { setError(methodError(failure) || authMessage(failure)); setBusy(false); }
  }

  const notice = params.get('google') === 'linked' && !methods?.google ? null : googleMessage(params.get('google'));
  return <div className="container auth-page"><section className="auth-panel">
    <p className="eyebrow">TAXIDO / Správa prihlásenia</p><h1 id="page-heading" tabIndex={-1}>Váš účet</h1>
    <p className="auth-identity">{identity?.email}</p>
    {identity?.roles.includes('CUSTOMER') && <Link className="text-link" to="/profil">Váš zákaznícky profil <span aria-hidden="true">→</span></Link>}
    {notice && <p className="auth-feedback" role="status">{notice}</p>}
    {error && <p className="auth-feedback" role="alert">{error}</p>}
    {!methods ? <><p className="auth-note" role="status">Načítavame metódy prihlásenia.</p>{error && <button className="action action-secondary" onClick={() => setReload(reload + 1)}>Skúsiť znovu</button>}</> : <>
      <h2 className="methods-heading">Prihlasovacie metódy</h2>
      <dl className="login-methods"><div><dt>Heslo</dt><dd>{methods.password ? 'Nastavené' : 'Nenastavené'}</dd></div><div><dt>Google</dt><dd>{methods.google ? 'Pripojené' : 'Nepripojené'}</dd></div></dl>
      {!methods.password && <p className="auth-note">Nastavenie hesla pripravujeme. Google je vaša jediná prihlasovacia metóda a zatiaľ ho nemožno odpojiť.</p>}
      {!enabled && <p className="auth-note">Nové Google prihlásenie alebo prepojenie momentálne nie je dostupné.</p>}
      {methods.google ? <button type="button" className="action action-secondary" disabled={!methods.password || busy} onClick={() => setIntent('unlink')}>Odpojiť Google</button>
        : enabled && methods.password && <button type="button" className="action action-secondary" disabled={busy} onClick={() => setIntent('link')}>Prepojiť Google</button>}
      {intent && <form className="auth-form method-confirmation" onSubmit={confirm}>
        <p>{intent === 'link' ? 'Vybraný Google účet pripojíme k tomuto účtu TAXIDO. Potvrďte to aktuálnym heslom.' : 'Potvrďte odpojenie aktuálnym heslom. Ostatné prihlásenia ukončíme.'}</p>
        <label htmlFor="method-password">Aktuálne heslo<input ref={password} id="method-password" name="password" type="password" autoComplete="current-password" maxLength={128} required readOnly={busy} /></label>
        <button type="submit" className="action" disabled={busy}>{busy ? 'Overujeme…' : intent === 'link' ? 'Potvrdiť prepojenie' : 'Potvrdiť odpojenie'}</button>
        <button type="button" className="text-button" disabled={busy} onClick={() => setIntent(null)}>Zrušiť</button>
      </form>}
    </>}
    <Link className="text-link" to="/prihlasenie">Prehľad účtu a odhlásenie <span aria-hidden="true">→</span></Link>
  </section></div>;
}
