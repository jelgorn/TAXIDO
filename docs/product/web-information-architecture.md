# TAXIDO 1.0 – Web information architecture

Dátum: 25. 10. 2026. Etapa 4B. **Stav: UX návrh a bezpečná príprava; implementácia blokovaná nezmeržovaným PR #3.** Žiadna aplikácia, branch, commit, push ani PR týmto dokumentom nevzniká.

## Podklady a nadradené rozhodnutia

Preštudované podklady: [legacy inventár](legacy-feature-inventory.md), [API gap analýza](frontend-api-gap-analysis.md), [MVP roadmapa](frontend-mvp-roadmap.md), [cieľová architektúra](../migration/target-architecture.md) a [backend README](../../backend/README.md). Technický a vizuálny návrh dopĺňa [web design foundation](web-design-foundation.md).

Zadanie etapy 4B nahrádza skoršie odporúčania na vizuálne znovupoužitie z etapy 4A: zachováva sa iba názov TAXIDO. Staré logo, žltá paleta, ikonky, grafika, obrazovky ani navigácia sa neportujú. Logo, symbol, brand font, paleta a finálny marketingový štýl zostávajú neschválené. Historické reporty zostávajú nezmenené.

Referenčný princíp moderných taxi platforiem je oddelenie informácií o službe od objednávania a od pracovných zón. Nepreberajú sa konkurenčné assety, fonty, texty ani presné rozloženia.

## Git vstupná brána

Overené 25. 10. 2026 o 16:52 CET (Europe/Bratislava), read-only cez Git a GitHub CLI:

