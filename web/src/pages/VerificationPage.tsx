import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useLocation } from 'react-router';
import { publicAuthRequest } from '../shared/api/http';
import { registrationMessage, validEmail, verificationNotice } from '../features/auth/registration';

export function VerificationPage() {
  const location = useLocation();
  const context: unknown = location.state;
  const [email, setEmail] = useState(() => typeof context === 'object' && context !== null && 'email' in context && typeof context.email === 'string' ? context.email : '');
  const [until, setUntil] = useState(() => typeof context === 'object' && context !== null && 'requestedAt' in context && typeof context.requestedAt === 'number' ? Math.min(context.requestedAt, Date.now()) + 60000 : 0);
  const [now, setNow] = useState(Date.now);
  const [code, setCode] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [verified, setVerified] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => { const timer = window.setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(timer); }, []);
  const remaining = Math.max(0, Math.ceil((until - now) / 1000));
  async function send(resend: boolean) {
    const address = email.trim().toLowerCase();
    if (!validEmail(address)) { setError('Zadajte platnú e-mailovú adresu použitú pri registrácii.'); return; }
    if (!resend && !/^[0-9]{6}$/.test(code)) { setError('Zadajte všetkých šesť číslic kódu.'); input.current?.focus(); return; }
    setBusy(true); setError(''); setNotice('');
    const proof = code; setCode('');
    try {
      if (resend) {
        await publicAuthRequest('/auth/verification/resend', { body: { email: address }, expectedStatus: 202 });
        const requestedAt = Date.now(); setNow(requestedAt); setUntil(requestedAt + 60000); setNotice(verificationNotice);
      } else {
        await publicAuthRequest('/auth/verify-email', { body: { email: address, code: proof }, expectedStatus: 204 });
        setVerified(true);
      }
    } catch (failure) { setError(registrationMessage(failure)); input.current?.focus(); }
    finally { setBusy(false); }
  }
  function submit(event: FormEvent<HTMLFormElement>) { event.preventDefault(); void send(false); }
  return <div className="container auth-page"><section className="auth-panel">
    <p className="eyebrow">TAXIDO / Overenie adresy</p><h1 id="page-heading" tabIndex={-1}>Overte svoj e-mail</h1>
    {verified ? <><p className="auth-feedback" role="status">E-mail bol úspešne overený. Teraz sa môžete prihlásiť.</p><Link className="action" to="/prihlasenie">Prejsť na prihlásenie <span aria-hidden="true">→</span></Link></> : <>
      <p className="auth-note">Zadajte adresu z registrácie a šesťmiestny kód zo správy TAXIDO. Kód platí 10 minút od vydania.</p>
      {error && <p className="auth-feedback" role="alert">{error}</p>}
      {notice && <p className="auth-feedback" role="status">{notice}</p>}
      <form className="auth-form" onSubmit={submit} noValidate aria-busy={busy}>
        <label htmlFor="verification-email">E-mailová adresa<input id="verification-email" name="email" type="email" autoComplete="email" maxLength={254} value={email} onChange={event => { setEmail(event.target.value); setCode(''); setUntil(0); }} required readOnly={busy} aria-describedby="email-correction" /></label>
        <p className="field-hint" id="email-correction">Adresu môžete opraviť. Ak sa po obnovení stránky stratila, zadajte ju znova.</p>
        <label htmlFor="verification-code">Overovací kód</label>
        <div className="otp-control">
          <input ref={input} id="verification-code" className="otp-input" name="code" type="text" inputMode="numeric" autoComplete="one-time-code" maxLength={6} pattern="[0-9]{6}" value={code} onChange={event => setCode(event.target.value.replace(/\D/g, '').slice(0, 6))}
            onPaste={event => { event.preventDefault(); setCode(event.clipboardData.getData('text').replace(/\D/g, '').slice(0, 6)); }} required readOnly={busy} aria-describedby="code-help" />
          <div className="otp-digits" aria-hidden="true">{Array.from({ length: 6 }, (_, i) => <span key={i}>{code[i] || '·'}</span>)}</div>
        </div>
        <p className="field-hint" id="code-help">Môžete vložiť celý kód naraz. Jeho platnosť overuje server.</p>
        <button className="action" type="submit" disabled={busy}>{busy ? 'Spracúvame…' : 'Overiť e-mail'}<span aria-hidden="true">→</span></button>
      </form>
      <button type="button" className="text-button" disabled={busy || remaining > 0} onClick={() => { void send(true); }}>{remaining > 0 ? `Požiadať o nový kód o ${remaining} s` : 'Odoslať nový kód'}</button>
      <p className="auth-note">Nová požiadavka je možná najskôr po 60 sekundách. Server uplatňuje aj hodinové limity. Pri novom kóde použite najnovšiu správu.</p>
    </>}
    <Link className="text-link" to="/registracia">Späť na registráciu <span aria-hidden="true">→</span></Link>
  </section></div>;
}
