import { useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { publicAuthRequest } from '../shared/api/http';
import { registrationMessage, validEmail, verificationNotice } from '../features/auth/registration';

export function RegistrationPage() {
  const email = useRef<HTMLInputElement>(null);
  const password = useRef<HTMLInputElement>(null);
  const confirmation = useRef<HTMLInputElement>(null);
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [submitted, setSubmitted] = useState<{ email: string; requestedAt: number } | null>(null);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const address = email.current!.value.trim().toLowerCase();
    const proof = password.current!.value;
    if (!validEmail(address)) { setError('Zadajte platnú e-mailovú adresu.'); email.current!.focus(); return; }
    if (!proof.trim() || proof.length < 12 || proof.length > 128) { setError('Heslo musí mať 12 až 128 znakov.'); password.current!.focus(); return; }
    if (proof !== confirmation.current!.value) { setError('Heslá sa nezhodujú.'); confirmation.current!.focus(); return; }
    password.current!.value = ''; confirmation.current!.value = ''; setShow(false);
    setBusy(true); setError('');
    try {
      await publicAuthRequest('/auth/register', { body: { email: address, password: proof }, expectedStatus: 202 });
      setSubmitted({ email: address, requestedAt: Date.now() });
    } catch (failure) { setError(registrationMessage(failure)); }
    finally { setBusy(false); }
  }
  return <div className="container auth-page"><section className="auth-panel">
    <p className="eyebrow">TAXIDO / Nový účet</p><h1 id="page-heading" tabIndex={-1}>Vytvorte si účet.</h1>
    {submitted ? <><p className="auth-feedback" role="status">{verificationNotice}</p>
      <Link className="action" to="/overenie-emailu" state={submitted}>Pokračovať na overenie <span aria-hidden="true">→</span></Link></> : <>
      <p className="lead">Začnite svojou e-mailovou adresou.</p>
      {error && <p className="auth-feedback" role="alert">{error}</p>}
      <form className="auth-form" onSubmit={submit} noValidate aria-busy={busy}>
        <label htmlFor="register-email">E-mailová adresa<input ref={email} id="register-email" name="email" type="email" autoComplete="email" maxLength={254} required readOnly={busy} /></label>
        <label htmlFor="register-password">Heslo<input ref={password} id="register-password" name="password" type={show ? 'text' : 'password'} autoComplete="new-password" minLength={12} maxLength={128} required readOnly={busy} aria-describedby="password-policy" /></label>
        <p id="password-policy" className="field-hint">Použite 12 až 128 znakov.</p>
        <label htmlFor="register-confirmation">Potvrdenie hesla<input ref={confirmation} id="register-confirmation" name="confirmation" type={show ? 'text' : 'password'} autoComplete="new-password" maxLength={128} required readOnly={busy} /></label>
        <button type="button" className="text-button" aria-pressed={show} aria-controls="register-password register-confirmation" disabled={busy} onClick={() => setShow(!show)}>{show ? 'Skryť heslá' : 'Zobraziť heslá'}</button>
        <button className="action" type="submit" disabled={busy}>{busy ? 'Odosielame…' : 'Vytvoriť účet'}<span aria-hidden="true">→</span></button>
      </form></>}
    <Link className="text-link" to="/prihlasenie">Už máte účet? Prihláste sa <span aria-hidden="true">→</span></Link>
  </section><aside className="auth-aside"><h2>Váš prvý krok s TAXIDO.</h2><p>Účet aktivujete jednorazovým e-mailovým kódom. Po overení sa prihlásite svojím heslom.</p><p>Online objednávanie zatiaľ nie je spustené.</p></aside></div>;
}
