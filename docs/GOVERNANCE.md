# Správa dokumentácie TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Maintainer repozitára |
| scope | Autorita, lifecycle, metadata a dokumentačný dopad vývojových úloh |
| sources | [Register autority](README.md), [root inštrukcie](../AGENTS.md), [web inštrukcie](../web/AGENTS.md), [Git workflow](development/workflow.md) |
| checked_at | 2026-11-05 |
| checked_ref | b35ab45f49d15affd274d8e4844e3531e16598c2 |

Tieto pravidlá zavádza DOC-02 podľa výslovného zadania vlastníka projektu. Nemenia AGENTS,
Git workflow, bezpečnostné pravidlá, produktové priority ani schválenia live prevádzky.
Link na dokument nie je schválením všetkých jeho historických tvrdení.

## Klasifikácia a lifecycle

| type | Účel |
|---|---|
| INDEX | Navigácia a register vlastníctva/autority |
| REFERENCE | Aktuálny opis overeného kontraktu alebo hranice s odkazmi na zdroje |
| RUNBOOK | Vykonateľný postup s predpokladmi, bezpečnostnými hranicami a rollbackom |
| ADR | Architektonické rozhodnutie: problém, rozhodnutie, dôsledky a schválenie |
| PLAN | Zamýšľaná práca a jej akceptácia; nepreukazuje implementáciu |
| EVIDENCE | Výsledok konkrétneho behu viazaný na testovaný stav a prostredie |
| HISTORICAL | Kontext alebo uzavretý záznam, ktorý už nie je aktuálnou referenciou |

| status | Význam |
|---|---|
| DRAFT | Rozpracovaný obsah bez záväznej autority |
| CURRENT | Použiteľná autorita vo výslovne uvedenom rozsahu |
| NEEDS_REVIEW | Rozpor, neznámy vlastník, neoverený predpoklad alebo nejasná aktuálnosť |
| SUPERSEDED | Nahradený pomenovaným dokumentom/rozhodnutím |
| HISTORICAL | Platí pre uvedený minulý checkpoint, nie pre dnešný systém |

Typ a status sú nezávislé. EVIDENCE môže zostať pôvodným dôkazom aj po označení HISTORICAL.
CURRENT nikdy neznamená automatický PASS, aktiváciu funkcie, vizuálny súhlas alebo release GO.
Zmena zdrojov vyvoláva review dotknutej referencie; nesúvisiaci commit nevyžaduje prepis všetkých checked_ref.

## Metadata

Nový kanonický dokument má pod nadpisom krátku tabuľku `Pole | Hodnota`:

| Pole | Pravidlo |
|---|---|
| type | Jedna hodnota klasifikácie vyššie |
| status | Jedna hodnota lifecycle vyššie |
| owner | Zodpovedná maintainer rola; menovité priradenie potvrdiť, nevymýšľať |
| scope | Čo dokument vlastní a hranica platnosti |
| sources | Relatívne odkazy na skutočné zdroje alebo presný evidence/CI odkaz dostupný oprávneným maintainerom; verejná dostupnosť nie je podmienkou |
| checked_at | Dátum poslednej obsahovej kontroly, YYYY-MM-DD |
| checked_ref | Celý commit SHA použitý pri kontrole zdrojov; nie automaticky testovaná revízia |

Pri náhrade doplniť `supersedes` / `superseded_by` s obojstrannými odkazmi.
Pri dirty zdroji uviesť WIP a obmedzenie kontroly; nepodpisovať ho iba SHA čistého HEAD.
Hlavička sa udržiava pri obsahovej zmene alebo novej kontrole, nie iba zmenou dátumu.
Staré dokumenty sa neprepisujú plošne kvôli metadátam. Hashované originály, licencie,
importované referencie a historické výsledky sa nemenia; ich zaradenie vysvetlí index alebo existujúca provenance.

## Pravidlá zdroja pravdy

[Register v docs/README](README.md) je jediné miesto priraďovania kanonickej autority podľa domény.
Nasledujúce pravidlá určujú, ako ho používať:

