import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { useAuth } from '../auth/AuthProvider';
import { ApiError } from '../../shared/api/http';
import { emptyProfile, getProfile, needsProfileReview, profileBody, profileKeys, profileMessage, saveProfile, validateProfile, type CustomerProfile, type ProfileFields } from './api';

const labels = { firstName: 'Meno', lastName: 'Priezvisko', phoneNumber: 'Telefón', preferredLanguage: 'Jazyk' };
const reviewNotice = 'Uloženie sme automaticky nezopakovali. Zobrazujeme aktuálny stav zo servera. Skontrolujte údaje pred ďalšou úpravou.';

export function ProfilePage() {
  const { session, identity } = useAuth();
  const accountId = identity!.accountId;
  const [profile, setProfile] = useState<CustomerProfile | null>(null);
  const [fields, setFields] = useState<ProfileFields>({ ...emptyProfile });
  const [phase, setPhase] = useState<'loading' | 'ready' | 'saving' | 'error'>('loading');
  const [errors, setErrors] = useState<Partial<Record<keyof ProfileFields, string>>>({});
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [stale, setStale] = useState(false);
  const [reload, setReload] = useState(0);
  const controller = useRef<AbortController | null>(null);
  const channel = useRef<BroadcastChannel | null>(null);
  const feedback = useRef<HTMLParagraphElement>(null);
  const form = useRef<HTMLFormElement>(null);

  useEffect(() => {
    const request = new AbortController();
    controller.current = request;
    void getProfile(session, accountId, request.signal).then(value => {
      if (request.signal.aborted) return;
      setProfile(value); setFields(value ?? { ...emptyProfile }); setPhase('ready');
      if (needsProfileReview(session)) setNotice(reviewNotice);
    }).catch(failure => {
      if (!request.signal.aborted) { setError(profileMessage(failure)); setPhase('error'); }
    });
    return () => request.abort();
  }, [session, accountId, reload]);

  useEffect(() => {
    if (typeof BroadcastChannel === 'undefined') return;
    const changes = new BroadcastChannel('taxido-profile');
    channel.current = changes;
    changes.onmessage = event => { if (event.data === 'changed') setStale(true); };
    return () => { changes.close(); channel.current = null; };
  }, []);

  useEffect(() => {
    const visible = () => { if (!document.hidden) void session.bootstrap(); };
    document.addEventListener('visibilitychange', visible);
    return () => document.removeEventListener('visibilitychange', visible);
  }, [session]);

  useEffect(() => { if (error) feedback.current?.focus(); }, [error]);

  function load() {
    setPhase('loading'); setError(''); setNotice(''); setErrors({}); setStale(false);
    setProfile(null); setFields({ ...emptyProfile }); setReload(value => value + 1);
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (phase !== 'ready' || stale) return;
    const validation = validateProfile(fields);
    setErrors(validation); setError(''); setNotice('');
    const firstError = profileKeys.find(key => validation[key]);
    if (firstError) { form.current?.querySelector<HTMLElement>(`[name="${firstError}"]`)?.focus(); return; }
    if (profile && !Object.keys(profileBody(fields, profile)).length) { setNotice('Údaje sa nezmenili.'); return; }
    const request = controller.current!;
    setPhase('saving');
    try {
      const value = await saveProfile(session, accountId, fields, profile, request.signal);
      if (request.signal.aborted) return;
      setProfile(value); setFields(value); setPhase('ready');
      setNotice(profile ? 'Zmeny profilu sú uložené.' : 'Profil je pripravený. Zobrazujeme údaje uložené na serveri.');
      channel.current?.postMessage('changed');
    } catch (failure) {
      if (request.signal.aborted) return;
      const message = profileMessage(failure);
      // Definitive input/permission rejection keeps the form; ambiguous outcomes require a fresh read.
      if (failure instanceof ApiError && [400, 403].includes(failure.status)) {
        setError(message); setPhase('ready'); return;
      }
      setPhase('loading'); setProfile(null); setFields({ ...emptyProfile });
      try {
        const value = await getProfile(session, accountId, request.signal);
        if (request.signal.aborted) return;
        setProfile(value); setFields(value ?? { ...emptyProfile }); setPhase('ready');
        setError(message); setNotice(reviewNotice);
      } catch (readFailure) {
        if (!request.signal.aborted) { setError(`${message} ${profileMessage(readFailure)}`); setPhase('error'); }
      }
    }
  }

  const busy = phase === 'loading' || phase === 'saving';
  return <div className="container auth-page profile-page">
    <section className="auth-panel" aria-labelledby="page-heading" aria-busy={busy}>
      <p className="eyebrow">TAXIDO / Zákaznícky profil</p>
      <h1 id="page-heading" tabIndex={-1}>Váš profil</h1>
      <p className="lead">{phase === 'loading' ? 'Načítavame vaše údaje.' : profile ? 'Vaše kontaktné údaje na jednom mieste.' : 'Doplňte údaje pre svoje budúce jazdy.'}</p>
      <div className="profile-email"><span className="small-label">Prihlasovací e-mail</span><p>{identity!.email}</p><p className="field-hint">E-mail spravuje váš prihlasovací účet.</p></div>
      {error && <p ref={feedback} className="auth-feedback" role="alert" tabIndex={-1}>{error}</p>}
      {notice && <p className="auth-feedback" role="status">{notice}</p>}
      {stale && <p className="auth-feedback" role="status">Profil bol uložený v inej karte. Načítajte aktuálne údaje; rozpracované zmeny sa tým nahradia.</p>}
      {phase === 'loading' ? <p className="auth-note" role="status">Načítavame profil…</p> : phase === 'error' ? <button className="action action-secondary" onClick={load}>Načítať aktuálny stav</button> : <>
        <form ref={form} className="auth-form" onSubmit={submit} noValidate aria-label={profile ? 'Úprava profilu' : 'Vytvorenie profilu'}>
          {profileKeys.map(key => <div className="profile-field" key={key}>
            <label htmlFor={`profile-${key}`}>{labels[key]}</label>{key === 'preferredLanguage'
              ? <select id={`profile-${key}`} name={key} value={fields[key]} disabled={busy || stale} required aria-invalid={!!errors[key]} aria-describedby={errors[key] ? `${key}-error` : 'language-hint'} onChange={event => setFields({ ...fields, [key]: event.target.value })}><option value="sk">Slovenčina</option><option value="en">English</option></select>
              : <input id={`profile-${key}`} name={key} type={key === 'phoneNumber' ? 'tel' : 'text'} autoComplete={key === 'firstName' ? 'given-name' : key === 'lastName' ? 'family-name' : 'tel'} maxLength={key === 'phoneNumber' ? 16 : 100} required readOnly={busy || stale} value={fields[key]} aria-invalid={!!errors[key]} aria-describedby={[key === 'phoneNumber' ? 'phone-hint' : '', errors[key] ? `${key}-error` : ''].filter(Boolean).join(' ') || undefined} onChange={event => setFields({ ...fields, [key]: event.target.value })} />}
            {key === 'phoneNumber' && <p className="field-hint" id="phone-hint">S predvoľbou krajiny, napr. +421905123456.</p>}
            {key === 'preferredLanguage' && <p className="field-hint" id="language-hint">Preferovaný jazyk komunikácie.</p>}
            {errors[key] && <p className="field-error" id={`${key}-error`}>{errors[key]}</p>}
          </div>)}
          <button type="submit" className="action" disabled={busy || stale}>{phase === 'saving' ? 'Ukladáme profil…' : profile ? 'Uložiť zmeny' : 'Vytvoriť profil'}<span aria-hidden="true">→</span></button>
        </form>
        <button type="button" className="text-button" disabled={busy} onClick={load}>Načítať aktuálne údaje</button>
      </>}
      <Link className="text-link" to="/ucet">Správa prihlásenia <span aria-hidden="true">→</span></Link>
    </section>
    <aside className="auth-aside"><p className="eyebrow">Pripravení na cestu</p><h2>Začína sa to vami.</h2><p>Meno a telefón pomôžu pri komunikácii o vašej jazde. Svoje údaje si môžete kedykoľvek upraviť.</p><p className="auth-note">Online objednávanie pripravujeme postupne. Vytvorenie profilu ešte neobjedná jazdu.</p><Link className="text-link" to="/">Späť na úvod <span aria-hidden="true">→</span></Link></aside>
  </div>;
}
