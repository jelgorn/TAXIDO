import {useEffect,useState,useSyncExternalStore} from 'react';
import {useExperience} from '../experience/ExperienceProvider';
import {session} from '../../lib/api/session';
import {CardPaymentMethod} from "@/components/design/CardPaymentMethod";
import {paymentFrom,paymentLabels,type Payment,type PaymentMethod} from '../../lib/api/payments';
import {customerRealtime} from "./customer-realtime";
const noSubscription = () => () => {};
const revision = () => customerRealtime?.snapshot().revision ?? 0;
const serverRevision = () => 0;
export function PaymentSummary(props:{bookingId:string;paymentMethod:PaymentMethod;grossTotal:number;currency:string;compact?:boolean}) {
 // shortcut: one read per displayed booking; batch summaries if list traffic becomes material.
 const {authSession}=useExperience();const [result,setResult]=useState<{binding:string;payment:Payment|null}|null>(null);const [attempt,setAttempt]=useState(0);
 const realtimeRevision=useSyncExternalStore(customerRealtime?.subscribe ?? noSubscription,revision,serverRevision);
 const binding=authSession.generation+':'+authSession.identity?.accountId+':'+props.bookingId+':'+realtimeRevision;
 const {bookingId,paymentMethod,grossTotal,currency}=props;
 const {generation,identity,status:sessionStatus}=authSession;
 useEffect(()=>{
  const abort=new AbortController();
  if(sessionStatus!=='authenticated' || !identity?.roles.includes('CUSTOMER'))return;
  void session.get('/api/v1/bookings/'+bookingId+'/payment',abort.signal,false,identity.accountId).then(value=>{
   const payment=paymentFrom(value,{bookingId,paymentMethod,grossTotal,currency});
   if(!abort.signal.aborted && session.snapshot().generation===generation)setResult({binding,payment});
  }).catch(()=>{if(!abort.signal.aborted && session.snapshot().generation===generation)setResult({binding,payment:null});});
  return()=>abort.abort();
 },[binding,bookingId,paymentMethod,grossTotal,currency,attempt,generation,identity,sessionStatus,realtimeRevision]);
 const payment=result?.binding===binding?result.payment:null;
 const status=payment?paymentLabels[payment.status]:result?.binding===binding?'Platbu sa nepodarilo načítať.':'Načítavame platbu…';
 if(props.compact)return <div className="payment-compact" role="group" aria-label="Stav platby">
  <p>{paymentMethod==='CARD'?'Platba kartou':'Hotovosť'}</p>
  <p role="status">{payment?.mode==='DEMO' && <span className="payment-badge">DEMO · </span>}{payment?.environment==='SANDBOX' && <span className="payment-badge">SANDBOX · </span>}{status}</p>
  <details><summary>Podrobnosti platby</summary>
   {payment?.mode==='DEMO' && <p>Ukážka bez skutočnej úhrady.</p>}
   {payment?.environment==='SANDBOX' && <p>Testovacia platba bez skutočného prevodu peňazí.</p>}
   <button className="textbtn" type="button" onClick={()=>{setResult(null);setAttempt(v=>v+1);}}>Obnoviť stav platby</button>
  </details></div>;
 return <div className="payment-summary" role="group" aria-label="Stav platby">
  {paymentMethod==='CARD'?<CardPaymentMethod />:<p>Hotovosť</p>}
  <p role="status">{status}</p>
  {payment && <>{payment.mode==='DEMO' && <p className="payment-badge">Demo · bez skutočnej úhrady.</p>}{payment.environment==='SANDBOX' && <p className="payment-badge">Sandbox · bez skutočnej úhrady.</p>}{payment.settledAt && <p className="small">{payment.status==='REFUNDED'?'Vrátené':payment.mode==='DEMO'?'Ukážkový záznam':'Zaúčtované'} <time dateTime={payment.settledAt}>{new Date(payment.settledAt).toLocaleString('sk-SK')}</time></p>}</>}
  <button className="textbtn" type="button" onClick={()=>{setResult(null);setAttempt(v=>v+1);}}>Obnoviť stav platby</button>
 </div>;
}
