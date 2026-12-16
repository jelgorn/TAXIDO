import { session } from "@/lib/api/session";
import { validResetPassword } from "@/lib/api/password-policy";
import { spring, apiMessage } from "@/lib/api/client";
import Image from "next/image";
const authIllustration = "/assets/ae743fe6bce56b17ec76f2b8.png";
import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";
function GoogleMark() {
  return (
    <svg width="20" height="20" viewBox="0 0 48 48" aria-hidden="true">
      <path
        fill="#4285F4"
        d="M43.6 24.5c0-1.5-.1-2.8-.4-4.2H24v8h11c-.5 2.6-2 4.8-4.1 6.3v5.2h6.6c3.9-3.6 6.1-8.9 6.1-15.3Z"
      />
      <path
        fill="#34A853"
        d="M24 44c5.5 0 10.1-1.8 13.5-4.9l-6.6-5.2c-1.8 1.2-4.1 2-6.9 2-5.3 0-9.9-3.6-11.5-8.5H5.7v5.3C9.1 39.4 16 44 24 44Z"
      />
      <path
        fill="#FBBC05"
        d="M12.5 27.4a12 12 0 0 1 0-6.8v-5.3H5.7a20 20 0 0 0 0 17.4l6.8-5.3Z"
      />
      <path
        fill="#EA4335"
        d="M24 12.1c3 0 5.7 1 7.8 3l5.8-5.8A19.5 19.5 0 0 0 24 4C16 4 9.1 8.6 5.7 15.3l6.8 5.3c1.6-4.9 6.2-8.5 11.5-8.5Z"
      />
    </svg>
  );
}
type Props = {
  mode: string;
  setMode: (m: string) => void;
  email: string;
  setEmail: (s: string) => void;
  onSuccess: () => void;
  onLogin?: (email: string, password: string) => Promise<void>;
  onBack: () => void;
  onLegal: () => void;
};
type AuthNotice = { kind: "success" | "error" | "info"; message: string };
export function AuthPanel({
  mode,
  setMode,
  email,
  setEmail,
  onSuccess,
  onLogin = (email, password) => session.login(email, password),
  onBack,
  onLegal,
}: Props) {
  const [googleOpen, setGoogleOpen] = useState(false),
    [notice, setNotice] = useState<AuthNotice | null>(null),
    [showPassword, setShowPassword] = useState(false),
    [password, setPassword] = useState(""),
    [confirm, setConfirm] = useState(""),
    [touched, setTouched] = useState(false),
    [confirmTouched, setConfirmTouched] = useState(false),
    [attempted, setAttempted] = useState(false);
  const passwordInput = useRef<HTMLInputElement>(null),
    confirmInput = useRef<HTMLInputElement>(null);
  const backendEnabled = process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true";
  const [pending, setPending] = useState(false);
  const resetToken = useRef("");
  const [invalidLink, setInvalidLink] = useState(false);
  useEffect(() => {
    if (mode !== "newpass") return;
    const fragment = new URLSearchParams(window.location.hash.slice(1));
    const query = new URLSearchParams(window.location.search);
    // Legacy query links remain usable; remove credentials from the visible URL immediately.
    const incoming = fragment.get("token") ?? query.get("token");
    if (incoming !== null) {
      resetToken.current = /^[A-Za-z0-9_-]{43}$/.test(incoming) ? incoming : "";
      window.history.replaceState(null, "", window.location.pathname);
    }
    setInvalidLink(!resetToken.current);
  }, [mode]);
  const standard = mode === "login" || mode === "register";
  const creating = mode === "register" || mode === "newpass";
  const rules = [
    {
      text: "Aspoň 12 znakov",
      met: Array.from(password).length >= 12,
    },
    {
      text: "Malé písmeno",
      met: /\p{Ll}/u.test(password),
    },
    {
      text: "Veľké písmeno",
      met: /\p{Lu}/u.test(password),
    },
    {
      text: "Číslo",
      met: /\p{Nd}/u.test(password),
    },
    {
      text: "Špeciálny znak",
      met: /[^\p{L}\p{N}\s]/u.test(password),
    },
  ];
  if (mode === "newpass") rules.splice(0, rules.length,
    { text: "12–128 znakov", met: validResetPassword(password) });
  const count = rules.filter((r) => r.met).length,
    valid = count === rules.length,
    matches = confirm !== "" && password === confirm;
  const passwordError = creating && (touched || attempted) && !valid;
  const confirmError = creating && (confirmTouched || attempted) && !matches;
  const resetNoticeKind = invalidLink ? "error" : notice?.kind;
  function switchMode(m: string) {
    if (m !== "newpass") resetToken.current = "";
    setMode(m);
    setNotice(null);
    setShowPassword(false);
    setPassword("");
    setConfirm("");
    setTouched(false);
    setConfirmTouched(false);
    setAttempted(false);
  }
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setAttempted(true);
    setNotice(null);
    if (creating && !valid) {
      passwordInput.current?.focus();
      return;
    }
    if (creating && !matches) {
      confirmInput.current?.focus();
      return;
    }
    if (backendEnabled) {
      if (pending) return;
      setPending(true);
      try {
        if (mode === "login") {
          await onLogin(email, password);
          setPassword("");
          onSuccess();
        } else if (mode === "register") {
          await spring.register(email, password);
          switchMode("verify");
          setNotice({ kind: "info", message: "Ak je registrácia dostupná, pošleme vám overovací email." });
        } else if (mode === "verify") {
          const code = new FormData(e.currentTarget).get("code");
          await spring.verifyEmail(email, String(code ?? ""));
          switchMode("login");
          setNotice({ kind: "success", message: "Email bol overený. Teraz sa môžete prihlásiť." });
        } else if (mode === "reset") {
          await spring.requestPasswordReset(email);
          setNotice({ kind: "info", message: "Ak je obnova účtu dostupná, pošleme vám email s odkazom na obnovu." });
        } else {
          await spring.confirmPasswordReset(
            resetToken.current,
            password,
          );
          resetToken.current = "";
          switchMode("login");
          setNotice({ kind: "success", message: "Heslo bolo zmenené. Prihláste sa novým heslom." });
        }
      } catch (error) {
        setNotice({ kind: "error", message: apiMessage(error) });
        if (mode === "login") setPassword("");
      } finally {
        setPending(false);
      }
      return;
    }
    if (mode === "login" || mode === "verify") onSuccess();
    else if (mode === "register") switchMode("verify");
    else if (mode === "reset") {
      switchMode("newpass");
      setNotice({ kind: "info", message: "Ukážka obnovy je pripravená. Žiadny email sa neodoslal." });
    } else {
      switchMode("login");
      setNotice({ kind: "info", message: "Ukážka obnovy hesla je dokončená." });
    }
  }
  return (
    <>
      <div className="auth auth-stable">
        <div className="auth-image auth-illustration">
          <Image
            src={authIllustration}
            alt="3D ilustrácia auta na trase cez Bratislavu v jemných slivkových farbách"
            width={1024}
            height={1536}
            decoding="async"
          />
        </div>
        <section className="auth-form">
          <div className="auth-heading">
            <h1>
              {standard ? (
                <>
                  Vaša jazda <span>začína tu.</span>
                </>
              ) : mode === "verify" ? (
                "Overte svoj účet."
              ) : mode === "newpass" ? (
                "Nastavte nové heslo."
              ) : (
                "Zabudli ste heslo?"
              )}
            </h1>
            {!standard && <p className="sub">
              {mode === "verify" ? "Zadajte šesťmiestny overovací kód." : "Obnovte prístup k svojmu účtu."}
            </p>}
          </div>
          {standard && (
            <div
              className="tabs auth-tabs"
              role="tablist"
              aria-label="Prístup k účtu"
            >
              {[
                ["login", "Prihlásenie"],
                ["register", "Registrácia"],
              ].map(([v, l]) => (
                <button
                  key={v}
                  id={"tab-" + v}
                  role="tab"
                  aria-selected={mode === v}
                  aria-controls="auth-content"
                  className={mode === v ? "active" : ""}
                  onClick={() => switchMode(v)}
                >
                  {l}
                </button>
              ))}
            </div>
          )}
          <div
            className="auth-form-area"
            id="auth-content"
            role={standard ? "tabpanel" : undefined}
            aria-labelledby={standard ? "tab-" + mode : undefined}
          >
            {mode === "newpass" && resetNoticeKind && <p className={`status auth-status-${resetNoticeKind}`} role="status">
              {invalidLink && "Odkaz je neplatný, použitý alebo expirovaný. "}
              <button type="button" className="textbtn" onClick={() => { resetToken.current = ""; switchMode("reset"); }}>Vyžiadať nový odkaz</button>
            </p>}
            <form
              key={mode}
              onSubmit={submit}
              onInvalid={() => setAttempted(true)}
            >
              <div className="auth-fields">
                {mode === "register" && !backendEnabled && (
                  <label className="field">
                    <span>Meno a priezvisko</span>
                    <input
                      required
                      autoComplete="name"
                      placeholder="Vaše meno"
                    />
                  </label>
                )}
                {(!["verify", "newpass"].includes(mode) ||
                  (backendEnabled && mode === "verify")) && (
                  <label className="field">
                    <span>Emailová adresa</span>
                    <input
                      required
                      type="email"
                      autoComplete="email"
                      placeholder="vas@email.sk"
                      value={email}
                      onChange={(e) => setEmail(e.target.value)}
                    />
                  </label>
                )}
                {["login", "register", "newpass"].includes(mode) && (
                  <>
                    <label
                      className={
                        "field password-field " +
                        (passwordError ? "has-error" : "")
                      }
                    >
                      <span>{mode === "newpass" ? "Nové heslo" : "Heslo"}</span>
                      <div>
                        <input
                          ref={passwordInput}
                          aria-label={
                            mode === "newpass" ? "Nové heslo" : "Heslo"
                          }
                          required
                          type={showPassword ? "text" : "password"}
                          value={password}
                          onChange={(e) => setPassword(e.target.value)}
                          onBlur={() => setTouched(true)}
                          aria-invalid={passwordError || undefined}
                          aria-describedby={
                            creating
                              ? "password-requirements" +
                                (passwordError ? " password-error" : "")
                              : undefined
                          }
                          maxLength={128}
                          autoComplete={
                            mode === "login"
                              ? "current-password"
                              : "new-password"
                          }
                          placeholder={
                            creating ? "Vytvorte si heslo" : "Vaše heslo"
                          }
                        />
                        <button
                          type="button"
                          aria-label={
                            showPassword ? "Skryť heslo" : "Zobraziť heslo"
                          }
                          aria-pressed={showPassword}
                          onClick={() => setShowPassword(!showPassword)}
                        >
                          {showPassword ? "Skryť" : "Ukázať"}
                        </button>
                      </div>
                    </label>
                    {creating && (
                      <>
                        <div
                          className="password-rules"
                          id="password-requirements"
                        >
                          <div className="password-rules-head">
                            <b>
                              {valid
                                ? "✓ Požiadavky splnené"
                                : "Požiadavky na heslo"}
                            </b>
                            <span role="status" aria-live="polite">
                              {count} z 5 splnených
                            </span>
                          </div>
                          <div
                            className={
                              "password-meter " + (valid ? "complete" : "")
                            }
                            aria-hidden="true"
                          >
                            {rules.map((r, i) => (
                              <i
                                key={r.text}
                                className={i < count ? "met" : ""}
                              />
                            ))}
                          </div>
                          <ul>
                            {rules.map((r) => (
                              <li key={r.text} className={r.met ? "met" : ""}>
                                <span aria-hidden="true">
                                  {r.met ? "✓" : "·"}
                                </span>
                                <span className="sr-only">
                                  {r.met ? "Splnené: " : "Nesplnené: "}
                                </span>
                                {r.text}
                              </li>
                            ))}
                          </ul>
                          <p className="password-tip">
                            Použite jedinečné heslo, ideálne zo správcu hesiel.
                          </p>
                        </div>
                        {passwordError && (
                          <p
                            className="auth-error"
                            id="password-error"
                            role="alert"
                          >
                            Doplňte:{" "}
                            {rules
                              .filter((r) => !r.met)
                              .map((r) => r.text.toLocaleLowerCase("sk"))
                              .join(", ")}
                            .
                          </p>
                        )}
                        <label
                          className={
                            "field password-field " +
                            (confirmError ? "has-error" : "")
                          }
                        >
                          <span>Potvrdenie hesla</span>
                          <div>
                            <input
                              ref={confirmInput}
                              required
                              aria-label="Potvrdenie hesla"
                              type={showPassword ? "text" : "password"}
                              autoComplete="new-password"
                              placeholder="Zopakujte heslo"
                              value={confirm}
                              onChange={(e) => setConfirm(e.target.value)}
                              onBlur={() => setConfirmTouched(true)}
                              aria-invalid={confirmError || undefined}
                              aria-describedby={
                                confirmError
                                  ? "confirm-error"
                                  : matches
                                    ? "confirm-match"
                                    : undefined
                              }
                            />
                          </div>
                        </label>
                        {confirmError ? (
                          <p
                            className="auth-error"
                            id="confirm-error"
                            role="alert"
                          >
                            {confirm
                              ? "Heslá sa nezhodujú. Skontrolujte ich, prosím."
                              : "Zopakujte heslo pre kontrolu."}
                          </p>
                        ) : (
                          matches && (
                            <p className="auth-match" id="confirm-match">
                              ✓ Heslá sa zhodujú
                            </p>
                          )
                        )}
                      </>
                    )}
                  </>
                )}
                {mode === "login" && (
                  <div className="row auth-login-options">
                    {!backendEnabled ? <label className="check">
                      <input
                        type="checkbox"
                        disabled={backendEnabled}
                        title={
                          backendEnabled
                            ? "Platnosť cookie session určuje existujúci server."
                            : undefined
                        }
                      />
                      Zapamätať si ma
                    </label> : null}
                    <button
                      type="button"
                      className="textbtn"
                      onClick={() => switchMode("reset")}
                    >
                      Zabudli ste heslo?
                    </button>
                  </div>
                )}
                {mode === "register" && (backendEnabled ? <p className="small">Registrácia vytvára skutočný účet. Právne informácie čakajú na schválenie prevádzkovateľom. <button type="button" className="textbtn" onClick={onLegal}>Prečítať právne informácie</button></p> :
                  <label className="check auth-consent">
                    <input required type="checkbox" />
                    <span>
                      Súhlasím s{" "}
                      <button type="button" onClick={onLegal}>
                        podmienkami používania
                      </button>{" "}
                      a oboznámil/a som sa s ochranou osobných údajov.
                    </span>
                  </label>
                )}
                {mode === "verify" && (
                  <>
                    <label className="field">
                      <span>Overovací kód</span>
                      <input
                        name="code"
                        required
                        inputMode="numeric"
                        pattern="[0-9]{6}"
                        maxLength={6}
                        autoComplete="one-time-code"
                        placeholder="000000"
                      />
                    </label>
                    <p className="small">
                      {backendEnabled
                        ? "Zadajte platný šesťmiestny kód z overovacieho emailu."
                        : "V prototype môžete použiť ľubovoľných 6 číslic."}
                    </p>
                    <button
                      type="button"
                      className="textbtn"
                      onClick={async () => {
                        if (!backendEnabled) {
                          setNotice({ kind: "info", message: "Ukážka opätovného odoslania. Email sa neodoslal." });
                          return;
                        }
                        if (pending) return;
                        setPending(true);
                        try {
                          await spring.resendVerification(email);
                          setNotice({ kind: "info", message: "Ak je overenie dostupné, pošleme vám nový kód." });
                        } catch (error) {
                          setNotice({ kind: "error", message: apiMessage(error) });
                        } finally {
                          setPending(false);
                        }
                      }}
                    >
                      Poslať kód znova
                    </button>
                  </>
                )}
              </div>
              <button
                type="submit"
                disabled={pending}
                aria-busy={pending}
                className="btn wide auth-submit"
              >
                {
                  (
                    {
                      login: "Prihlásiť sa",
                      register: "Vytvoriť účet",
                      verify: "Overiť účet",
                      reset: "Obnoviť heslo",
                      newpass: "Uložiť nové heslo",
                    } as Record<string, string>
                  )[mode]
                }
                <span aria-hidden="true">→</span>
              </button>
            </form>
          </div>
          {standard && (
            <>
              <div className="auth-divider">
                <span>alebo pokračujte cez</span>
              </div>
              <button
                className="google-button"
                disabled={pending}
                onClick={async () => {
                  if (!backendEnabled) {
                    setGoogleOpen(true);
                    return;
                  }
                  setPending(true);
                  try {
                    window.location.assign(await spring.beginGoogle());
                  } catch (error) {
                    setNotice({ kind: "error", message: apiMessage(error) });
                    setPending(false);
                  }
                }}
              >
                <GoogleMark />
                Google
              </button>
            </>
          )}
          <div className="auth-notice" role="status">
            {notice && <p className={`status auth-status-${notice.kind}`}>{notice.message}</p>}
          </div>
          <p className="small auth-prototype-note">
            {backendEnabled
              ? "Prihlásenie zabezpečuje TAXIDO. Údaje sa odosielajú iba existujúcemu serveru."
              : "Ukážka prístupu k účtu. Nepoužívajte skutočné heslo."}
          </p>
          <div className="row auth-bottom">
            <button
              className="textbtn"
              onClick={standard ? onBack : () => switchMode("login")}
            >
              ← {standard ? "Späť k trase" : "Späť na prihlásenie"}
            </button>
            <button className="textbtn" onClick={onLegal}>
              Podmienky a súkromie
            </button>
          </div>
        </section>
      </div>
      {googleOpen && (
        <div className="google-overlay" onClick={() => setGoogleOpen(false)}>
          <section
            className="google-dialog"
            role="dialog"
            aria-modal="true"
            aria-labelledby="google-title"
            onClick={(e) => e.stopPropagation()}
            onKeyDown={(e) => {
              if (e.key === "Escape") setGoogleOpen(false);
            }}
          >
            <GoogleMark />
            <h2 id="google-title">Pokračovať cez Google</h2>
            <p className="sub">
              Ukážka prihlásenia do TAXIDO. Skutočné prepojenie s účtom Google
              zatiaľ nie je pripojené.
            </p>
            <div className="note">
              Po pokračovaní sa otvorí ukážkový účet bez zadávania údajov
              Google.
            </div>
            <button
              autoFocus
              className="btn wide"
              onClick={() => {
                setGoogleOpen(false);
                onSuccess();
              }}
            >
              Pokračovať v ukážke →
            </button>
            <button className="textbtn" onClick={() => setGoogleOpen(false)}>
              Zrušiť
            </button>
          </section>
        </div>
      )}
    </>
  );
}
