import { useEffect, useState } from "react";

export function OfferValidity({ validUntil, label }: { validUntil: number; label: string }) {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  const seconds = Math.max(0, Math.ceil((validUntil - now) / 1000));
  const minutes = Math.floor(seconds / 60);
  return <p className="small" role="timer" aria-live="off">{label} platí ešte {minutes > 0 ? `${minutes} min ` : ""}{seconds % 60} s.</p>;
}