- **DB:** migrácie a bootstrap definujú verzionovanú schému/roly; aplikačný kód a testy vysvetľujú použitie. Stav nasadenej DB vyžaduje vlastné overenie. Existujúce migrácie sa neprepisujú. ERD nesmie byť druhým ručným DDL katalógom.
- **Backend/API:** rozhodujú controllery, DTO, validácia, security, application pravidlá a persistence invarianty. Test dokazuje iba vykonaný scenár. Ručný API opis ani prototyp nepridáva endpoint alebo povolenie.
- **Klienti:** web a obe APK vlastnia svoju prezentáciu, transport a lokálne recovery; server vlastní ceny, prístup a business prechody. Existencia UI/SDK nie je dôkaz služby alebo live integrácie.
- **Konfigurácia/CI:** rozhodujú versionované konfigurácie a workflow YAML. Predvolený flag nepreukazuje nastavenie nasadenia. Runbook ani dokumentačná úloha neautorizuje zapnutie providera alebo deployment.
- **Produkt/design:** rozhoduje schválené rozhodnutie s pôvodom a rozsahom. Plán, návrh API a schválený vizuálny smer sa nesmú vydávať za implementáciu alebo finálny vizuálny súhlas.
- **Overenie:** konkrétny beh s testovanou revíziou je autorita výsledku. STATUS ho sumarizuje; EVIDENCE nie je trvalo aktuálny readiness dokument.
- **Generované výstupy:** určiť producenta, vstupy a kontrolu driftu. Výstup neupravovať ručne. OpenAPI producent v kontrolovanom baseline nebol nájdený; jeho zavedenie je samostatná práca DOC-04, nie existujúca schopnosť.

## Kedy dokumentáciu zmeniť

| Situácia | Najmenší úplný krok |
|---|---|
| Mení sa kontrakt, prevádzkový predpoklad, konfigurácia alebo používanie | Aktualizovať existujúcu vlastnícku referenciu/runbook a dotknuté odkazy |
| Nová samostatná téma nemá vlastnícky dokument | Vytvoriť nový MD iba s jasným owner/scope a pripojiť ho do indexu; rešpektovať povolený rozsah úlohy |
| Trvalá zmena hranice, trust modelu, vlastníctva dát, platformy alebo zložitý tradeoff | Vytvoriť ADR; jeho schválenie nepovažovať za implementáciu |
| Dva dokumenty vlastnia rovnakú aktuálnu informáciu | MERGE až po inventári jedinečného obsahu, dohode ownera a kontrole vstupných odkazov; ponechať pôvod/provenance |
| Implementačný report alebo plán opisuje uzavretý checkpoint | Označiť HISTORICAL v registri; vlastný pôvodný dôkaz neprepisovať |
| Náhrada je jednoznačná | SUPERSEDED a odkazy na nástupcu; pôvodné dôvody zachovať |
| Rozpor alebo chýbajúca autorita | NEEDS_REVIEW, uviesť dôkaz a zodpovednú rolu; nevyberať podľa najnovšieho dátumu súboru |
| Návrh archívu alebo zmazania | Najprv preukázať, že neunikne jedinečný obsah a nezlomia sa odkazy; samotná duplicita názvu nestačí |

**Nevytvárať automaticky task-report, implementation-report, changed-files ani nový evidence MD po každej úlohe.**
Výsledok úlohy predvolene patrí do Codex konverzácie; potrebné fakty do existujúceho vlastníckeho dokumentu.
Nová evidencia vzniká len pre potrebný reprodukovateľný gate alebo výslovné zadanie, bez kópie celého priebehu práce.
Archiváciu najprv vyjadriť stavom na existujúcej ceste. Presun/mazanie musí mať schválený scope;
zachovať jedinečné informácie, odkazy a pôvodné historické dôkazy.

<a id="adr"></a>
## ADR

Nové ADR musí obsahovať problém, rozsah, rozhodnutie, dôsledky/tradeoff, vlastníka rozhodnutia,
dátum, stav schválenia a odkazy na dotknuté zdroje. Pri jeho vytvorení zvoliť voľné stabilné číslo
a pridať ho do existujúceho indexu. DOC-02 nevytvára ADR súbory ani dodatočné schválenia starých textov.

- Návrh: status DRAFT, rozhodnutie PROPOSED.
- Schválenie vlastníkom domény: CURRENT, rozhodnutie ACCEPTED, s dátumom a dôkazom schválenia.
- Odmietnutie: HISTORICAL, rozhodnutie REJECTED, s dôvodom.
- Náhrada: SUPERSEDED a obojstranný odkaz; zrušenie bez náhrady: HISTORICAL s dôvodom.

Schválené rozhodnutie sa spätne neprepisuje na iné rozhodnutie. Opraviť možno preklep alebo odkaz;
zmena rozhodnutia potrebuje nástupcu. Implementáciu a aktiváciu sleduje FEATURE_MATRIX, nie status ADR.

## Protokol dokumentačného dopadu každej implementačnej úlohy

