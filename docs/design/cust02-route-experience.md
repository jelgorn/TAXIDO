# CUST-02 — Route, kategória a serverová cenová ponuka

Implementačný baseline: `dev`, `f3367eddff15f20c36f4f509898b0eb66656330e`, 29. 10. 2026.
Nová prezentácia nahrádza generický RouteScreen a pokračuje v CUST-01 map-first Home.
[Komponenty a testy](cust02-component-map.md), [vizuálne porovnanie](cust02-reference-comparison.md),
[aktuálne gates a screenshoty](cust02-evidence/README.md). Vizuálny sign-off zostáva PENDING.

## Fyzické obrazovky a vlastníctvo

Home → RoutePointsEditor / vnorený AddressPicker → VehicleCategorySelector → QuoteReview → Home.
Sú to obsahy jedného Route panela nad jedným mapovým viewportom, nie nezávislé formuláre.
CustomerAppShell priamo renderuje Route; LegacyPresentation ostáva len Account/Profile.
Home a Route majú vzájomne výlučné BottomSheetScaffold hosty. Žiadny vnorený sheet ani nový globálny
navigation owner. MainActivity naďalej vlastní jediný RouteViewModel; shell vlastní len destináciu.

CustomerRouteLayout vlastní iba expanded stav a scroll. Panel používa dostupné safeDrawing/IME okno
shellu. Peek vychádza zo skutočne meraného headera/footeru a minimálnych touch riadkov (3 pre trasu/review, 7 pre štyri kategórie);
maximum ponecháva mapový kontext aspoň touchMin. Zbalený viewport je obmedzený na peek, nie na výšku offscreen rozbaleného obsahu. Pri dostatku výšky sú nadpis a CTA pevné a roluje telo; nízke IME/landscape okno roluje celý panel vrátane hlavnej akcie. Header sa pri veľkom texte zalomí. Gestá sú iba na textovom úchyte,
ktorý má aj natívny click/keyboard vstup; mapové gestá a obsahový scroll nemenia krok.

Back: dialóg → systémová IME → AddressPicker/location → predchádzajúci business krok → Home.
Späť na úvod je explicitný odchod bez straty draftu/platnej ponuky. Návrat ani zmena panela
nevykonáva POST. CUST-03/I25 je budúci integračný bod; žiadny funkčný booking button nevznikol.

## Mapa a poskytovatelia

CustomerMapAdapter získal kompatibilný RouteViewport(..., Modifier); test adaptéry môžu zachovať
pôvodný Content kontrakt. Google RouteViewport používa dostupnú plochu nad aktuálnym offsetom panela,
nie pôvodných pevných 220 dp. Content zostáva kompatibilným vstupom pre pôvodných konzumentov.
Home a Route nemajú spoločnú SDK mapovú inštanciu. Jedna route kamera ostáva memory-only počas krokov,
bez SavedState/Bundle. Google mapu spustí iba výslovná akcia; návrat zo screen vyžaduje nový opt-in.
PICKUP/VIA/DROPOFF markery, active-target snippet, SDK bounds, fit, kliknutie na bod a 15 s timeout
sú zachované. Panel neprekrýva SDK atribúciu: mapový viewport končí nad skutočne meranou hornou hranou panela. Rovnaká oprava merania sa používa na Home. Jeho malý fallback prejde na stručný supporting text skôr, než by sa pod panel nezmestil nadpis s vysvetlením.
Backend neposkytuje road geometry; žiadna polyline ani driver tracking sa nekreslí.

Places zostáva v PlaceSearchController: 350 ms, min. 3 znaky, max. 5 suggestions, cancellation,
10 s deadline, 3 min session token, Details ID+LOCATION a generation/epoch fencing. Vstupné udalosti
spúšťajú vyhľadávanie, recomposition nie. AddressPicker má explicitný label, focus obrys a auto-focus;
IME rozbalí panel. Zmena textu nie je potvrdený bod. NOT_CONFIGURED zostáva pravdivý, bez produkčného fake.
Google a third-party attributions sa zachovávajú po výbere aj v rekapitulácii. Produkčný GooglePlacesProvider pri priamom volaní bez konfigurácie odmietne predictions/details ešte pred inicializáciou klienta; izolovaný SDK device test to overuje bez siete. Nejde o dôkaz živého autocomplete/details.

