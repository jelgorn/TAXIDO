# CUST-AP01 — referencie a vizuálne rozhodnutia

**VISUAL_REFERENCE_REVIEWED; VISUAL_APPROVAL_PENDING.** Account/Profile nemajú explicitný vizuálny sign-off.
Lokálny `TAXIDO-ALL-IN-ONE-DEMO-BUNDLE.zip` a päť evidovaných 03M/04B2/04C entries boli znovu overené SHA-256;
obe Customer PNG boli skutočne otvorené. [Presná proveniencia](cust-ap01-evidence/reference-provenance.json).
Nemenný blueprint/reference JSON, implementation semantic mapovanie a Lato assets ostali zachované.

## Čo je a nie je referenciou

03M popisuje Customer booking interakcie. 04B2 select ukazuje mapu/kategórie a search je stav hľadania vodiča
po objednávke. Nie sú schváleným finálnym Login/Register/Profile layoutom. Samostatný 04A a Account/Profile PNG
v podkladoch chýbajú. Nové kompozície preto uplatňujú DS-01/04C pravidlá, bez tvrdenia pixel-perfect zhody.
Modelové ceny, autá, mapy a ETA sa nekopírujú. Nevzniká logo, symbol, ilustrácia alebo gradient.

| Rozhodnutie | Zdroj / render / vedomá odchýlka |
|---|---|
| C2 light `#664B68`, dark `#E0C8E3` | Originálny JSON → existujúce semantic roly, bez nových farebných primitív |
| Typografická hierarchia | Skutočné Lato Regular/Bold; TaxidoType stepHeading/body/supporting/button |
| Kompozícia Account | Text TAXIDO, výrazný krok, krátka pomoc, neutrálna formulárová karta, jedna dominantná CTA |
| Profilový detail | Meno, kontakt, jazyk a edit; UUID a technické timestamps ustupujú používateľskému obsahu |
| Form controls | DS-01 TextField, error/supporting text a native keyboard/IME/autofill, native password transform |
| Kód | Jedno pole pre celý paste a TalkBack focus; šesť dekoratívnych polí sa nepredstiera |
| Show/hide | Samostatná textová akcia pod heslom; pri 200 % neuberá šírku samotnému vstupu |
| Jazyk | Dve celé radio rows, selected text/radio/fill/border; focus má hrúbkovú zmenu |
| Layout | Spacing/radius z DS-01, obsahovo merané výšky a spoločný scroll; šírka max560 dp pre landscape |
| Feedback | Success iba potvrdený save; warning pri unconfirmed, error pri skutočnej chybe; text aj semantics |
| Screenshoty | Izolovaný test host, syntetické identity, bez hesiel/reset tokenov; produkčné FLAG_SECURE ostáva |

## Matica na schválenie

[Device manifest](cust-ap01-evidence/device-results.json) uvádza každý PNG a SHA-256.
Login/Register/Verify/Reset request/Reset confirm/Onboarding/Detail/Edit sa renderujú light/dark,
font100/font200, 360/384 dp aj landscape. Pri font200 sa eviduje aj spodná časť s dosiahnuteľnou akciou.
Ďalšie snímky: field errors, loading, dlhý e-mail/meno/chybové texty, rate limit, save-unconfirmed,
logout-unconfirmed a reálna softvérová IME. Screenshoty sú nové; I23/I24/DS-01/CUST-01/CUST-02 evidencia sa neprepisuje.

Dizajnér musí samostatne posúdiť hustotu formulárov, pomer page/card povrchov, umiestnenie show/hide a Back,
language rows, veľký text, landscape a dlhé chyby. Úspešný screenshot alebo semantics test nie je sign-off.
Fyzický TalkBack/OEM/autofill/Switch Access, živý mapový kontrast a Google/SMTP/TLS/release gates zostávajú otvorené.
I25 booking nie je implementované; D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.
