# TAXIDO web: integrácia identity v3

25. 10. 2026, vetva `dev`, základ `5bd9e75`. Existujúca React/TypeScript/Vite aplikácia zostáva zachovaná. Rozsah zahŕňa frontend, výber brand assetov a dôkazy overenia.

## Vstup a použitý výber

Zdroj je používateľom dodaný `TAXIDO_BRAND_KIT_OPRAVENE_PROPORCIE.zip`, verzia `3.0-corrected`. Pred integráciou v repozitári chýbali brand súbory. Importovali sa iba tieto súbory, bez zmeny obsahu:

| Zdroj v ZIP-e pod `TAXIDO_CORRECTED/` | Cieľ |
|---|---|
| `07_BRAND_RULES/BRAND_RULES.md` | `docs/branding/BRAND_RULES.md` |
| `07_BRAND_RULES/brand-tokens.json` | `docs/branding/brand-tokens-reference.json` |
| `01_MASTER_LOGO/taxido-primary-no-tagline.svg` | `web/public/branding/` |
| `01_MASTER_LOGO/taxido-reverse-no-tagline.svg` | `web/public/branding/` |
| `04_FAVICON_PWA/favicon-light.svg`, `favicon-dark.svg`, `favicon.ico` | `web/public/icons/` |
| `04_FAVICON_PWA/apple-touch-icon-180.png`, `pwa-192.png`, `pwa-512.png` | `web/public/icons/` |
| `05_WEB_BANNERS/og-share-1200x630.png` | `web/public/banners/` |

SHA-256 bol porovnaný s obsahom ZIP-u pre všetkých 11 importovaných súborov. Výsledky a hash ZIP-u sú v [asset-provenance.json](asset-provenance.json). V `public/` je iba deväť assetov z kitu; marketingový banner nenahrádza HTML hero.

`Wordmark` používa `<picture>` s primárnym SVG a reverzným SVG pre `prefers-color-scheme: dark`. Pomer `663:178` ostáva zachovaný cez `width`, `height` a `height: auto`. Odkaz má jeden názov „TAXIDO, úvodná stránka“, obrázok prázdny alt, takže sa názov nečíta dvakrát. Padding poskytuje ochranný priestor. Slogan v hero a pätičke je samostatný živý text; plné logo s drobným sloganom sa v malej hlavičke nepoužíva.