1. Zisti vetvu, HEAD, staging a existujúcu dirty prácu. Prečítaj platné AGENTS a vlastnícky register. Zachovaj cudziu prácu; žiadny implicitný stash/reset/clean ani zmenu vetvy.
2. Urči dopad na API, dáta, prístup, klientov, konfiguráciu, operácie, aktiváciu a overenie. Rozlíš implementované, zamýšľané a skutočne overené správanie.
3. Zmeň iba príslušné vlastnícke dokumenty v povolenom scope. FEATURE_MATRIX mení schopnosti a hranice, STATUS výsledky/gates, index vlastníctvo a navigáciu. Ak scope zmenu zakazuje, nahlás konkrétny dlh.
4. Vykonaj primerané kontroly a zachovaj existujúce testy. Screenshoty sú len na výslovnú požiadavku v určenom rozsahu; žiadne automatické galérie alebo bulk regenerovanie. PASS nenahrádza vizuálny súhlas.
5. V závere uveď `Documentation impact`: súbory a dôvod, alebo `NONE` s dôvodom; testovaný stav, vykonané kontroly, nevykonané gates a riziká. Nevytváraj na to automaticky ďalší MD.

## Review a konflikty

Autor zmeny kontroluje odkazy, metadata a súlad kódu, matice a STATUS. Maintainer domény posudzuje
vecnú správnosť; produktový vlastník schvaľuje zmenu požiadaviek, prevádzkový vlastník live/release rozhodnutie.
Jedna osoba môže zastávať viac rolí, ale nezdokumentované schválenie sa nesmie domyslieť.

Pri rozpore zaznamenaj obe tvrdenia, revízie, relevantný kód a dotknuté publikum. Pre dnešné správanie
uprednostni overenú implementáciu; nesúlad so schválenou požiadavkou nezamlč ako „opravu dokumentácie“.
Pri nedostatku dôkazov použi NEEDS_REVIEW/UNKNOWN a urč rolu potrebnú na rozhodnutie.
Nejasnosť nesmie viesť k prepísaniu lokálnych zmien alebo historického reportu.

Git a CI postup vlastní [development/workflow](development/workflow.md). DOC-02 nič nestaguje,
necommituje ani nepushuje. Budúce etapy nesmú týmto dokumentom obchádzať výslovný scope úlohy.

## Dôkazy a údržba prehľadov

EVIDENCE identifikuje vykonaný čas, testovaný commit, prostredie/toolchain, príkaz a scope,
výsledok vrátane failures/errors/skipped, simulované časti, live/device hranice a sanitizovaný artefakt alebo CI URL.
Pri PR odlíšiť head SHA, base SHA a skutočný checkout SHA; defaultný PR checkout môže testovať merge commit.
Výsledok patrí checkout SHA. Rovnosť zdrojových stromov s head SHA sa nesmie iba predpokladať.
Pri necommitnutom behu treba baseline aj identitu testovaného diffu/zdrojového stromu; samotný baseline nestačí.
Delivery commit, ktorý dodatočne pridal report, nie je automaticky testovaná revízia.
Chýbajúcu provenance priznať ako neprepojené historické tvrdenie; nedopĺňať vymyslený SHA.
Nelinkovať credentials, raw HTTP/logcat, súkromné env hodnoty ani nedostupné lokálne logy ako zdieľaný dôkaz.

| Dokument | Vlastní | Aktualizácia |
|---|---|---|
| Root/lokálne README | Vstup, účel a potrebné spustenie komponentu | Pri zmene spustenia/rozloženia; výsledky iba odkazom |
| docs/README | Kanonická cesta, scope a owner domény | Pri zmene autority, cesty alebo vlastníctva |
| FEATURE_MATRIX | Implementačná/aktivačná matica a navigácia k zdrojom | Pri zmene schopnosti, kontraktu alebo aktivácie; bez kópií API schém |
| STATUS | Výsledky behov, WIP a blokátory technických/live/device/visual/release gates | Pri relevantnom výsledku alebo rozhodnutí; vždy s revíziou a scope |
| Tematická referencia/runbook | Sémantika, hranice a potrebný postup | Súčasne s relevantnou zmenou implementácie |
| Historická evidencia | Pôvodný výsledok konkrétneho behu | Neprepisovať novým výsledkom; nový beh má vlastnú identitu |

README nemá byť changelog. Matica odkazuje na evidence register v STATUS namiesto kopírovania počtov.
Žiadny súhrnný „hotové“ status nesmie zlúčiť implementáciu, aktiváciu, automatické testy, live providera,
fyzické zariadenie, vizuálny súhlas a release rozhodnutie.
