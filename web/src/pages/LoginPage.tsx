import { useRef, useState, type FormEvent } from 'react';
import { Link, Navigate, useLocation, useSearchParams } from 'react-router';
import { useAuth } from '../features/auth/AuthProvider';
import { GoogleLoginButton } from '../features/auth/GoogleLoginButton';
import { googleMessage } from '../features/auth/google';

const areas = [
  { role: 'CUSTOMER', to: '/ucet', label: 'Zákaznícka časť' },
  { role: 'DRIVER', to: '/vodic', label: 'Vodičská časť' },
  { role: 'ADMIN', to: '/admin', label: 'Administrácia' },
] as const;

export function LoginPage() {
  const { session, status, identity, issue, logoutPending } = useAuth();
  const location = useLocation();
  const [params] = useSearchParams();
  const googleNotice = params.get('google') === 'success' && status !== 'authenticated' ? null : googleMessage(params.get('google'));
  const [validation, setValidation] = useState<{ email?: string; password?: string }>({});
  const emailInput = useRef<HTMLInputElement>(null);
  const passwordInput = useRef<HTMLInputElement>(null);
  const busy = status === 'loading' || status === 'logging-out';

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const email = emailInput.current!.value.trim();
    const password = passwordInput.current!.value;
    const errors = {
      email: !email || !/^[\x21-\x7e]+$/.test(email) || !emailInput.current!.validity.valid ? 'Zadajte platný email.' : undefined,
      password: !password.trim() ? 'Zadajte heslo.' : undefined,
    };
    setValidation(errors);
    if (errors.email || errors.password) {
      (errors.email ? emailInput : passwordInput).current?.focus();
      return;
    }
    // Keep the password out of React state and clear the DOM field on every attempt.
    passwordInput.current!.value = '';
    try { await session.login(email, password); } catch { /* Session publishes a safe, localized message. */ }
  }

  if (status === 'authenticated' && identity) {
    const from: unknown = location.state?.from;
    if (typeof from === 'string' && /^\/(?:ucet|moje-jazdy|jazdy\/[A-Za-z0-9_-]+|vodic(?:\/(?:ponuky|aktivna-jazda))?|admin(?:\/dispecing)?)$/.test(from)) {
      return <Navigate to={from} replace />;
    }
    return <div className="container auth-page"><section className="auth-panel">
      <p className="eyebrow">TAXIDO / Váš účet</p><h1 id="page-heading" tabIndex={-1}>Ste prihlásený.</h1>
      <p className="auth-identity">{identity.email}</p>
      {googleNotice && <p className="auth-feedback" role="status">{googleNotice}</p>}
      <Link className="text-link" to="/ucet">Spravovať prihlasovacie metódy <span aria-hidden="true">→</span></Link>
      <nav className="account-links" aria-label="Časti vášho účtu">
        {areas.filter(area => identity.roles.includes(area.role)).map(area => <Link className="text-link" key={area.role} to={area.to}>{area.label}<span aria-hidden="true">→</span></Link>)}
      </nav>
      <p className="auth-note">Obsah zákazníckej, vodičskej a administrátorskej časti naďalej pripravujeme.</p>
      <button type="button" className="action action-secondary" onClick={() => { void session.logout(); }}>Odhlásiť sa</button>
    </section></div>;
  }

  return <div className="container auth-page">
    <section className="auth-panel" aria-labelledby="page-heading">
      <p className="eyebrow">TAXIDO / Váš účet</p><h1 id="page-heading" tabIndex={-1}>Prihláste sa.</h1>
      <p className="lead">Vstúpte do svojho účtu TAXIDO.</p>
      {issue && <p className="auth-feedback" role="alert">{issue}</p>}
      {googleNotice && <p className="auth-feedback" role="status">{googleNotice}</p>}
      {logoutPending ? <button className="action" disabled={busy} onClick={() => { void session.logout(); }}>{busy ? 'Odhlasujeme vás…' : 'Zopakovať odhlásenie'}</button> : <>
        <form className="auth-form" onSubmit={submit} noValidate aria-busy={busy}>
          <label htmlFor="login-email">Email
            <input ref={emailInput} id="login-email" name="email" type="email" autoComplete="username" autoCapitalize="none" spellCheck={false} maxLength={254} required readOnly={busy} aria-invalid={!!validation.email} aria-describedby={validation.email ? 'email-error' : undefined} />
          </label>
          {validation.email && <p className="field-error" id="email-error">{validation.email}</p>}
          <label htmlFor="login-password">Heslo
            <input ref={passwordInput} id="login-password" name="password" type="password" autoComplete="current-password" maxLength={128} required readOnly={busy} aria-invalid={!!validation.password} aria-describedby={validation.password ? 'password-error' : undefined} />
          </label>
          {validation.password && <p className="field-error" id="password-error">{validation.password}</p>}
          <button type="submit" className="action" disabled={busy}>{busy ? 'Overujeme prihlásenie…' : 'Prihlásiť sa'}<span aria-hidden="true">→</span></button>
        </form>
        <GoogleLoginButton disabled={busy} />
        {status === 'error' && <button type="button" className="text-button" onClick={() => { void session.bootstrap(); }}>Znovu overiť prihlásenie</button>}
        <p className="auth-note">Online objednávanie zatiaľ nie je spustené.</p>
        <Link className="text-link" to="/registracia">Registrácia · pripravujeme <span aria-hidden="true">→</span></Link>
      </>}
    </section>
    <aside className="auth-aside"><h2>Viac než len jazda.</h2><p>Prihlásenie je prvým krokom. Ďalšie funkcie TAXIDO pripravujeme postupne.</p><Link className="text-link" to="/">Späť na úvod <span aria-hidden="true">→</span></Link></aside>
  </div>;
}
