"use client";

import { Feedback } from "@/components/design/Feedback";
import { feedback } from "@/lib/feedback";

export default function ErrorPage({ retry }: { retry: () => void }) {
  return <section className="panel">
    <h1>Stránka je dočasne nedostupná</h1>
    <Feedback message={feedback.unexpected} urgent />
    <button className="btn" onClick={retry}>{feedback.unexpected.action}</button>
  </section>;
}