V tomto historickom checkpointe Inter Variable a Inter Display SemiBold pochádzali z [oficiálneho vydania Inter 4.1](https://github.com/rsms/inter/releases/tag/v4.1). Pôvod a SIL OFL 1.1 zachovávajú [historický NOTICE.md](https://github.com/jelgorn/TAXIDO/blob/f7629e1f304dc804de78b4a409ae956383aac6a5/web/public/fonts/inter/NOTICE.md) a [LICENSE.txt](https://github.com/jelgorn/TAXIDO/blob/f7629e1f304dc804de78b4a409ae956383aac6a5/web/public/fonts/inter/LICENSE.txt) pri revízii `f7629e1f304dc804de78b4a409ae956383aac6a5`. Adresár `web/public/fonts/inter/` už v aktuálnom checkoute nie je; pôvod dnešného Lato vlastní [DS-01 font provenance](../design/ds01-evidence/font-provenance.json). Pôvodný checkpoint používal self-hosted fonty s `font-display: swap`, preloadom a systémovým fallbackom. Logo ostáva pôvodnými krivkami.

## Audit a zachovanie aplikácie

Pred zmenou: neutrálna sivá paleta, systémový font, textový wordmark, radius ovládania 8 px a panelov 16 px. Použiteľný dvojstĺpcový hero, pravdivý plánovaný postup, 15 routov, prístupná mobilná navigácia, focus na H1 a neaktívny objednávací fieldset.

Zachované sú URL, názvy navigácie a CTA, význam obsahu, poradie a názvy polí, router, menu/Escape/history správanie a oddelenie neprístupných user shells. Smer: variabilita 4/10, pohyb 2/10, hustota 4/10, existujúce natívne CSS. Nevznikol nový UI framework ani animačná závislosť.

Homepage má oficiálny brand header a footer, Inter Display hierarchiu, coral CTA s petrol textom a kontrastným okrajom, výraznejšie upozornenie na prípravu služby, coral kroky a hornú hranu plánovaného postupu. Sekcie o fungovaní a vodičoch používajú tú istú paletu a sekundárnu akciu. Hero ostáva živým HTML.

`/jazda` zdieľa identitu cez panel trasy, popisy, polia, neaktívne tlačidlo, okraje a neutrálny mapový placeholder. Polia a cenová akcia ostávajú disabled. Nie sú pridané adresy, ceny, vozidlá, geolokácia, mapové dáta ani API volania. Backend, databáza, Android a autentifikácia sa nemenia.

## Centrálne tokeny

Existujúce sémantické názvy zostávajú. Nové primitíva sú `--brand-petrol`, `--brand-coral`, `--brand-ivory`, `--brand-sage`, `--brand-white`. Sage je referenčná farba, nepoužíva sa samostatne na významový text.

| Token | Light | Dark |
|---|---|---|
| `--color-background` | `#F7F6F2` | `#15262D` |
| `--color-surface` | `#FFFFFF` | `#20343B` |
| `--color-surface-subtle` | `#EEEFE9` | `#1B2E35` |
| `--color-text` | `#15262D` | `#F7F6F2` |
| `--color-text-muted` | `#52605F` | `#BDC8C2` |
| `--color-border` | `#77847F` | `#879B94` |
| `--color-divider` | `#D7DCD5` | `#3B5055` |
| `--color-accent` | `#F97848` | `#F97848` |
| `--color-on-accent` | `#15262D` | `#15262D` |
| `--color-accent-subtle` (nový) | `#FCE8DF` | `#443A34` |
| `--color-focus` | `#15262D` | `#F97848` |

Ďalšie zmeny: `--font-body` → Inter + fallback; `--font-display` → Inter Display; nový `--weight-heading: 600`; `--tracking-heading: -.035em`; `--radius-control: .875rem` (14 px pri základnom texte); svetlý `--shadow-panel` s petrol základom; `--header-min: 5rem` (80 px). Panel radius zostáva 16 px. `--text-wordmark` bol odstránený, pretože SVG nemá textovú veľkosť. Existujúce sémantické error/success farby ostali zachované pre významové stavy, nie ako marketingové akcenty.

Farby svetlej témy tvoria Ivory a biele surfaces s petrol textom. Tmavá téma používa petrol pozadie, rozlíšené tmavé surfaces a svetlý text. Coral zostáva rovnaký v oboch témach. Hover nemení odtieň coral. Na svetlých plochách nie je coral použitý na bežný text. Primárne tlačidlo má aj petrol okraj, pretože samotná coral výplň oproti bielej nedosahuje 3:1.

Kontrast CTA je **5.80:1**; sekundárny text na základnom pozadí **6.07:1 light / 9.06:1 dark**. Focus ring má 3 px a odstup 3 px; oproti základnému pozadiu **14.42:1 light / 5.80:1 dark**. Úplné namerané farby vrátane hover/focus a disabled stavu sú v [contrast-checks.json](../product/web-brand-evidence/contrast-checks.json).

## Ikony, manifest a OG nasadenie

`index.html` odkazuje na ICO fallback, SVG favicon pre obe témy, Apple ikonu, fonty a manifest. Manifest používa existujúce cesty `/`, `/icons/pwa-192.png` a `/icons/pwa-512.png`, `purpose: any` a `display: browser`. Nepridáva service worker, offline cache ani tvrdenie o offline funkčnosti.

OG typ, locale, názov a pravdivý popis sú pripravené. Produkčný origin nie je potvrdený, preto sa nevkladá vymyslené `og:url`, absolútne `og:image` ani canonical URL. Dodaný OG obrázok je nasadený na `/banners/og-share-1200x630.png`; jeho úspešné načítanie overuje browser test.

Pred produkčným nasadením:

1. Potvrdiť finálny HTTPS origin a koreňové umiestnenie aplikácie (súčasná aplikácia už používa root cesty).
2. V `web/index.html` doplniť `og:url` s potvrdenou URL homepage a `og:image` s absolútnou URL na tom istom origine zakončenou `/banners/og-share-1200x630.png`. Doplniť rozmery 1200 × 630 a zmysluplný `og:image:alt`; podľa SEO politiky aj canonical.
3. Z verejnej siete overiť HTTP 200, správny image MIME, dostupnosť bez cookies a výsledný náhľad zdieľania.
4. Rozhodnúť produkčnú indexáciu a `robots.txt`. Lokálny Vite SPA fallback vracia HTML aj pre neexistujúci `robots.txt`; Lighthouse ho preto označuje ako neplatný.

Žiadne blokujúce dizajnové rozhodnutie nezostáva. Otvorený je produkčný origin, OG URL a indexačná politika. Reálne iOS/Android zobrazenie a manuálny screen reader audit sa týmto desktopovým overením nenahrádzajú.

## Overenie a screenshoty

Výsledky, matica všetkých routov a odkazy na osem nových screenshotov sú v [evidence indexe](../product/web-brand-evidence/README.md). Vykonané boli `typecheck`, `lint`, 74 unit testov, build a 21 browser testov. Backend Maven verify ani manuálne GitHub Actions sa nespúšťali. Jeden tematický commit je určený pre `dev`: `feat(web): integrate TAXIDO brand identity`.
