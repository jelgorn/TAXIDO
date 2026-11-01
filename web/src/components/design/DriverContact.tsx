import { useId, useRef, useState } from "react";
function ContactIcon({ type }: { type: "call" | "message" }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
      {type === "call" ? (
        <path
          d="m7 3 3 5-2 2c1 3 3 5 6 6l2-2 5 3c0 3-2 4-4 4C10 20 4 14 3 7c0-2 1-4 4-4Z"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinejoin="round"
        />
      ) : (
        <path
          d="M5 4h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H9l-6 3V6a2 2 0 0 1 2-2Zm2 5h10M7 13h7"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      )}
    </svg>
  );
}
export function DriverContact() {
  const [panel, setPanel] = useState<"call" | "message" | null>(null),
    [message, setMessage] = useState(""),
    [preview, setPreview] = useState("");
  const id = useId(),
    call = useRef<HTMLButtonElement>(null),
    chat = useRef<HTMLButtonElement>(null),
    heading = useRef<HTMLHeadingElement>(null),
    input = useRef<HTMLTextAreaElement>(null);
  function open(next: "call" | "message") {
    setPanel(panel === next ? null : next);
    setTimeout(() => {
      if (next === "message") input.current?.focus();
      else heading.current?.focus();
    }, 0);
  }
  function close() {
    const prev = panel;
    setPanel(null);
    (prev === "call" ? call : chat).current?.focus();
  }
  return (
    <section className="driver-contact" aria-label="Kontakt vodiča">
      <div className="contact-actions">
        <button
          ref={call}
          type="button"
          className={"contact-button " + (panel === "call" ? "selected" : "")}
          onClick={() => open("call")}
          aria-expanded={panel === "call"}
          aria-controls={id + "-panel"}
        >
          <ContactIcon type="call" />
          <span>Zavolať vodičovi</span>
        </button>
        <button
          ref={chat}
          type="button"
          className={
            "contact-button " + (panel === "message" ? "selected" : "")
          }
          onClick={() => open("message")}
          aria-expanded={panel === "message"}
          aria-controls={id + "-panel"}
        >
          <ContactIcon type="message" />
          <span>Správa</span>
        </button>
      </div>
      <p className="contact-caption">Kontakt na Martina · ukážka komunikácie</p>
      {panel && (
        <div
          className="contact-panel"
          id={id + "-panel"}
          onKeyDown={(e) => {
            if (e.key === "Escape") {
              e.preventDefault();
              close();
            }
          }}
        >
          <div className="contact-panel-heading">
            <h3 ref={heading} tabIndex={-1}>
              {panel === "call" ? "Zavolať Martinovi" : "Správa pre Martina"}
            </h3>
            <button
              type="button"
              className="contact-close"
              aria-label="Zavrieť kontakt vodiča"
              onClick={close}
            >
              ×
            </button>
          </div>
          {panel === "call" ? (
            <>
              <div className="call-summary">
                <span className="call-avatar">
                  <ContactIcon type="call" />
                </span>
                <div>
                  <b>Martin K.</b>
                  <small>Vodič vašej jazdy</small>
                </div>
              </div>
              <p>
                Volanie v tomto prototype nie je pripojené. Telefónne číslo
                vodiča zatiaľ nie je dostupné.
              </p>
              <p className="contact-info">Žiadny hovor sa nezačal.</p>
            </>
          ) : (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                if (message.trim()) {
                  setPreview(message.trim());
                  setMessage("");
                  input.current?.focus();
                }
              }}
            >
              <p>Vyberte rýchlu odpoveď alebo napíšte vlastnú správu.</p>
              <div className="quick-messages">
                {["Som pri hlavnom vstupe.", "Hneď prídem."].map((text) => (
                  <button
                    type="button"
                    key={text}
                    onClick={() => {
                      setMessage(text);
                      input.current?.focus();
                    }}
                  >
                    {text}
                  </button>
                ))}
              </div>
              <label className="message-field">
                <span>Vaša správa</span>
                <textarea
                  ref={input}
                  required
                  maxLength={500}
                  value={message}
                  onChange={(e) => setMessage(e.target.value)}
                  placeholder="Napíšte vodičovi…"
                  rows={3}
                />
              </label>
              <div className="message-count">{message.length}/500</div>
              <button
                type="submit"
                className="btn wide"
                disabled={!message.trim()}
              >
                Zobraziť ukážku správy <span aria-hidden="true">→</span>
              </button>
              <p className="contact-info">
                Ukážka · správy sa vodičovi neodosielajú.
              </p>
              {preview && (
                <div className="message-preview" role="status">
                  <b>Ukážka vašej správy</b>
                  <p>{preview}</p>
                  <small>Neodoslané · prototyp</small>
                </div>
              )}
            </form>
          )}
        </div>
      )}
    </section>
  );
}
