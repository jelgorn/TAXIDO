"use client";
import { Feedback } from "@/components/design/Feedback";
import {useId,useRef,useState} from "react";
import type {RatingState} from "./booking-detail";
// Rounded star artwork and keyboard interaction adapted from the supplied MagicPath prototype.
const star = 'M22.24 5.57Q24 2 25.76 5.57L30.36 14.9Q30.8 15.8 31.8 15.95L42.1 17.45Q46 18.02 43.17 20.78L35.72 28.04Q35 28.74 35.17 29.74L36.93 40Q37.6 43.9 34.1 42.05L24.9 37.21Q24 36.74 23.1 37.21L13.9 42.05Q10.4 43.9 11.07 40L12.83 29.74Q13 28.74 12.28 28.04L4.83 20.78Q2 18.02 5.9 17.45L16.2 15.95Q17.2 15.8 17.64 14.9Z';
export function RatingStar() {
  const fill = 'rating-star-' + useId().replace(/[^a-zA-Z0-9_-]/g, '');
  return <svg viewBox="0 0 48 48" aria-hidden="true">
    <defs><linearGradient id={fill} x1="0" y1="0" x2=".6" y2="1"><stop stopColor="var(--brand)" /><stop offset="1" stopColor="var(--brand)" /></linearGradient></defs>
    <path className="ride-rating-star-base" d={star} />
    <g className="ride-rating-star-fill">
      <path d={star} fill={'url(#' + fill + ')'} />
      <path className="ride-rating-star-edge" d={star} />
      <path className="ride-rating-star-glint" d="m16 19 4.1-.7L24 10.4" />
    </g>
  </svg>;
}

export function StarRating({value,onChange,disabled=false}:{value:number;onChange:(stars:number)=>void;disabled?:boolean}){
 const [hover,setHover]=useState(0),group=useRef<HTMLDivElement>(null),id=useId();
 const highlighted=hover||value;
 return <div className="ride-rating-control">
  <div className="ride-rating-stars" role="radiogroup" aria-label="Hodnotenie vodiča" aria-describedby={id} aria-disabled={disabled} ref={group}
   onPointerLeave={()=>setHover(0)} onKeyDown={event=>{
    if(disabled)return;
    const delta:Record<string,number>={ArrowRight:1,ArrowUp:1,ArrowLeft:-1,ArrowDown:-1};
    if(!(event.key in delta)&&event.key!=="Home"&&event.key!=="End")return;
    event.preventDefault();const next=event.key==="Home"?1:event.key==="End"?5:((value||1)-1+delta[event.key]+5)%5+1;
    setHover(0);onChange(next);group.current?.querySelectorAll<HTMLButtonElement>('[role="radio"]')[next-1]?.focus();
   }}>
   {[1,2,3,4,5].map(n=><button type="button" role="radio" aria-label={`${n} z 5 hviezdičiek`} aria-checked={value===n} tabIndex={(value||1)===n?0:-1} disabled={disabled} key={n}
    data-filled={n<=(disabled?value:highlighted)} onPointerMove={event=>{if(!disabled&&event.pointerType==="mouse")setHover(n);}} onClick={()=>{setHover(0);onChange(n);}}><RatingStar /></button>)}
  </div>
  <p className="ride-rating-value" id={id}>{value?`${value} z 5`:"Vyberte počet hviezdičiek"}</p>
 </div>;
}
export function RideRating({rating,status,busy,stale,onSubmit}:{rating?:number;status:RatingState;busy:boolean;stale:boolean;onSubmit:(stars:number)=>Promise<void>}){
 const [selected,setSelected]=useState(0);
 const message=status==="sending"?"Odosielame hodnotenie…":status==="error"?"Hodnotenie sa nepodarilo uložiť. Skúste to znova.":status==="uncertain"?"Výsledok hodnotenia sa zatiaľ nepodarilo overiť. Obnovte stav jazdy.":"";
 return <section className="ride-rating-panel" aria-label="Vaše hodnotenie vodiča" aria-busy={status==="sending"}>
  <h2>{rating?"Ďakujeme za hodnotenie":"Ako hodnotíte vodiča?"}</h2>
  <StarRating value={rating??selected} onChange={setSelected} disabled={busy||stale||rating!==undefined} />
  {rating?<p className="ride-rating-saved" role="status">Vaše hodnotenie: {rating} / 5</p>:<>
   <button type="button" className="btn" disabled={!selected||busy||stale} onClick={event=>{if(event.detail<=1)void onSubmit(selected);}}>{status==="sending"?"Odosielame hodnotenie…":status==="error"?"Skúsiť odoslať znova":"Odoslať hodnotenie"}</button>
   {message && <Feedback className="ride-rating-message" tone={status === "error" ? "error" : status === "uncertain" ? "warning" : "info"}>{message}</Feedback>}
  </>}
 </section>;
}
