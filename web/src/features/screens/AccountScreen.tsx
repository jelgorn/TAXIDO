"use client";
import { useEffect, useState, useSyncExternalStore } from "react";
import { ArrowRight } from "@phosphor-icons/react";
import { apiMessage } from "@/lib/api/client";
import { CustomerProfileStore, initialProfile } from "@/lib/api/customer-profile";
import { session, sessionMessages } from "@/lib/api/session";
import { Feedback } from "@/components/design/Feedback";
import { useExperience } from "@/features/experience/ExperienceProvider";
export function AccountScreen() {
  const {
    authSession,
    backendEnabled,
    setLogged,
    email,
    notice,
    setNotice,
    accountTab,
    setAccountTab,
    setAuthNext,
    setAuth,
    go,
  } = useExperience();
  const [profileStore] = useState(() => new CustomerProfileStore());
  const profile = useSyncExternalStore(profileStore.subscribe, profileStore.snapshot, () => initialProfile);
  useEffect(() => backendEnabled ? profileStore.connect() : undefined, [backendEnabled, profileStore]);
  const disabled = backendEnabled && !["ready", "missing", "saved", "invalid"].includes(profile.status);
  const profileField = (field: "firstName" | "lastName" | "phoneNumber") => backendEnabled ? {
    value: profile.draft[field], onChange: (e: React.ChangeEvent<HTMLInputElement>) => profileStore.edit(field, e.target.value), disabled,
  } : {};
  if (backendEnabled && authSession.status !== "authenticated") return (
    <section className="panel" role="status">
      <p>{sessionMessages[authSession.status]}</p>
      <button className="btn account-sign-in" disabled={["loading", "refreshing", "logging-out"].includes(authSession.status)} onClick={() => go("auth")}>Prihlásenie</button>
      {authSession.status === "unavailable" && (session.canRetryLogout()
        ? <button className="textbtn" onClick={() => void session.logout().catch(() => setNotice("Odhlásenie sa nepodarilo potvrdiť. Skúste to znova."))}>Zopakovať odhlásenie</button>
        : <button className="textbtn" onClick={() => void session.retryUnavailable()}>Obnoviť pripojenie</button>)}
      {notice && <p>{notice}</p>}
    </section>
  );
  return (
    <div className="accountgrid">
      <aside className="sidemenu">
        {["Osobné údaje", "Kontaktné údaje", "Nastavenia", "Odhlásenie"].map(
          (v) => (
            <button
              key={v}
              className={accountTab === v ? "active" : ""}
              aria-pressed={accountTab === v}
              onClick={() => {
                setAccountTab(v);
                setNotice("");
              }}
            >
              {v}
            </button>
          ),
        )}
      </aside>
      <section className="panel">
        <h2>{accountTab}</h2>
        {backendEnabled && profile.message && <Feedback tone={profile.status === "error" ? "error" : "info"}>{profile.message}</Feedback>}
        {backendEnabled && ["error", "uncertain"].includes(profile.status) && <button className="textbtn" onClick={() => void profileStore.load()}>Znova načítať profil</button>}
        {accountTab === "Odhlásenie" ? (
          <>
            <p className="sub">{backendEnabled ? "Chcete sa odhlásiť?" : "Chcete sa odhlásiť z ukážkového účtu?"}</p>
            <button
              className="btn sectiongap"
              onClick={async () => {
                setLogged(false);
                if (process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true") {
                  try {
                    await session.logout();
                  } catch (error) {
                    setNotice(apiMessage(error));
                    return;
                  }
                }
                setAuthNext("account");
                setAuth("login");
                go("auth");
              }}
            >
              Odhlásiť sa <ArrowRight size={20} weight="bold" aria-hidden="true" />
            </button>
          </>
        ) : accountTab === "Nastavenia" ? (
          <>
            <label className="field">
              <span>{backendEnabled ? "Preferovaný jazyk" : "Jazyk aplikácie"}</span>
              <select {...(backendEnabled ? { value: profile.draft.preferredLanguage, disabled, onChange: (e: React.ChangeEvent<HTMLSelectElement>) => profileStore.edit("preferredLanguage", e.target.value) } : {})}>
                <option value="sk">Slovenčina</option>
                <option value="en">English</option>
              </select>
            </label>
            {backendEnabled ? <p className="small sectiongap">Na server sa ukladá preferovaný jazyk. Rozhranie zostáva v slovenčine. Nastavenia upozornení a noviniek zatiaľ nie sú dostupné.</p> : <>
            <label className="toggle">
              <span>Upozornenia o jazde</span>
              <input type="checkbox" defaultChecked />
            </label>
            <label className="toggle">
              <span>Novinky a ponuky</span>
              <input type="checkbox" />
            </label>
            </>}
            <button
              className="btn sectiongap"
              disabled={disabled}
              onClick={() =>
                backendEnabled ? void profileStore.save() : setNotice("Nastavenia sú zmenené len v tomto náhľade.")
              }
            >
              Uložiť nastavenia
            </button>
          </>
        ) : (
          <form
            noValidate={backendEnabled}
            onSubmit={(e) => {
              e.preventDefault();
              if (backendEnabled) { void profileStore.save(); return; }
              setNotice(
                "Zmeny sú pripravené v prototype. Žiadne údaje sa neuložili na server.",
              );
            }}
          >
            <div className="driverblock">
              <div className="avatar">VÚ</div>
              <div>
                <b>Váš účet</b>
                <p>{backendEnabled ? authSession.identity?.email : "Ukážkový profil cestujúceho"}</p>
                {backendEnabled && <p>{authSession.identity?.roles.join(", ")}</p>}
              </div>
            </div>
            <div className="line" />
            {accountTab === "Osobné údaje" ? (
              <>
                <div className="formgrid">
                  <label className="field">
                    <span>Meno</span>
                    <input
                      required
                      placeholder="Vaše meno"
                      autoComplete="given-name"
                      maxLength={100}
                      {...profileField("firstName")}
                    />
                  </label>
                  <label className="field">
                    <span>Priezvisko</span>
                    <input
                      required
                      placeholder="Vaše priezvisko"
                      autoComplete="family-name"
                      maxLength={100}
                      {...profileField("lastName")}
                    />
                  </label>
                </div>
                <p className="small sectiongap">
                  Tieto údaje pomáhajú vodičovi rozpoznať cestujúceho.
                </p>
              </>
            ) : (
              <>
                <label className="field">
                  <span>Email</span>
                  <input
                    type="email"
                    required
                    {...(backendEnabled ? { value: authSession.identity?.email ?? "" } : { defaultValue: email })}
                    readOnly={backendEnabled}
                    placeholder="vas@email.sk"
                  />
                </label>
                <label className="field">
                  <span>Telefónne číslo</span>
                  <input type="tel" required placeholder="+421" autoComplete="tel" {...profileField("phoneNumber")} />
                </label>
                <button
                  type="button"
                  className="textbtn"
                  onClick={() => {
                    setAuth("reset");
                    go("auth");
                  }}
                >
                  Zmeniť heslo <ArrowRight size={20} weight="bold" aria-hidden="true" />
                </button>
              </>
            )}
            <button type="submit" className="btn sectiongap" disabled={disabled}>
              Uložiť zmeny <ArrowRight size={20} weight="bold" aria-hidden="true" />
            </button>
          </form>
        )}
        {notice && (
          <p className="status" role="status">
            {notice}
          </p>
        )}
      </section>
    </div>
  );
}
