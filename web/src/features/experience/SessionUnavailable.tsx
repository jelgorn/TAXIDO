"use client";
import { session, sessionMessages } from "@/lib/api/session";

export function SessionUnavailable() {
  return <section className="panel">
    <p role="status">{sessionMessages.unavailable}</p>
    {!session.canRetryLogout() && <button className="btn" onClick={() => void session.retryUnavailable()}>Obnoviť pripojenie</button>}
  </section>;
}