## Body, kategórie a validácia

RouteDraft ostáva jediný návrh. 0–8 VIA so stabilnými ID, textový posun hore/dole a potvrdené odstránenie;
pri odstránení aktívnej VIA sa target vráti na pickup. Ovládanie poradia je pri aktívnej VIA;
nejde o drag-only interakciu. Ostatné body sa nemenia. Konkrétnu chybu RouteDraft.error() zobrazí
pokus pokračovať. Súradnice a wire validácia ostávajú mimo Compose. Ručné súradnice sú iba DEBUG diagnostika.

Kategórie sú presne ECONOMY/BUSINESS/FIRST_CLASS/XX7. SelectableGroup/radio rows majú textový stav,
selected fill a border; neuvádzajú dostupnosť, počty áut, kapacitu, obrázky ani ceny bez serverového API.
Každá skutočná zmena bodu, poradia alebo kategórie invaliduje starú quote cez existujúcu revision logiku.

## Quote a recovery

QuoteRepository/QuoteJson a RouteViewModel.price() zostávajú jedinou cestou. Spring Pricing vlastní cenu,
route distance/duration aj TTL. BigDecimal formátuje gross/net/VAT/km/min bez Double ceny.
GrossTotal je hlavný údaj, doba jazdy sa výslovne odlišuje od príjazdu vodiča. Valid review obsahuje
všetky body, kategóriu, grossTotal EUR, netTotal, vatTotal, vatPercent, distanceMeters, durationSeconds a expiresAt.

QuotePresentation je čisté odvodenie RouteState: NOT_REQUESTED/LOADING/VALID/EXPIRED/REQUEST_UNKNOWN/
UNAVAILABLE/PROTOCOL_ERROR/SESSION_CHANGED. Dve polia quoteFailure/quoteFailureCode zachovajú pôvodnú
normalizovanú chybu pre prezentáciu namiesto parsovania lokalizovaných viet. Nie je to nový request owner.
Explicitný POST, single-flight, revision/account/epoch korelácia, TTL, late-response fencing a GET
známeho ID ostávajú zachované. Response loss nikdy nepotvrdí cenu a automaticky nereplayuje mutáciu.
Expired suma sa nevydáva za platnú. Úprava trasy, nová explicitná cena, GET recovery alebo Home sú dostupné.

## Lifecycle a bezpečnosť

RouteScreen prenáša pôvodný ON_STOP/onDispose cancelInput. Location permission ticket obsahuje epoch,
target a input generation. Zmena targetu (aj preč a späť), odchod, stop, search alebo account switch
ticket zneplatní. Výsledok prijíma RouteViewModel iba pre aktuálnu autentifikovanú epoch a target.
Jednorazová location ostáva explicitná, bez background location/FGS/history; všetky failure a approximate
správy ostávajú z existujúceho modelu. Same-owner revalidácia zachová draft/quote, nová epoch ich vymaže.
FLAG_SECURE, bearer, Keystore, role guard, AuthRepository a MobileHttpApi ostávajú nezmenené.

## DS-01 a accessibility

C2 light/dark, skutočné Lato Regular/Bold, semantic farby, input/option/card/sheet radiusy,
spacing, focusWidth/focusGap, TaxidoButton/TaxidoSurface a nový TaxidoTextField. Bez nových farebných primitív.
TextField používa natívne edit/focus semantics, wrapping adresu a viditeľný obrys; selection rows majú
natívny click/radio/selected stav a meniacu sa hrúbku focus borderu. 48 dp minimum, headings, paneTitle,
polite status a cenový live region. Pri 200 % a landscape zostáva obsah aj akcie scrollovateľné.
Automatizované checks nie sú fyzický TalkBack, Switch Access, OEM ani Google renderer approval.

## Rollback a ďalší rez

Revert CUST-02 commitu obnoví Route wrapper a starú prezentáciu, bez DB migrácií či resetu credentials.
Nevykonávať destructive reset/force push. Account/Profile/registration stále čakajú na nový dizajn;
CUST-03/I25 pridá až samostatne schválené booking/idempotency/recovery/history. D2B/D2-LIVE BLOCKED,
KMP/iOS ON HOLD. Originálny handoff, reference JSON a historická evidencia sa nemenia.
