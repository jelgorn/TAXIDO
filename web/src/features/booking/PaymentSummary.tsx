import {useEffect,useState} from 'react';
import {useExperience} from '../experience/ExperienceProvider';
import {session} from '../../lib/api/session';
import {paymentFrom,paymentLabels,type Payment,type PaymentMethod} from '../../lib/api/payments';
export function PaymentSummary(props:{bookingId:string;paymentMethod:PaymentMethod;grossTotal:number;currency:string}) {
 // shortcut: one read per displayed booking; batch summaries if list traffic becomes material.
 const {authSession}=useExperience();const [result,setResult]=useState<{binding:string;payment:Payment}|null>(null);const [attempt,setAttempt]=useState(0);
 const binding=authSession.generation+':'+authSession.identity?.accountId+':'+props.bookingId;
 const {bookingId,paymentMethod,grossTotal,currency}=props;
 useEffect(()=>{
  const abort=new AbortController();const generation=session.snapshot().generation;
  if(authSession.status!=='authenticated' || !authSession.identity?.roles.includes('CUSTOMER'))return;
  void session.get('/api/v1/bookings/'+bookingId+'/payment',abort.signal).then(value=>{
   const payment=paymentFrom(value,{bookingId,paymentMethod,grossTotal,currency});
   if(!abort.signal.aborted && session.snapshot().generation===generation)setResult({binding,payment});
  }).catch(()=>{if(!abort.signal.aborted)setResult(null);});
  return()=>abort.abort();
 },[binding,bookingId,paymentMethod,grossTotal,currency,attempt,authSession.status,authSession.identity]);
 const payment=result?.binding===binding?result.payment:null;
 return <div className="note" role="group" aria-label="Stav platby"><p>{payment?.mode==='DEMO'?'Prehľad jazdy a platby (DEMO)':'Prehľad jazdy a platby'}</p><p>{paymentMethod==='CARD'?'Karta (DEMO)':'Hotovosť'}</p>
  <p role="status">{payment?paymentLabels[payment.status]:'Stav platby zatiaľ nie je overený.'}</p>
  {payment && <><p>{new Intl.NumberFormat('sk-SK',{style:'currency',currency:payment.currency}).format(payment.amount)}</p>{payment.mode==='DEMO' && <p>DEMO · Bez skutočného prevodu peňazí. Simulácia nepotvrdzuje reálne prijatú úhradu.</p>}{payment.settledAt && <p>Demo potvrdenie: <time dateTime={payment.settledAt}>{new Date(payment.settledAt).toLocaleString('sk-SK')}</time></p>}</>}
  <button className="textbtn" type="button" onClick={()=>{setResult(null);setAttempt(v=>v+1);}}>Obnoviť stav platby</button>
 </div>;
}
