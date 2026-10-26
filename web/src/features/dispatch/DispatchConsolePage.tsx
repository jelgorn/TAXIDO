import { useCallback, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { QueuePanel } from './QueuePanel';
import { CandidatePanel } from './CandidatePanel';
import { OfferConfirmation } from './OfferConfirmation';
import { RecoveryPanel } from './RecoveryPanel';
import type { OfferIntent } from './api';
import './dispatch.css';

export function DispatchConsolePage() {
  const { session } = useAuth();
  const [denied, setDenied] = useState(''), [bookingId, setBookingId] = useState(''), [intent, setIntent] = useState<OfferIntent | null>(null), [locked, setLocked] = useState(false), [revision, setRevision] = useState(0);
  const onDenied = useCallback((message: string) => { setDenied(message); }, []);
  const onChanged = useCallback(() => { setRevision(value => value + 1); setIntent(null); }, []);
  const onCancel = useCallback(() => setIntent(null), []);
  return <div className="container dispatch-page"><div className="page-intro"><p className="eyebrow">TAXIDO / ADMIN</p><h1 id="page-heading" tabIndex={-1}>Dispečing</h1><p className="lead">Interná diagnostická, testovacia a núdzová konzola. Cieľový systém bude vodičov vyhľadávať a oslovovať automaticky v samostatnej backendovej etape.</p></div>
    {denied ? <section className="dispatch-panel"><p role="alert">{denied} Citlivý obsah bol odpojený.</p><button className="action" onClick={() => { void session.bootstrap(); }}>Overiť prihlásenie a oprávnenia</button></section> : <>
      <div className="dispatch-columns"><QueuePanel key={`queue:${revision}`} selected={bookingId} onSelect={id => { setBookingId(id); setIntent(null); }} onDenied={onDenied} />
        {bookingId ? <CandidatePanel key={`${bookingId}:${revision}`} bookingId={bookingId} locked={locked} onChoose={value => { if (!locked) setIntent(value); }} onDenied={onDenied} /> : <section className="dispatch-panel"><h2>Kandidáti</h2><p>Najprv vyberte čakajúcu objednávku.</p></section>}
      </div>
      <OfferConfirmation intent={intent} onCancel={onCancel} onDenied={onDenied} onChanged={onChanged} onLocked={setLocked} />
      <RecoveryPanel onDenied={onDenied} onChanged={onChanged} />
    </>}
  </div>;
}
