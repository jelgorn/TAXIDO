# I23 — Customer profil

Jediná cesta je `/api/v1/customers/me`, identita vyplýva z bearer session, nikdy z URL/form accountId.

| Metóda | Úspech | Správanie |
|---|---|---|
| GET | 200 | serverový customer profil |
| GET | 404 + CUSTOMER_NOT_FOUND | onboarding; iná404 zostáva chyba |
| POST | 201 alebo200 | create alebo existujúci profil podľa serverového stavu |
| PATCH | 200 | zmenené polia, vynechané znamenajú unchanged; explicitné null sa neposiela |

DTO sa auditovalo proti CustomerController/CustomerProfile: customerId/accountId UUID,
firstName, lastName, phoneNumber, preferredLanguage, createdAt/updatedAt Instant.
Každá odpoveď musí patriť aktuálnemu `/me` accountId aj session epochu. Nezhoda, malformed DTO
alebo oneskorený výsledok po account switch nesmie naplniť chránený profil.

Meno/priezvisko: neblank, max100 UTF-16 jednotiek, bez riadiacich znakov; whitespace normalizovaný
podľa Java Character.isWhitespace. Telefón: `+[1-9][0-9]{6,14}`. Jazyk sk/en; UI default sk.
Validuje klient aj nezávisle server; klient neposkytuje záruku prijatia.
Id/timestamps sú read-only údaje z odpovede, do create/PATCH sa neposielajú.

ProfileRepository rieši HTTP/ownership/reconciliation, ProfileViewModel stav a validáciu formulára,
Compose iba vykresľuje. Profil sa neukladá na disk. Pri session boundary sa pamäťový stav zahodí;
pri RESUME alebo reštarte sa znovu načíta zo servera. UI zobrazuje loading/error/onboarding,
edit/cancel, explicitný reload a serverom potvrdené uloženie.

Po POST/PATCH s neistým NETWORK/503/protocol/401 výsledkom sa mutácia automaticky nereplayuje.
Vykoná sa iba GET reconciliation. Aj ak vráti profil, UI hovorí „Uloženie nebolo potvrdené“
a zobrazí aktuálne serverové údaje; netvrdí úspešný receipt pôvodnej mutácie.
Pri úplnom výpadku zostáva chyba a používateľ môže explicitne načítať stav po návrate siete.
Klient nevytvára druhú autoritu pre customer/account ID ani nezačína booking flow.

Kontraktné/JVM/UI a reálne Spring/PostgreSQL výsledky: [I23 evidencia](android-customer-evidence/README.md).
I24 pridá mapy/adresy/route/quote; I25 pridá booking/history/recovery nad serverovou autoritou.
