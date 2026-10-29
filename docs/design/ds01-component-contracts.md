# DS-01-A — komponentové kontrakty

Komponent je prezentácia. Nevykonáva HTTP, nepočíta cenu, nemení serverový stav,
nepozná auth/session, nevlastní command queue, GPS, FGS, FCM ani navigáciu.

## TaxidoButton

Web: `label`, `variant: primary | secondary | text | destructive`,
`loading`, `disabled`, natívne button attributes a `onClick`.
Predvolený type je button; explicitný submit je podporovaný.
Nie je polymorfný link; navigácia zostáva skutočné a/Link.

Compose: `label`, `onClick`, `modifier`, `variant`, `enabled`, `loading`.
Samostatná rovnaká implementácia v každej APK, bez spoločného modulu.
Host musí byť v `TaxidoDesignTheme`; chýbajúci host failne explicitne.

| Variant | Default | Hover/pressed |
|---|---|---|
| primary | primary / onPrimary | pressed / onPrimary |
| secondary | selected / onSelected; primary border | surfaceRaised / onSelected |
| text | transparent / primary | selected / onSelected |
| destructive | danger / onPrimary; danger border | dangerBackground / danger |

Web pressed má aj podčiarknutie. Focus je viditeľný obrys s medzerou, nie iba
zmena farby. Compose používa native Button a jeho interaction source.
Disabled používa disabled/onDisabled/border, bez opacity. Loading zachová variant,
blokuje aktiváciu a zobrazí label + „Načítava sa“. Busy nie je business success.
Komponent nevytvára idempotency key ani nerieši retry.

Minimálny aktívny cieľ: web 44 CSS px, Android 48 dp; obsah môže rásť pri dlhom
texte a font scale. Focus padding v Compose je navyše, nie náhrada min-size.
Web Enter/Space a native Compose keyboard activation sa testujú.
Web aria-busy a Android stateDescription dopĺňajú viditeľný loading text.
Disabled používa natívne disabled semantics; focus sa nepredstiera CSS triedou.

Podporované povrchy pilotu: page, surface, alt, selected. Pri použití nad mapou
musí nový screen dodať opaque Surface a znovu overiť atribúciu aj focus.

## TaxidoSurface

Web: theme light/dark, children a štandardné div attributes. Je opt-in host
semantic CSS tokenov s body typography a base padding.
Android: modifier a ColumnScope content; farby z LocalTaxidoColors, card radius
a base padding. Layout neskrýva provider atribúciu ani nepridáva vlastné insets.
Nie je hotovým Card/BottomSheet/navigation shellom.

## Fixtures a bezpečnosť

Web `fixtures/design-system.html` + `src/test/design-system-fixture.tsx`:
samostatný dev entry, bez router/AuthProvider/BookingProvider. Browser test
odmieta API aj externý request. Produkčný build nemá tento HTML entry.

Android `TaxidoComponentDeviceTest`: test ComponentActivity, bez MainActivity
a bez repository/shift/navigation/push zapojenia. Používa iba syntetické texty.
Emulátorový komponentový gate beží offline, bez provider credentials. Pôvodný
Driver notification UI test potrebuje iba loopback API base na vytvorenie
existujúceho push wrappera; živý server ani Firebase sa nepoužíva.
Capture Compose root test hosta nemení FLAG_SECURE produkčnej Activity.

## Nasledujúci rez

CUST-01: úplne nový Customer navigačný shell a map-first Home nad existujúcim
AuthRepository/ProfileViewModel/RouteViewModel. Zachovať epoch, RESUME revalidate,
provider cancellation a memory-only route. Nevytvárať I25 a nemeniť Google volania.
Konkrétny screen layout sa schvaľuje až s dodanými 03/04 HTML/PNG.
