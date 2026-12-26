import {useEffect,useState,useSyncExternalStore} from 'react';
import {useExperience} from '../experience/ExperienceProvider';
import {session} from '../../lib/api/session';
import {paymentFrom,paymentLabel,paymentOpen,type Payment} from '../../lib/api/payments';
import {customerRealtime} from "./customer-realtime";
import {supportMail} from '../../lib/support';
const noSubscription = () => () => {};
const revision = () => customerRealtime?.snapshot().revision ?? 0;
const serverRevision = () => 0;
const retryFirst=5_000,retryMax=60_000;
type Props = {bookingId:string;bookingStatus:string;grossTotal:number;currency:string;refresh?:number};
type Result = {owner:string;binding:string;payment:Payment|null;failures:number};
export function PaymentSummary(props:Props) {
 return usePaymentSummary(props).summary;
}
export function usePaymentSummary(props:Props, compact = false) {
 // shortcut: one read per displayed booking; batch summaries if list traffic becomes material.
 const {authSession}=useExperience();const [result,setResult]=useState<Result|null>(null);const [attempt,setAttempt]=useState(0);
 const realtimeRevision=useSyncExternalStore(customerRealtime?.subscribe ?? noSubscription,revision,serverRevision);
 const {bookingId,bookingStatus,grossTotal,currency,refresh=0}=props;
 const owner=authSession.generation+':'+authSession.identity?.accountId+':'+bookingId;
 const binding=owner+':'+realtimeRevision+':'+bookingStatus+':'+refresh;
 const {generation,identity,status:sessionStatus}=authSession;
 useEffect(()=>{
  const abort=new AbortController();
  if(sessionStatus!=='authenticated' || !identity?.roles.includes('CUSTOMER'))return;
  const current=()=>!abort.signal.aborted && session.snapshot().generation===generation;
  void session.get('/api/v1/bookings/'+bookingId+'/payment',abort.signal,false,identity.accountId).then(value=>{
   const payment=paymentFrom(value,{bookingId,grossTotal,currency});
   if(current())setResult({owner,binding,payment,failures:0});
  }).catch(()=>{
   // A failed read never replaces the last confirmed state of this booking.
   if(current())setResult(last=>({owner,binding,payment:last?.owner===owner?last.payment:null,failures:last?.owner===owner?last.failures+1:1}));
  });
  return()=>abort.abort();
 },[owner,binding,bookingId,grossTotal,currency,attempt,generation,identity,sessionStatus]);
 useEffect(()=>{
  if(!result || result.owner!==owner || !result.failures && !(result.payment && paymentOpen(result.payment,bookingStatus)))return;
  const read=()=>{if(document.visibilityState==='visible')setAttempt(v=>v+1);};
  const timer=setTimeout(read,Math.min(retryMax,retryFirst*2**Math.min(result.failures,4)));
  document.addEventListener('visibilitychange',read);window.addEventListener('online',read);
  return()=>{clearTimeout(timer);document.removeEventListener('visibilitychange',read);window.removeEventListener('online',read);};
 },[result,owner,bookingStatus]);
 const known=result?.owner===owner?result:null;
 const payment=known?.payment ?? null;
 const status=payment?paymentLabel(payment,bookingStatus):known?'Platbu sa nepodarilo načítať.':'Načítavame platbu…';
 const summary = <div className="payment-compact" role="group" aria-label="Stav platby">
  {!compact && <p>Platba kartou</p>}
  <p role="status">{payment?.mode==='DEMO' && <span className="payment-badge">DEMO · </span>}{payment?.environment==='SANDBOX' && <span className="payment-badge">SANDBOX · </span>}{status}</p>
  {payment?.review==='PENDING' && <p className="small">Sumu máte na karte iba rezervovanú. Výsledok uvidíte tu. Aplikáciu môžete ďalej používať.</p>}
  {payment?.review && <p><a className="textbtn" href={supportMail(`TAXIDO – platba za jazdu ${bookingId}`, `Číslo jazdy: ${bookingId}\n\n`)}>Napísať podpore</a></p>}
  {payment && !!known?.failures && <p className="small">Posledný potvrdený stav. Aktualizujeme ho automaticky.</p>}
  {(payment || !compact) && <details><summary>{compact ? "Platba kartou" : "Podrobnosti platby"}</summary>
   {payment?.mode==='DEMO' && <p>Ukážka bez skutočnej úhrady.</p>}
   {payment?.environment==='SANDBOX' && <p>Testovacia platba bez skutočného prevodu peňazí.</p>}
   {payment?.status==='AUTHORIZED' && <p>Suma je na karte iba rezervovaná, zatiaľ nebola strhnutá.</p>}
   {payment?.settledAt && ['CAPTURED','REFUNDED','DEMO_SUCCEEDED'].includes(payment.status) && <p><time dateTime={payment.settledAt}>{new Date(payment.settledAt).toLocaleString('sk-SK')}</time></p>}
  </details>}</div>;
 return {summary, authorized: payment?.mode === "GOPAY" && payment.status === "AUTHORIZED", loading: !known};
}
