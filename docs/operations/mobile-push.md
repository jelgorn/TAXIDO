# MD01 — prevádzka, opt-in a rollback

Rozšírenie DEMO-08-I používa V45 a oddelené staging Firebase projekty pre obe APK.
Aktuálne požiadavky a dôkazy vlastní [DEMO-08-V checklist](../architecture/push.md#demo-08-v--predpoklady-a-dôkazy).
Nasledujúce historické MD01 kroky Driver zariadenia majú svoj pôvodný rozsah.

Predpoklady: existujúci AD03/I20–I22 a migrácie V1–V26, oddelený migration/runtime principal,
staging Firebase projekt a schválená Driver Android app. MD01 nepovoľuje produkčný pilot ani platené
Google Routes/FCM volania automaticky. Výsledky evidencie odlišujú
lokálny provider contract a skutočný Firebase delivery.

## Backend konfigurácia

| Nastavenie | Default / kontrakt |
|---|---|
| `taxido.notifications.push.enabled` / `TAXIDO_PUSH_ENABLED` | false; povoľuje send worker |
| `registration-enabled` / `TAXIDO_PUSH_REGISTRATION_ENABLED` | false; povoľuje PUT |
| `project-id` / `TAXIDO_PUSH_PROJECT_ID` | prázdne; validovaný Firebase project ID |
| `driver-updates-enabled` / `TAXIDO_PUSH_DRIVER_UPDATES_ENABLED` | false · Driver tiché korekcie |
| `customer-registration-enabled` / `TAXIDO_PUSH_CUSTOMER_REGISTRATION_ENABLED` | false · Customer PUT |
| `customer-project-id` / `TAXIDO_PUSH_CUSTOMER_PROJECT_ID` | prázdne · schválený projekt odlišný od Driver projektu |
| `customer-application-id` / `TAXIDO_PUSH_CUSTOMER_APPLICATION_ID` | eu.taxido.customer.debug |
| `encryption-key` / `TAXIDO_PUSH_ENCRYPTION_KEY` | prázdne; štandardné base64 32 náhodných bajtov |
| `application-id` / `TAXIDO_PUSH_APPLICATION_ID` | eu.taxido.mobile.debug |
| `environment` / `TAXIDO_PUSH_ENVIRONMENT` | test; test/staging/production |
| `max-devices` | 5, rozsah 1–10 |
| `batch-size` | 10, rozsah 1–100 |
| `max-attempts` | 5, rozsah 1–10 |
| `lease` / `timeout` | 15 s / 10 s; lease musí byť aspoň timeout + 5 s, kratší než bežné offer okno |
| `send-interval` | 200 ms globálne naprieč JVM; min. 100 ms |
| `poll-delay` | 1 s; na krátke AD03 ponuky nastaviť s primeranou rezervou |

Nepovolená registrácia vracia 503. Disabled send nevykoná provider volanie; Dispatch stále atomicky zapisuje
outbox a business systém funguje. Čistenie zostáva aktívne. Po neskoršom zapnutí sa neposielajú expirované eventy.

Google ADC používa scope `https://www.googleapis.com/auth/firebase.messaging`. Preferovať workload identity
a minimálnu FCM send IAM permission pre príslušný projekt. Ak prevádzka schváli service-account JSON,
`GOOGLE_APPLICATION_CREDENTIALS` ukazuje mimo checkoutu na read-only secret mount. Súbor, access token ani
serverový key nepatria do APK, logov, CLI argumentov, migračného SQL alebo Git. Príklady `.env.example`
obsahujú iba prázdne hodnoty; lokálny Spring proces musí dostať premenné zo schváleného environmentu.

Šifrovací kľúč je samostatný od OAuth identity. Pri plánovanej rotácii vypnúť sends a registrations,
kontrolovane revokovať staré registrácie cez migration/maintenance principal, nasadiť nový kľúč a vyžiadať
nové registrácie. MD01 neimplementuje key ring ani automatický re-encryption starého ciphertextu; samotná
výmena kľúča bez tohto postupu znamená bezpečné zlyhanie decryptu a neúspešné doručovanie, nie platnú rotáciu.
Zálohy DB a starých kľúčov podliehajú prevádzkovej retention/secrets politike.

## Android build konfigurácia

Toolchain sa nemení: Gradle 9.6.1 wrapper s SHA-256, AGP 9.4.1, Kotlin 2.4.21, API 37, minSdk 26.
Messaging 26.0.1 a transitívne knižnice sú vo verzovaných Gradle lockfile oboch APK.
Firebase sa inicializuje programaticky, bez povinného google-services Gradle pluginu a bez falošného JSON assetu.

Do **ignorovaného** `mobile/driver-android/local.properties` dodá schválený build proces Firebase Android client
konfiguráciu pre každý variant. Client API key je Android Firebase konfigurácia (obmedziť na schválené app/API),
nie serverový service-account secret. Hodnoty sa nevkladajú do repozitára. Tieto názvy sú presné:

```properties
taxido.debug.baseUrl=http://127.0.0.1:18130
taxido.debug.firebase.appId=
taxido.debug.firebase.apiKey=
taxido.debug.firebase.projectId=
taxido.debug.firebase.senderId=
taxido.debug.firebase.environment=test

taxido.release.baseUrl=
taxido.release.firebase.appId=
taxido.release.firebase.apiKey=
taxido.release.firebase.projectId=
taxido.release.firebase.senderId=
taxido.release.firebase.environment=production
```

Release URL musí byť HTTPS; debug povoľuje iba existujúci loopback kontrakt. Debug Firebase app musí mať package
`eu.taxido.mobile.debug`, release `eu.taxido.mobile`. Nemiešať projekty a podpisy prostredí. Prázdne hodnoty
nespúšťajú reálnu Firebase registráciu; UI zostane NOT_CONFIGURED. Samotný úspešný unsigned release build
nie je schválený podpis/distribúcia ani overený push. Nepridávať Analytics alebo export delivery metrics bez rozhodnutia.

Pri FID rotácii SDK `onRegistered` synchronizuje nové routing ID; pri offline chybe app ukáže FAILED a bezpečne
obnoví PUT pri foreground návrate/vedomom tlačidle. Nie je background retry loop ani mutačná offline queue.

## Monitoring

Micrometer prefix `taxido.notifications.*` používa len bounded outcome kódy. Gauges registered/revoked sú
počty registrácií, pending/claimed počty deliveries. send_attempts a provider{outcome} odlišujú ACCEPTED,
UNREGISTERED, CREDENTIAL_FAILURE, INVALID_PAYLOAD, QUOTA, UNAVAILABLE a UNKNOWN; ďalšie counters sú
accepted, stale, expired, terminal, exhausted, invalid_registrations a retries. retry_delay_seconds je
distribution summary a provider_acceptance_latency timer meria čas od event creation po acceptance.
worker_unavailable/cleanup_unavailable označujú sanitizovanú prevádzkovú chybu. Nikde nie sú per-account,
driver, offer, installation, FID či hash labels. `ACCEPTED` sa nesmie premenovať na device-delivered.

Sledovať pomer expired/stale k accepted, vek pending backlogu, credential/payload chyby, globálny cooldown,
nebežiaci cleanup a latenciu voči 15-sekundovému AD03 oknu. Pri credential chybe opraviť IAM/ADC; neopakovať
ručný send storm. Pri 429/503 rešpektovať uložený cooldown. Terminal/exhausted deliveries sú dead-letter
výsledky do časovej retention; MD01 nemá verejný replay endpoint. Nový offer/TTL sa kvôli push neopakuje.

## Bezpečný rollout

1. Zálohovať a overiť migráciu na staging. Migration principal aplikuje V26; runtime ostáva `taxido_app` bez DDL.
2. Nasadiť backend s oboma flags=false a kompatibilnú Android APK. Overiť pôvodný AD03/I22 tok a retention.
3. Dodať samostatný staging AES key, Firebase projekt, package a ADC identity; povoliť iba registration-enabled.
   Overiť role, ownership, limit, no-store, rotation, logout a account switch bez reálneho sendu.
4. **Až po výslovnom opt-in** povoliť sends pre schválený staging cohort/deployment. MD01 nemá per-driver
   allowlist; cohort sa oddeľuje deploymentom/Firebase projektom. Začať konzervatívnym globálnym pacingom.
5. Vykonať live smoke nižšie, zmerať fyzické správanie a až potom samostatne schváliť produkčný rollout.

Rollback: vypnúť enabled a podľa incidentu registration-enabled, zastaviť nové sendy a nechať dobehnúť bounded
in-flight request/lease. Následný deploy musí byť kompatibilný s V26; migráciu nedropovať a V1–V25 neupravovať.
Push retention nechávať aktívny. Pri úniku routing/installation proof odvolať dotknuté registrácie/rodiny cez
schválený maintenance postup, resetnúť klientsku väzbu a posúdiť kľúče. Externé už odoslané FCM správy sa
nedajú spätne vymazať; payload ostáva generic a serverové bearer GET/mutation oprávnenia sú autoritatívne.

## Live FCM smoke — samostatný opt-in

Bez projektu/app/ADC konfigurácie je stav presne:
**NEOVERENÉ — Firebase project/app/credentials not configured**. Lokálny HTTP stub tento gate nenahrádza.

Po schválení live provider použitia:

1. Použiť staging Google Play services emulator alebo fyzické zariadenie, schválenú app konfiguráciu/podpis a HTTPS backend.
2. Prihlásiť syntetického DRIVER, vedome povoliť notifikácie a overiť bearer device receipt. Nikdy nevypisovať FID/proof/token.
3. Schváleným GPS postupom zabezpečiť APPROVED/ONLINE/fresh location. CUSTOMER vytvorí CARD booking po overenej GoPay autorizácii (Sandbox so samostatným súhlasom); ponuku vytvorí AD03 scheduler.
4. Nezávisle zaznamenať DB event/delivery a provider acceptance. Fyzicky pozorovať notifikáciu foreground aj background,
   locked screen/Doze podľa samostatného plánu. Až toto je device delivery dôkaz; 200 od FCM nestačí.
5. Tap musí vykonať nový `/me` + own offer GET. Explicitne potvrdiť ACCEPT a overiť jedinú rezerváciu.
6. Zopakovať expiry, denial/channel block, logout, A→B delayed signal, process death a sieťový výpadok. Žiadny autoaccept.
7. Uložiť iba sanitizované výsledky/časy a environment identitu bez PII/credentials, vypnúť flags a vyčistiť vlastné test dáta.

MD02 zostáva background GPS/foreground service, battery/Doze/OEM lifecycle a pravdivá prevádzková dostupnosť;
MN01 integrovaná navigácia. MD01 nepridáva tieto služby, Customer APK, KMP ani iOS.
