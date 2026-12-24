"use client";
import {useState} from "react";
import Image from "next/image";
import { User } from "@phosphor-icons/react";
import type {RideDriver} from "../../lib/api/ride-detail-fields";
import {RatingStar} from "./StarRating";
export function RideParticipants({driver,vehicle}:{driver?:RideDriver;vehicle:{brand:string;model:string;registrationNumber:string;color?:string|null}}){
 const [failed,setFailed]=useState<string|null>(null),reference=driver?.profileImageReference;
 return <section className="ride-people" aria-label={driver?"Vodič a vozidlo":"Vozidlo vašej jazdy"}>
  {driver?<div className="detail-driver">
   <div className="avatar" aria-hidden="true">{reference&&reference!==failed?<Image unoptimized src={reference} alt="" width={48} height={48} onError={()=>setFailed(reference)} />:<User size={24} />}</div>
   <div className="ride-driver-identity"><h2>{driver.displayName||"Priradený vodič"}</h2>
    {driver.ratingCount>0&&driver.ratingAverage!==null?<p className="ride-driver-rating"><span><RatingStar /><strong>{driver.ratingAverage.toLocaleString("sk-SK",{minimumFractionDigits:1,maximumFractionDigits:2})}</strong><span className="sr-only"> z 5</span></span><small>{driver.ratingCount} {driver.ratingCount===1?"hodnotenie":driver.ratingCount<5?"hodnotenia":"hodnotení"}</small></p>:<p className="ride-driver-unrated">Zatiaľ bez hodnotení</p>}
   </div>
  </div>:<h2>Vozidlo vašej jazdy</h2>}
  <div className="ride-driver-vehicle">
   <span className="vehicle-registration" role="img" aria-label={`Evidenčné číslo vozidla ${vehicle.registrationNumber}`}><span className="ride-plate-country" aria-hidden="true">SK</span><strong>{vehicle.registrationNumber}</strong></span>
   <p><strong>{vehicle.brand} {vehicle.model}</strong>{vehicle.color&&<small>{vehicle.color}</small>}</p>
  </div>
 </section>;
}
