import { useEffect, useRef, useState, type ReactNode } from "react";
import type { FeedbackMessage, FeedbackPlacement, FeedbackTone } from "../../lib/feedback";

export function Feedback({ children, message, tone = "info", placement = "banner", urgent = false, id, className, action }: {
  children?: ReactNode;
  message?: FeedbackMessage;
  tone?: FeedbackTone;
  placement?: Exclude<FeedbackPlacement, "dialog">;
  urgent?: boolean;
  id?: string;
  className?: string;
  action?: { label: string; run: () => void };
}) {
  const resolvedTone = message?.tone ?? tone;
  const resolvedPlacement = message?.placement ?? placement;
  const [visible, setVisible] = useState(true);
  useEffect(() => {
    if (resolvedPlacement !== "toast") return;
    const timer = setTimeout(() => setVisible(false), 3000);
    return () => clearTimeout(timer);
  }, [resolvedPlacement]);
  if (resolvedPlacement === "toast" && !visible) return null;
  const Element = action ? "div" : "p";
  const role = urgent ? "alert" : resolvedPlacement === "field" ? undefined : "status";
  return <Element id={id} role={action ? undefined : role}
    className={["feedback", className].filter(Boolean).join(" ")} data-tone={resolvedTone} data-placement={resolvedPlacement}>
    {resolvedTone !== "info" && <span className="feedback-icon" aria-hidden="true" />}
    {action ? <div className="feedback-content"><p role={role}>{children ?? message?.text}</p>
      <button type="button" className="textbtn" onClick={event => { if (event.detail <= 1) action.run(); }}>{action.label}</button></div> : children ?? message?.text}
  </Element>;
}

export function FeedbackDialog({ label, descriptionId, children, onCancel, className }: {
  label: string;
  descriptionId?: string;
  children: ReactNode;
  onCancel: () => void;
  className?: string;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    const trigger = document.activeElement;
    dialog.showModal();
    return () => {
      dialog.close();
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus();
    };
  }, []);
  return <dialog ref={ref} aria-label={label} aria-describedby={descriptionId} aria-modal="true"
    className={["feedback-dialog", className].filter(Boolean).join(" ")}
    onCancel={event => { event.preventDefault(); onCancel(); }}>{children}</dialog>;
}
