"use client";
import { Feedback } from "@/components/design/Feedback";
import { session, sessionMessages } from "@/lib/api/session";

export function SessionUnavailable() {
  return <section className="panel">
    <Feedback tone="error">{sessionMessages.unavailable}</Feedback>
    {!session.canRetryLogout() && <button className="btn" onClick={() => void session.retryUnavailable()}>Obnoviť pripojenie</button>}
  </section>;
}