| Kontrola | Zistenie |
|---|---|
| [PR #3](https://github.com/jelgorn/TAXIDO/pull/3) | `OPEN`, `mergedAt: null`, `mergeCommit: null` |
| Aktuálny checkout | `ci/backend-validation` |
| HEAD a head PR #3 | `c76e55e3a1b39ecafd44760aac2b6f29bbe3cc62` |
| Lokálny `main`, `origin/main`, vzdialený `refs/heads/main` | `1cd67942f2db63e982d9a53d49ffc4909a72a873` |
| Vstupný working tree | Tri untracked reporty v `docs/product/`; žiadne tracked úpravy |

Podľa výslovnej podmienky zadania sa `feature/web-foundation` pred merge nevytvára. Povolená príprava teraz vytvára iba dva UX dokumenty. Nevytvára sa alternatívna vetva z PR head, worktree, scaffold ani lockfile. PR sa automaticky nemerguje.

Po merge znovu overiť GitHub `MERGED` a aktuálny remote `main`, zachovať všetky necommitnuté dokumenty, aktualizovať lokálny `main` iba fast-forward a až potom vytvoriť presne `feature/web-foundation`. Pri kolízii s necommitnutými súbormi zastaviť Git krok a súbory zachovať; nepoužiť reset, clean, automatický stash ani prepis reportov. Nové zadanie má pri názve vetvy prednosť pred starším `codex/web-foundation` v roadmape.

## Používateľské zámery a pravdivosť produktu

Verejný návštevník má pochopiť zámer služby, nájsť objednávací vstup a zistiť aktuálny stav. Budúci zákazník si objedná jazdu a číta vlastné údaje. Vodič pracuje s vlastnými ponukami a aktívnou jazdou. ADMIN zabezpečuje prevádzku. Jeden React klient používa existujúce REST API; backend rozhoduje o identite, oprávneniach, cene a stave jazdy.

Foundation nepredstiera otvorenú taxislužbu. Neuvádza mestá, počty, recenzie, vozidlá, ETA, tarify ani garancie. Oznámenie „Online objednávanie zatiaľ nie je spustené“ je viditeľné pri vstupnej akcii aj na `/jazda`. Kliknutie na CTA iba otvorí existujúci shell; nič neobjedná.

## Sitemap a routy

Všetky cesty patria do jednej aplikácie. PUBLIC/CUSTOMER/DRIVER/ADMIN sú layoutové skupiny, nie štyri buildy. Nasledujúca tabuľka je plán implementácie po uvoľnení Git brány; dnes routy ešte neexistujú.

| Oblasť | Cesta | Foundation po merge | Neskorší obsah a závislosť |
|---|---|---|---|
| PUBLIC | `/` | Homepage s pravdivým stavom a CTA | Schválený marketingový obsah a brand |
| PUBLIC | `/jazda` | `RideShellPage`, neaktívna trasa a mapová oblasť | I05 editor; I06 quote; I07 booking |
| PUBLIC | `/pre-vodicov` | Informačná stránka so stavom pripravovanej zóny | Onboarding a M2/M3; bez sľubov príjmu |
| PUBLIC | `/ako-to-funguje` | Vysvetlenie budúceho postupu a aktuálneho obmedzenia | Produktové spresnenie pri aktivácii |
| PUBLIC | `/prihlasenie` | Oznámenie „Prihlásenie pripravujeme“, bez credential formulára | I02 skutočný cookie login |
| PUBLIC | `/registracia` | Oznámenie „Registráciu pripravujeme“, bez zberu údajov | I03 register a serverové email overenie |
| CUSTOMER | `/moje-jazdy` | Neprístupný obsahový shell; žiadne jazdy ani API volanie | I02 a I08/I09 owner-scoped discovery |
| CUSTOMER | `/jazdy/:bookingId` | Neprístupný shell detailu, bez zobrazenia údajného booking stavu | I02 a I07 owner detail |
| CUSTOMER | `/ucet` | Neprístupný shell účtu, bez profilu alebo editácie | I02 a I04 profil |
| DRIVER | `/vodic` | Informačný shell nepripravenej vodičskej zóny | I02, I12 a I17 |
| DRIVER | `/vodic/ponuky` | Shell bez zoznamu a bez tvrdenia „žiadne ponuky“ | I17 reálne ponuky |
| DRIVER | `/vodic/aktivna-jazda` | Shell bez lifecycle tlačidiel | I18 autorizovaný active booking |
| ADMIN | `/admin` | Shell bez dashboardu, metrík a dát | I02 a schválená ADMIN navigácia |
| ADMIN | `/admin/dispecing` | Shell bez queue, kandidátov a priraďovania | I13/I14/I16 |
| Spoločné | neznáma cesta | 404 stránka s návratom na `/` | Bez redirectu na vymyslenú jazdu |

```text
PUBLIC /                    CUSTOMER                 DRIVER                   ADMIN
├─ jazda                    ├─ moje-jazdy             ├─ vodic                 ├─ admin
├─ pre-vodicov              ├─ jazdy/:bookingId       │  ├─ ponuky             │  └─ dispecing
├─ ako-to-funguje           └─ ucet                   │  └─ aktivna-jazda
├─ prihlasenie
└─ registracia
```

Foundation pri priamom otvorení neverejnej URL zobrazí iba statickú informáciu o neprístupnej časti a návrat na homepage. Nebude tvoriť úspešnú session, rolu, demo účet alebo falošnú 401 zo servera. Samotný layout nie je bezpečnostný guard. I02 pridá skutočný session bootstrap a role guards pred prvým načítaním chránených dát. Server zostáva rozhodujúcou autorizačnou hranicou. Existujú iba roly CUSTOMER, DRIVER, ADMIN; fleet membership nie je ďalšia globálna rola.

## Navigačné pravidlá

Desktop header: textový odkaz TAXIDO na `/`, odkazy „Ako to funguje“ a „Pre vodičov“, sekundárne „Prihlásenie“ a hlavné „Objednať jazdu“ na `/jazda`. Bez admin/driver/customer menu pred overenou session. Registrácia je dostupná z prihlasovacieho shellu a pätičky s jasným stavom. Aktívny odkaz má textové/typografické odlíšenie aj `aria-current="page"`.

Mobile: wordmark, viditeľná primárna akcia a tlačidlo „Menu“ s aspoň 44 × 44 px ovládaním. Pod 1024 px sa úplná navigácia rozbalí v toku dokumentu pod headerom. Pri 320 px môže byť CTA v druhom riadku, stále pred hero obsahom. Žiadny celoobrazovkový overlay, scroll lock ani focus trap.

Menu button používa `aria-expanded` a `aria-controls`; zatvorený obsah nie je focusovateľný. Escape zatvorí menu a vráti focus na spúšťač. Výber odkazu menu zatvorí, zmena routy posunie focus na hlavný nadpis. Pri prechode do desktop režimu sa mobilný stav zatvorí. Tab/Shift+Tab idú prirodzene po viditeľnom DOM, bez `role="menu"` pre bežnú navigáciu. Kliknutie na aktívnu cestu tiež menu zatvorí.

Každá stránka má skip link „Preskočiť na obsah“, jeden `main`, jeden H1, hierarchické nadpisy a výstižný document title. Pri navigácii sa stránka posunie hore; browser back/forward zachová primerané obnovenie scrollu cez router. Žiadne automatické prepínanie podľa user-agentu.

Pätička: TAXIDO ako text, odkazy na existujúce verejné routy a krátke „Službu pripravujeme“. Žiadne vymyslené firemné údaje, kontakty, právne odkazy na prázdne stránky, sociálne siete alebo obchodné podmienky. Právny obsah je samostatná podmienka pred reálnym zberom údajov a spustením služby.

## Homepage: obsah a wireframe

Pracovný headline: **„Vaša cesta sa začína tu.“** Podnadpis: „Pripravujeme TAXIDO, taxi platformu pre Slovensko. Online objednávanie zatiaľ nie je spustené.“ CTA: **„Objednať jazdu“** → `/jazda`. Vedľajší textový odkaz: „Ako bude TAXIDO fungovať“ → `/ako-to-funguje`.

Desktop od 1024 px:

```text
┌────────────────── obsah max. 1200 px ──────────────────┐
│ TAXIDO       Ako to funguje  Pre vodičov  Prihlásenie CTA│
├────────────────────────────────────────────────────────┤
│                                                        │
│ Vaša cesta sa            Plánovaný postup               │
│ začína tu.               Vyberiete trasu                │
│ Pravdivý stav služby     Skontrolujete serverovú cenu   │
│ [Objednať jazdu]         Potvrdíte objednávku            │
│ Ako bude fungovať       (informačný obsah, bez výsledkov)│
│                                                        │
├────────────────────────────────────────────────────────┤
│ Ako bude prebiehať objednávka                           │
│ Vertikálny zoznam krokov + stručné vysvetlenie obmedzenia│
├────────────────────────────────────────────────────────┤
│ Jazdíte ako vodič?                                      │
│ Vodičskú časť pripravujeme. [Informácie pre vodičov]     │
├────────────────────────────────────────────────────────┤
│ TAXIDO        verejné odkazy        Službu pripravujeme  │
└────────────────────────────────────────────────────────┘
```

Hero je otvorená asymetrická dvojkolóna približne 7 : 5, s ľavým zarovnaním, výrazným nadpisom a samostatným informačným panelom napravo. Panel vysvetľuje plánovaný tok, nie falošný screenshot formulára, živú mapu alebo dostupnosť. Pod ním fungovanie tvorí číslovaný sémantický zoznam v jednom spoločnom priestore; vodičský blok je široká pokojná plocha. Nevzniká rad troch identických feature kariet.

Mobile 320–767 px:

```text
┌──────────────────────────┐
│ TAXIDO             Menu  │
│ [Objednať jazdu]         │
│ rozbalená navigácia      │  iba po otvorení
├──────────────────────────┤
│ Vaša cesta sa začína tu. │
│ Stav služby              │
│ [Objednať jazdu]         │
│ Ako bude fungovať        │
│ Plánovaný postup         │
├──────────────────────────┤
│ Vysvetlenie fungovania   │
│ kroky vo vertikálnom toku│
├──────────────────────────┤
│ Informácie pre vodičov   │
├──────────────────────────┤
│ Pätička, odkazy pod sebou│
└──────────────────────────┘
```

Medzi 768 a 1023 px zostáva jednoduchý header s menu. Hero môže používať dve kolóny iba pri zachovaní čitateľnosti; objednávací shell zostáva jednokolónový. Žiadny povinný fullscreen hero, automatický carousel ani fixný spodný CTA prekrývajúci obsah.

## `/jazda`: foundation a cieľový tok

Nad obsahom: H1 „Objednať jazdu“ a statická informácia **„Online objednávanie pripravujeme. Na tejto stránke zatiaľ nemožno získať cenu ani objednať jazdu.“** Táto informácia nesmie závisieť od hoveru ani byť skrytá pod formulárom.

```text
DESKTOP ≥ 1024 px
┌────────── panel trasy, min. 340 px ──────┬── mapová oblasť ──┐
│ H2 Vaša trasa                          │ H2 Mapa           │
│ Odkiaľ                                 │ Text:             │
│ Medzizastávky (priestor pre budúci krok)│ Mapu pripravujeme.│
│ Kam                                    │                   │
│ Kategória vozidla                       │ Bez tiles, bodov, │
│ Informácia o nedostupnosti              │ áut alebo cesty   │
│ [Zistiť cenu – neaktívne]               │                   │
└────────────────────────────────────────┴───────────────────┘

MOBILE < 1024 px
┌───────────────────────────┐
│ Nadpis a stav             │
│ Vaša trasa                │
│ Odkiaľ                    │
│ Medzizastávky             │
│ Kam                       │
│ Kategória                 │
│ [Zistiť cenu – neaktívne]  │
│ Mapa: pripravujeme        │
│ Návrat na úvod            │
└───────────────────────────┘
```

Foundation používa pomenované neaktívne polia vo `fieldset disabled`, skutočné `label`/`legend` a vysvetlenie mimo disabled fieldsetu pripojené cez `aria-describedby`. Vysvetlenie je dostupné aj screen readeru. Nezbiera sa poloha, adresa ani osobné údaje. Výber kategórie má iba placeholder „Výber pripravujeme“; nevymýšľa dostupné autá ani ceny. Na stránke nie je submit handler s výsledkom, mapa, geolokácia alebo link na úspešnú objednávku.

V I05 budú dostupné textové vstupy pickup/via/dropoff, pridanie a odstránenie najviac 8 VIA bodov a kategórie podľa skutočného enumu `ECONOMY / BUSINESS / FIRST_CLASS / XX7`. Poradie sa dá upraviť tlačidlami, nie iba drag-and-drop. Voľný adresný text sa nesmie pokladať za potvrdené súradnice. Vyhľadávanie adries vyžaduje I11; dovtedy je textovou alternatívou explicitne validovaný vstup súradníc v internom editore. GPS je voliteľné a odmietnutie neblokuje ručné pokračovanie.

Budúca postupnosť v tej istej route: **Trasa → Cena → Potvrdenie**. Nadpis aktuálneho kroku a `aria-current="step"`, bez vymysleného percentuálneho progressu. I06 odomkne krok ceny až po platnej serverovej odpovedi. I07 umožní výslovné potvrdenie CASH booking až po skutočnom login/profile a platnom quote. Návrat k trase zachová draft, ale zmena bodu/kategórie zneplatní predchádzajúcu ponuku. Foundation žiadne tieto prechody nespúšťa.

Mapa bude doplnkom textového editora a na mobile pod ním. Samostatný mapový krok má zmysel až pri skutočnom pickerovi, vždy s návratom do formulára a bez povinného dotykového gesta. Existujúci quote neobsahuje cestnú polyline; ani neskoršie UI nesmie spojnicu bodov vydávať za overenú cestu. Provider, atribúcia, routing/coverage, adries search a geometry zostávajú samostatné rozhodnutia.

## Ostatné verejné stránky

`/ako-to-funguje`: jednoduchý nadpis, oznámenie aktuálneho stavu a zrozumiteľný plánovaný postup výber trasy → serverová ponuka → potvrdenie. Žiadne „auto príde do X minút“, dostupné mesto alebo platobná integrácia. CTA môže viesť iba na `/jazda` shell.

`/pre-vodicov`: informácia o pripravovanej vodičskej časti; bez earnings kalkulačky, počtov jázd, prihlasovania do zmien alebo náborového formulára. Záujem sa nezbiera cez falošné odoslanie. Existujúca `/registracia` nie je self-service onboarding vodiča.

`/prihlasenie` a `/registracia`: krátky stavový shell, návrat na `/`, vzájomný odkaz s označením pripravovanej funkcie. Kým nie sú implementované I02/I03, žiadne polia na heslo, uloženie tokenu alebo tlačidlo s úspešným výsledkom.

## Komponentový inventár a hranica layoutov

| Komponent | Zodpovednosť | Rozsah foundation po merge |
|---|---|---|
| `PublicLayout` | Header, skip link, main outlet, footer | Verejné stránky |
| `CustomerLayout` | Oddelený outlet, neskôr zákaznícka navigácia | Iba statický neprístupný shell |
| `DriverLayout` | Oddelený outlet, neskôr vodičská navigácia | Iba statický neprístupný shell |
| `AdminLayout` | Oddelený outlet, neskôr pracovná navigácia | Iba statický neprístupný shell |
| `Wordmark` | Jediná textová identita TAXIDO a home link | Bez vytvoreného symbolu/loga |
| `SiteHeader`, `MobileNavigation`, `SiteFooter` | Navigácia, otvorenie/zatvorenie menu | Skutočne funkčné odkazy a keyboard správanie |
| `Container`, `ActionLink` | Obsahová šírka a navigačná akcia | Malé zdieľané prvky, žiadny UI framework |
| `AvailabilityNotice` | Statická pravdivá informácia o stave | Bez animácie a bez falošného alertu |
| `UnavailablePage`, `NotFoundPage` | Jasný dôvod a existujúci návratový odkaz | Bez generovania doménových dát |
| `RideRoutePlaceholder`, `MapPlaceholder` | Neaktívna štruktúra `/jazda` | Iba v tejto feature, neabstrahovať na univerzálny formulár |
| `RouteAnnouncer` | Title a focus pri zmene route | Krátke oznámenie názvu stránky |

Zdieľané loading/empty/error komponenty sa pridajú iba pri reálnom asynchrónnom konzumentovi. Text „Pripravujeme“ nie je loading, neprístupná história nie je „Nemáte žiadne jazdy“ a chýbajúca integrácia nie je sieťová chyba. Foundation nepoužíva nekonečný spinner alebo shimmer predstierajúci načítanie služby.

## Presný rozsah a acceptance gate

Po uvoľnení Git brány implementovať iba verejný web, menu, router, uvedené bezpečné skeletony, centrálne tokeny, minimálny fetch adapter a zodpovedajúce frontend testy. Oddelené layouty sú pripravené pre budúci auth bez portálov. API volania sa pri otvorení homepage a shellov nespúšťajú.

Definition of done: npm lockfile z overených kompatibilných verzií; typecheck, lint, production build; adapter unit testy; routing/menu testy; reálny browser render na 320/375/768/1024/1440 px, keyboard, reduced motion a obe neutrálne témy. Presný testovací plán je v [design foundation](web-design-foundation.md). Tieto kritériá dnes nie sú splnené; dokument nie je implementačný ani browser report.

Odložené: I02 cookie lifecycle a guards, I03 registrácia, I04 profil, I05–I07 route/quote/booking; discovery, adresy, mapy/GPS, dispatch a driver portál, admin dashboard, Android, produkčné spustenie a finálny branding. Po foundation sa ďalšie Issues automaticky neotvárajú ani neimplementujú.
