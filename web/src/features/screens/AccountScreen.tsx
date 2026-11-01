"use client";
import { spring, apiMessage } from "@/lib/api/client";
import { useExperience } from "@/features/experience/ExperienceProvider";
export function AccountScreen() {
  const {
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
  return (
    <div className="accountgrid">
      <aside className="sidemenu">
        {["Osobné údaje", "Kontaktné údaje", "Nastavenia", "Odhlásenie"].map(
          (v) => (
            <button
              key={v}
              className={accountTab === v ? "active" : ""}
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
        {accountTab === "Odhlásenie" ? (
          <>
            <p className="sub">Chcete sa odhlásiť z ukážkového účtu?</p>
            <button
              className="btn sectiongap"
              onClick={async () => {
                setLogged(false);
                if (process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true") {
                  try {
                    await spring.logout();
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
              Odhlásiť sa →
            </button>
          </>
        ) : accountTab === "Nastavenia" ? (
          <>
            <label className="field">
              <span>Jazyk aplikácie</span>
              <select>
                <option>Slovenčina</option>
                <option>English</option>
              </select>
            </label>
            <label className="toggle">
              <span>Upozornenia o jazde</span>
              <input type="checkbox" defaultChecked />
            </label>
            <label className="toggle">
              <span>Novinky a ponuky</span>
              <input type="checkbox" />
            </label>
            <button
              className="btn sectiongap"
              onClick={() =>
                setNotice("Nastavenia sú zmenené len v tomto náhľade.")
              }
            >
              Uložiť nastavenia
            </button>
          </>
        ) : (
          <form
            onSubmit={(e) => {
              e.preventDefault();
              setNotice(
                "Zmeny sú pripravené v prototype. Žiadne údaje sa neuložili na server.",
              );
            }}
          >
            <div className="driverblock">
              <div className="avatar">VÚ</div>
              <div>
                <b>Váš účet</b>
                <p>Ukážkový profil cestujúceho</p>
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
                    />
                  </label>
                  <label className="field">
                    <span>Priezvisko</span>
                    <input
                      required
                      placeholder="Vaše priezvisko"
                      autoComplete="family-name"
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
                    defaultValue={email}
                    placeholder="vas@email.sk"
                  />
                </label>
                <label className="field">
                  <span>Telefónne číslo</span>
                  <input type="tel" required placeholder="+421" />
                </label>
                <button
                  type="button"
                  className="textbtn"
                  onClick={() => {
                    setAuth("reset");
                    go("auth");
                  }}
                >
                  Zmeniť heslo →
                </button>
              </>
            )}
            <button type="submit" className="btn sectiongap">
              Uložiť zmeny →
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
