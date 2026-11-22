# MD01 — registrácia Driver zariadení

Implementované nad existujúcim I20 bearer transportom. Identity vlastní autentifikáciu a živú DRIVER rolu;
Notifications vlastní iba routing. Registrácia nie je dôkaz ONLINE dostupnosti, bežiacej aplikácie ani oprávnenia prijať jazdu.

## API a vlastníctvo

`PUT /api/v1/drivers/me/devices/{installationId}` používa mobilný bearer, nikdy web cookie.
`installationId` je náhodné lokálne UUID pre konkrétnu inštaláciu Driver APK, oddelené od Firebase FID.
Body má presne tieto polia:

```text
applicationId: eu.taxido.mobile.debug | eu.taxido.mobile
environment: test | staging | production
contextId: UUID pre aktuálnu väzbu účtu
firebaseInstallationId: aktuálny 22-znakový FID z Messaging onRegistered()
notificationsEnabled: boolean (runtime permission + app + channel)
installationSecret: 43-znakové base64url kódovanie 32 náhodných bajtov
```

Server neprijíma accountId ani driverId; neznáme polia odmieta. Account/driver/family odvodzuje zo živej
Identity a Drivers application boundary. Konfigurácia povoľuje práve jednu dvojicu applicationId/environment
na deployment; production odmieta debug package. Allowlist nie je attestation pravosti APK. Firebase projekt,
app registrácia, HTTPS, distribúcia a IAM sú samostatné trust boundaries; MD01 netvrdí Play Integrity attestation.

Úspech `200` obsahuje iba `registrationId`, `generation`, `active=true`. Všetky odpovede majú `no-store`.
Rovnaký vlastník/family/context/FID obnoví lastSeen bez novej generácie. Rotácia FID, family, účtu alebo
context zvýši generation. Nastavenie permission je samostatná vlastnosť. Default limit je 5 aktívnych
registrácií na účet, povolený rozsah 1–10. Stará/neplatná family a 30-dňové stale záznamy sa pri obnove odvolajú.

`DELETE /api/v1/drivers/me/devices/{installationId}` vyžaduje vlastný mobilný DRIVER účet. Je idempotentné;
vracia `200 {registrationId,generation,active:false}` (pri neexistujúcom zázname null/0/false). Cudzí vlastník
dostane 404. Revokácia odstráni použiteľný ciphertext; diagnostické API na čítanie routing dát neexistuje.
Chyby: 400 invalid request/app/environment, 401 neplatný bearer, 403 nesprávna rola/transport,
409 DEVICE_LIMIT/DEVICE_ROUTING_CONFLICT/DEVICE_PROOF_REQUIRED a 503 REGISTRATION_DISABLED/store failure.

## Bezpečný account switch

Samotné UUID ani FID nie sú dôkaz vlastníctva inštalácie. Aplikácia vytvorí samostatný 256-bit installation
secret a uloží ho iba v Keystore/AES-GCM no-backup AtomicFile. Server uchová iba SHA-256 hash a porovnáva ho
konštantným časom. Existujúcu inštaláciu môže obnoviť alebo preniesť iba autentifikovaný DRIVER s týmto dôkazom.
FID už aktívny na inom installationId sa nepreberá. Unikátny aktívny routing hash bráni súbežnému pripnutiu.

Pri zmene účtu sa pred sieťovým čakaním odstráni starý lokálny context. Úspešný PUT atomicky nahradí
account/driver/family/context a zvýši generation. Staré deliveries si ponechajú pôvodnú generation a pri
send-time kontrole sa stanú STALE. Už odoslaný signál A neprejde klientskou kontrolou context/aktuálneho účtu B.
Pri chýbajúcom dôkaze sa transfer odmietne; obnova vyžaduje pôvodný dôkaz alebo revokáciu starej registrácie
a obnovu Firebase identity. Odstránenie app dát nepredstiera serverovú revokáciu.

Pred sieťovými krokmi Driver vykoná [lokálny postup odhlásenia](android-authentication.md#pravdivý-logout). Aplikácia
vyčistí notifikácie/context, skúsi jeden bearer DELETE bez refresh replay a následne pôvodný refresh-only
logout. Nepotvrdený DELETE sa označí REVOCATION_UNCONFIRMED. Úspešný logout revokuje refresh family,
ktorú worker nezávisle revaliduje. Krátka expirácia access tokenu sama push neodstaví: routing je viazaný
na živú MOBILE refresh family, nie na 15-minútový access token. Lokálne zabudnutie session nie je serverový
logout; nový účet používa proof-bound transfer. Neexistuje skrytý retry so starým bearerom.

## V26 a ochrana dát

`V26__mobile_device_registration_and_push_outbox.sql` je aditívna. V1–V25 sa nemenia.
`mobile_device_registration` má FK na account/driver a nullable family; composite FK viaže driver k jeho
účtu. Odstránenie starej Identity family cez existujúcu retention nastaví family na null, čo fail-closed
zastaví routing. Jedna aplikácia/prostredie/inštalácia má jeden riadok; aktívny FID hash je globálne unikátny.

Stĺpce `token_hash`/`token_ciphertext` obsahujú **FID routing identifikátor**, nie legacy FCM token ani
TAXIDO credential. AES-256-GCM používa náhodný 96-bit IV a AAD `registrationId:generation`. Rovnosť používa
SHA-256; výstupné DTO, URL a metriky neobsahujú FID, jeho hash ani installation secret. Deployment-managed
32-bajtový kľúč sa neposiela Androidu a neukladá do migrácie. Každé prostredie má vlastný kľúč a Firebase projekt.

Runtime má iba potrebné SELECT/INSERT a column UPDATE, bez DDL a všeobecného DELETE. Pevná SECURITY DEFINER
funkcia s fixným search_path odstráni najviac 500 eventov starších než 7 dní po expiresAt, revokuje najviac
500 zariadení bez lastSeen 30 dní a odstráni najviac 500 už odvolaných záznamov po ďalších 30 dňoch bez delivery FK.
Cleanup beží každú minútu aj pri disabled push. Pri výpadku aplikácií musí operátor obnoviť cleanup/overiť backlog;
limity sú časová retencia a bounded batch, nie sľub pevného maximálneho počtu udalostí pri ľubovoľnej prevádzke.

Pozri [delivery](mobile-push-delivery.md), [prevádzku a kľúče](mobile-push-operations.md) a [evidenciu](mobile-push-evidence/README.md).
